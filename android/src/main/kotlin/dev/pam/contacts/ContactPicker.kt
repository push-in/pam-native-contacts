package dev.pam.contacts

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Contacts
import org.json.JSONArray
import org.json.JSONObject

/** A kind of contact data `Contacts::pick()` asks for (the PHP `ContactField`). */
internal enum class PickField(val wire: String, val mimeType: String) {
    NAME("name", StructuredName.CONTENT_ITEM_TYPE),
    PHONE_NUMBERS("phoneNumbers", Phone.CONTENT_ITEM_TYPE),
    EMAIL_ADDRESSES("emailAddresses", Email.CONTENT_ITEM_TYPE),
}

/**
 * One picker request: which fields to return and whether the user may choose
 * several contacts. Nothing here needs READ_CONTACTS: the system picker grants
 * one-time read access to the chosen data only.
 */
internal class PickRequest(val fields: Set<PickField>, val multiple: Boolean) {
    /**
     * The `ACTION_PICK` type below Android 17 or without its system picker:
     * the legacy picker returns one row, so it can carry phone numbers or
     * email addresses, not both.
     */
    val legacyType: String
        get() = when {
            PickField.PHONE_NUMBERS in fields && PickField.EMAIL_ADDRESSES in fields ->
                throw IllegalArgumentException(
                    "Without the Android 17 system picker the contact picker returns one value: " +
                        "request phoneNumbers or emailAddresses, not both",
                )
            PickField.PHONE_NUMBERS in fields -> Phone.CONTENT_TYPE
            PickField.EMAIL_ADDRESSES in fields -> Email.CONTENT_TYPE
            else -> Contacts.CONTENT_TYPE
        }

