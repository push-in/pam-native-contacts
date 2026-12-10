package dev.pam.contacts

import android.content.Intent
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
     * The `ACTION_PICK` type below Android 17: the legacy picker returns one
     * row, so it can carry phone numbers or email addresses, not both.
     */
    val legacyType: String
        get() = when {
            PickField.PHONE_NUMBERS in fields && PickField.EMAIL_ADDRESSES in fields ->
                throw IllegalArgumentException(
                    "Below Android 17 the contact picker returns one value: " +
                        "request phoneNumbers or emailAddresses, not both",
                )
            PickField.PHONE_NUMBERS in fields -> Phone.CONTENT_TYPE
            PickField.EMAIL_ADDRESSES in fields -> Email.CONTENT_TYPE
            else -> Contacts.CONTENT_TYPE
        }

    /** Android 17+ system contact picker (`ContactsPickerSessionContract`). */
    fun systemIntent(): Intent = Intent(ACTION_PICK_CONTACTS).apply {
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
