package dev.pam.contacts

import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.modules.NativeModule
import dev.pam.nativeapp.ActivityResultHost

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * @param declaresReadContacts null reads the app's manifest; tests force one.
 */
class ContactsModule internal constructor(
    private val context: Context,
    private val declaresReadContacts: Boolean?,
) : NativeModule, AutoCloseable {
    constructor(context: Context) : this(context, null)


    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pam-contacts").apply { isDaemon = true }
    }
    private val closed = AtomicBoolean()
    private val main = Handler(Looper.getMainLooper())
    /** The open "new contact" form's completion. Main thread only; failed on close. */
    private var pendingForm: ModuleCompletion? = null
    /** The open contact picker's completion. Main thread only; failed on close. */
    private var pendingPick: ModuleCompletion? = null

    override fun invoke(method: String, payload: ByteArray, completion: ModuleCompletion) {
        if (method == "openNewContactForm") {
            main.post { openNewContactForm(completion) }
            return
        }
        if (method == "pick") {
            main.post { pick(payload, completion) }
            return
        }
        if (method != "list") {
            completion.complete(ModuleResultStatus.FAILURE, "Unknown contacts method $method".toByteArray())
            return
        }
        if (!appDeclaresReadContacts()) {
            completion.complete(ModuleResultStatus.FAILURE, READ_CONTACTS_NOT_DECLARED.toByteArray())
            return
        }
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            completion.complete(ModuleResultStatus.FAILURE, "Contacts permission is not granted".toByteArray())
            return
        }
        try {
            executor.execute {
                runCatching { list(payload) }.fold(
                    onSuccess = { completion.complete(ModuleResultStatus.SUCCESS, it) },
                    onFailure = {
                        completion.complete(
                            ModuleResultStatus.FAILURE,
                            (it.message ?: "Cannot read contacts").toByteArray(),
                        )
                    },
                )
            }
        } catch (_: RejectedExecutionException) {
            completion.complete(ModuleResultStatus.FAILURE, "Contacts module is closed".toByteArray())
        }
    }

    private fun list(payload: ByteArray): ByteArray {
        check(!closed.get()) { "Contacts module is closed" }
        val values = WireMap.decode(payload)
        val offset = ((values["offset"] as? WireValue.Integer)?.value ?: 0).toInt().coerceAtLeast(0)
        val limit = ((values["limit"] as? WireValue.Integer)?.value ?: 250).toInt().coerceIn(1, 250)
        val rows = mutableListOf<ContactRow>()
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
            ),
            null,
            null,
            "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC",
        )?.use { cursor ->
            if (cursor.moveToOffset(offset)) {
                do {
                    rows += ContactRow(
                        id = cursor.getString(0),
                        displayName = cursor.getString(1).orEmpty(),
                    )
                } while (rows.size < limit + 1 && cursor.moveToNext())
            }
        }
        val hasMore = rows.size > limit
        if (hasMore) rows.removeAt(rows.lastIndex)
        populateDetails(rows)
        val items = JSONArray()
        rows.forEach { row ->
            items.put(JSONObject().apply {
                put("id", row.id)
                put("displayName", row.displayName)
                put("givenName", row.givenName)
                put("familyName", row.familyName)
                put("phoneNumbers", JSONArray(row.phoneNumbers.distinct()))
                put("emailAddresses", JSONArray(row.emailAddresses.distinct()))
            })
        }
        return WireMap.encode(mapOf(
            "items" to WireValue.Text(items.toString()),
            "hasMore" to WireValue.Flag(hasMore),
        ))
    }

    private fun populateDetails(rows: List<ContactRow>) {
        if (rows.isEmpty()) return
        val byId = rows.associateBy(ContactRow::id)
        val placeholders = rows.joinToString(",") { "?" }
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
                ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME,
                ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME,
            ),
            "${ContactsContract.Data.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.Data.MIMETYPE} IN (?,?,?)",
            rows.map(ContactRow::id).toTypedArray() + arrayOf(
                ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
            ),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val row = byId[cursor.getString(0)] ?: continue
                when (cursor.getString(1)) {
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> {
                        row.givenName = cursor.getString(3).orEmpty()
                        row.familyName = cursor.getString(4).orEmpty()
                    }
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE ->
                        cursor.getString(2)?.takeIf(String::isNotBlank)?.let(row.phoneNumbers::add)
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE ->
                        cursor.getString(2)?.takeIf(String::isNotBlank)?.let(row.emailAddresses::add)
                }
            }
        }
    }

    /**
     * Opens the system contacts editor (ACTION_INSERT) through the activity
     * result plumbing; created = RESULT_OK. Needs no contacts permission.
     */
    private fun openNewContactForm(completion: ModuleCompletion) {
        val activity = context as? ActivityResultHost
        val failure = when {
            closed.get() -> "Contacts module is closed"
            activity == null || !activity.isActivityResultHostActive ->
                "Opening the contact form requires an active PAM Native activity"
            pendingForm != null -> "A new contact form is already open"
            else -> null
        }
        if (failure != null || activity == null) {
            completion.complete(ModuleResultStatus.FAILURE, (failure ?: "Contacts unavailable").toByteArray())
            return
        }
        val intent = Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).apply {
            // Return to the app after saving instead of showing the saved contact.
            putExtra("finishActivityOnSaveCompleted", true)
        }
        pendingForm = completion
        try {
            activity.launchForResult(intent) { resultCode, _ ->
                finishForm(resultCode == Activity.RESULT_OK)
            }
        } catch (_: ActivityNotFoundException) {
            pendingForm = null
            completion.complete(ModuleResultStatus.FAILURE, "No contacts app can create a contact".toByteArray())
        } catch (error: RuntimeException) {
            pendingForm = null
            completion.complete(
                ModuleResultStatus.FAILURE,
                (error.message ?: "Cannot open the contact form").toByteArray(),
            )
        }
    }

    /**
     * Opens the system contact picker through the activity result plumbing and
     * reads only the rows it grants (one-time access, no READ_CONTACTS).
     * Android 17+ uses ACTION_PICK_CONTACTS and falls back to ACTION_PICK when
     * no system app handles it. A cancelled picker answers an empty list.
     */
    private fun pick(payload: ByteArray, completion: ModuleCompletion) {
        val request = runCatching {
            val values = WireMap.decode(payload)
            PickRequest.parse(
                (values["fields"] as? WireValue.Text)?.value.orEmpty(),
                (values["multiple"] as? WireValue.Flag)?.value ?: false,
            )
        }.getOrElse {
            completion.complete(ModuleResultStatus.FAILURE, (it.message ?: "Invalid picker request").toByteArray())
            return
        }
        val activity = context as? ActivityResultHost
        val failure = when {
            closed.get() -> "Contacts module is closed"
            activity == null || !activity.isActivityResultHostActive ->
                "Picking contacts requires an active PAM Native activity"
            pendingPick != null -> "A contact picker is already open"
            else -> null
        }
        if (failure != null || activity == null) {
            completion.complete(ModuleResultStatus.FAILURE, (failure ?: "Contacts unavailable").toByteArray())
            return
        }
        pendingPick = completion
        val onResult = { system: Boolean ->
            { resultCode: Int, data: Intent? ->
                val uri = data?.data
                when {
                    resultCode != Activity.RESULT_OK || uri == null -> finishPick(emptyList())
                    // ACTION_PICK is implicit: any installed app can answer it.
                    // Never query a URI it names with this app's identity.
                    !pickedUriAllowed(uri.scheme, uri.host, system) ->
                        failPick("The contact picker returned a result that is not contact data")
                    else -> readPicked(uri, request, system)
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= PickRequest.SYSTEM_PICKER_SDK) {
                val handlers = systemPickerHandlers(context.packageManager)
                if (handlers.isNotEmpty()) {
                    try {
                        activity.launchForResult(request.systemIntent(handlers.singleOrNull()), onResult(true))
                        return
                    } catch (_: ActivityNotFoundException) {
                        // The picker went away since the query: the legacy picker below.
                    }
                }
            }
            activity.launchForResult(request.legacyIntent(), onResult(false))
        } catch (_: ActivityNotFoundException) {
            pendingPick = null
            completion.complete(ModuleResultStatus.FAILURE, "No contacts app can pick a contact".toByteArray())
        } catch (error: RuntimeException) {
            pendingPick = null
            completion.complete(
                ModuleResultStatus.FAILURE,
                (error.message ?: "Cannot open the contact picker").toByteArray(),
            )
        }
    }

    /** Reads the granted rows off the main thread while the grant is fresh. */
    private fun readPicked(uri: Uri, request: PickRequest, system: Boolean) {
        try {
            executor.execute {
                val outcome = runCatching {
                    check(!closed.get()) { "Contacts module is closed" }
                    if (system) systemRows(uri) else legacyRows(uri, request)
                }
                main.post {
                    outcome.fold(
                        onSuccess = { finishPick(it, request) },
                        onFailure = { failPick(it.message ?: "Cannot read the picked contact") },
                    )
                }
            }
        } catch (_: RejectedExecutionException) {
            failPick("Contacts module is closed")
        }
    }

    /** A picker session URI projects ContactsContract.Data rows; no selection is allowed. */
    private fun systemRows(uri: Uri): List<PickedRow> {
        val rows = mutableListOf<PickedRow>()
        context.contentResolver.query(
            uri,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
                ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME,
                ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val mimeType = cursor.getString(1) ?: continue
                val name = mimeType == ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
                rows += PickedRow(
                    contactId = cursor.getString(0) ?: continue,
                    mimeType = mimeType,
                    data1 = cursor.getString(2),
                    givenName = if (name) cursor.getString(3) else null,
                    familyName = if (name) cursor.getString(4) else null,
                )
            }
        }
        return rows
    }

    /**
     * ACTION_PICK grants one URI: a data row for phone/email, or a contact.
     * Its display name stands in for the name; given and family names are not
     * part of the grant.
     */
    private fun legacyRows(uri: Uri, request: PickRequest): List<PickedRow> {
        val contactRow = request.legacyType == ContactsContract.Contacts.CONTENT_TYPE
        val projection = if (contactRow) {
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
        } else {
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.DISPLAY_NAME_PRIMARY,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
            )
        }
        val rows = mutableListOf<PickedRow>()
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use
            val contactId = cursor.getString(0) ?: return@use
            rows += PickedRow(contactId, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE, cursor.getString(1))
            if (!contactRow) rows += PickedRow(contactId, cursor.getString(2).orEmpty(), cursor.getString(3))
        }
        return rows
    }

    private fun finishPick(rows: List<PickedRow>, request: PickRequest? = null) {
        val completion = pendingPick ?: return
        pendingPick = null
        val items = if (request == null) "[]" else pickedItems(rows, request.fields).toString()
        completion.complete(ModuleResultStatus.SUCCESS, WireMap.encode(mapOf("items" to WireValue.Text(items))))
    }

    private fun failPick(message: String) {
        val completion = pendingPick ?: return
        pendingPick = null
        completion.complete(ModuleResultStatus.FAILURE, message.toByteArray())
    }

    private fun appDeclaresReadContacts(): Boolean = declaresReadContacts ?: runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions?.contains(Manifest.permission.READ_CONTACTS) == true
    }.getOrDefault(false)

    private fun finishForm(created: Boolean) {
        val completion = pendingForm ?: return
        pendingForm = null
        completion.complete(
            ModuleResultStatus.SUCCESS,
            WireMap.encode(mapOf("created" to WireValue.Flag(created))),
        )
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) executor.shutdownNow()
        main.post {
            failPick("The contact picker was interrupted")
            val completion = pendingForm ?: return@post
            pendingForm = null
            completion.complete(ModuleResultStatus.FAILURE, "The contact form was interrupted".toByteArray())
        }
    }

    private data class ContactRow(
        val id: String,
        val displayName: String,
        var givenName: String = "",
        var familyName: String = "",
        val phoneNumbers: MutableList<String> = mutableListOf(),
        val emailAddresses: MutableList<String> = mutableListOf(),
    )
}

/** `Contacts::all()` reads the whole address book: only an app that declares READ_CONTACTS may. */
internal const val READ_CONTACTS_NOT_DECLARED =
    "Contacts::all() reads the whole address book and needs android.permission.READ_CONTACTS: " +
        "add it to android.permissions in pam-native.json, or use Contacts::pick() for contacts the user chooses"

internal fun Cursor.moveToOffset(offset: Int): Boolean =
    offset >= 0 && offset < count && moveToPosition(offset)