    /**
     * Android 17+ system contact picker (`ContactsPickerSessionContract`),
     * addressed to [handler] when one system app answers the action.
     *
     * The system picker serves a caller only when it targets SDK 37 or sets
     * [EXTRA_USE_SYSTEM_CONTACTS_PICKER]. Otherwise it hands the intent on,
     * through a chooser that leaves itself out, and nothing else answers
     * ACTION_PICK_CONTACTS ("No apps can perform this action"). PAM Native
     * apps target SDK 36, so the extra is always set.
     */
    fun systemIntent(handler: String?): Intent = Intent(ACTION_PICK_CONTACTS).apply {
        handler?.let(::setPackage)
        putExtra(EXTRA_USE_SYSTEM_CONTACTS_PICKER, true)
        putStringArrayListExtra(EXTRA_REQUESTED_DATA_FIELDS, ArrayList(fields.map(PickField::mimeType)))
        if (multiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }

    fun legacyIntent(): Intent = Intent(Intent.ACTION_PICK).setType(legacyType)

    companion object {
        // ContactsPickerSessionContract (API 37). Literal so the module still
        // compiles against the SDK 36 that PAM Native apps use today.
        const val SYSTEM_PICKER_SDK = 37
        const val ACTION_PICK_CONTACTS = "android.provider.action.PICK_CONTACTS"
        const val EXTRA_REQUESTED_DATA_FIELDS = "android.provider.extra.PICK_CONTACTS_REQUESTED_DATA_FIELDS"
        // Intent.EXTRA_USE_SYSTEM_CONTACTS_PICKER (API 37).
        const val EXTRA_USE_SYSTEM_CONTACTS_PICKER = "android.intent.extra.USE_SYSTEM_CONTACTS_PICKER"

        /** `ContactsPickerSessionContract.AUTHORITY` (API 37). */
        const val SESSION_AUTHORITY = "com.android.contacts.picker.sessions"

        /** Parses the wire's comma-separated field list; unknown or no fields fail. */
        fun parse(fields: String, multiple: Boolean): PickRequest {
            val parsed = fields.split(',').filter(String::isNotEmpty).map { name ->
                PickField.entries.firstOrNull { it.wire == name }
                    ?: throw IllegalArgumentException("Unknown contact field $name")
            }
            require(parsed.isNotEmpty()) { "The contact picker needs at least one field" }
            return PickRequest(parsed.toCollection(LinkedHashSet()), multiple)
        }
    }
}

/**
 * The system apps that answer ACTION_PICK_CONTACTS, one package each. A build
 * may declare the action without a picker that opens it: the API 37.0
 * emulator image then shows the chooser's "No apps can perform this action"
 * instead of throwing ActivityNotFoundException (pam-team#737), so the module
 * checks here and opens ACTION_PICK when the list is empty. Third-party apps
 * do not count: the platform ignores them for this action. Seeing the system
 * app needs the `<queries>` entry of the plugin manifest.
 */
internal fun systemPickerHandlers(packageManager: PackageManager): List<String> {
    val intent = Intent(PickRequest.ACTION_PICK_CONTACTS)
    val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
    @Suppress("DEPRECATION") // the ResolveInfoFlags overload needs API 33; minSdk is 24
    return packageManager.queryIntentActivities(intent, flags)
        .mapNotNull { it.activityInfo?.packageName }
        .distinct()
}

/**
 * Whether a picker result URI may be read: a content URI of the picker session
 * provider (Android 17+) or of the contacts provider (`ACTION_PICK`). Another
 * app that answers the intent could otherwise point the module at a provider
 * only this app can read, such as its own non-exported ones (CWE-441).
 * `host` drops a `<userId>@` prefix, which the provider still enforces.
 */
internal fun pickedUriAllowed(scheme: String?, host: String?, system: Boolean): Boolean =
    scheme == "content" && host == (if (system) PickRequest.SESSION_AUTHORITY else ContactsContract.AUTHORITY)

/** One row the picker granted: a `ContactsContract.Data` row (session or legacy data URI). */
internal data class PickedRow(
    val contactId: String,
    val mimeType: String,
    val data1: String?,
    val givenName: String? = null,
    val familyName: String? = null,
)

/**
 * Groups granted rows by contact (in the order the picker returned them) into
 * the same JSON items `list` returns. Only the requested fields are filled;
 * blank values and repeats are dropped.
 */
internal fun pickedItems(rows: List<PickedRow>, fields: Set<PickField>): JSONArray {
    val contacts = LinkedHashMap<String, PickedContact>()
    rows.forEach { row ->
        val contact = contacts.getOrPut(row.contactId) { PickedContact(row.contactId) }
        val value = row.data1?.takeIf(String::isNotBlank)
        when (row.mimeType) {
            StructuredName.CONTENT_ITEM_TYPE -> if (PickField.NAME in fields) {
                if (contact.displayName.isEmpty()) contact.displayName = value.orEmpty()
                if (contact.givenName.isEmpty()) contact.givenName = row.givenName.orEmpty()
                if (contact.familyName.isEmpty()) contact.familyName = row.familyName.orEmpty()
            }
            Phone.CONTENT_ITEM_TYPE -> if (PickField.PHONE_NUMBERS in fields) value?.let(contact.phoneNumbers::add)
            Email.CONTENT_ITEM_TYPE -> if (PickField.EMAIL_ADDRESSES in fields) value?.let(contact.emailAddresses::add)
        }
    }
    return JSONArray().apply {
        contacts.values.forEach { contact ->
            put(JSONObject().apply {
                put("id", contact.id)
                put("displayName", contact.displayName)
                put("givenName", contact.givenName)
                put("familyName", contact.familyName)
                put("phoneNumbers", JSONArray(contact.phoneNumbers.toList()))
                put("emailAddresses", JSONArray(contact.emailAddresses.toList()))
            })
        }
    }
}

private class PickedContact(
    val id: String,
    var displayName: String = "",
    var givenName: String = "",
    var familyName: String = "",
    val phoneNumbers: LinkedHashSet<String> = LinkedHashSet(),
    val emailAddresses: LinkedHashSet<String> = LinkedHashSet(),
)
