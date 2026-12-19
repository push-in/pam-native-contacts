package dev.pam.contacts

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Contacts::pick() end to end on an emulator, in an app without READ_CONTACTS:
 * the module opens the real system picker (ACTION_PICK_CONTACTS on Android 17+
 * when a system app answers it, ACTION_PICK otherwise), the test taps the contacts like a user, and only the
 * requested fields of the chosen contacts come back.
 */
@RunWith(AndroidJUnit4::class)
class ContactPickerInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val token = (System.currentTimeMillis() % 100_000).toString()
    private val ada = TestContact("Ada Picker$token", "+1 555 0100 $token", "ada$token@example.test")
    private val grace = TestContact("Grace Picker$token", "+1 555 0101 $token", "grace$token@example.test")
    private val linus = TestContact("Linus Picker$token", phone = null, email = "linus$token@example.test")
    private lateinit var activity: ContactsTestActivity
    private lateinit var module: ContactsModule
    private val systemPicker: Boolean by lazy {
        Build.VERSION.SDK_INT >= PickRequest.SYSTEM_PICKER_SDK &&
            systemPickerHandlers(instrumentation.targetContext.packageManager).isNotEmpty()
    }

    @Before
    fun setUp() {
        // On the API 37.0 image the shell resolves the provider while the app gets "Unknown authority"
        // (pam-team#737); this tells package visibility apart from a provider that is not published.
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 24
        val provider = instrumentation.targetContext.packageManager.resolveContentProvider(ContactsContract.AUTHORITY, 0)
        if (provider == null) {
            fail(
                "${ContactsContract.AUTHORITY} does not resolve for the app; shell: " +
                    shell("cmd package resolve-content-provider ${ContactsContract.AUTHORITY}") +
                    "visibility: " + shell("dumpsys package queries").lineSequence()
                        .filter { "contacts" in it || "queryable" in it.lowercase() }.take(20).joinToString(" | ") +
                    "\nlog:\n" + shell("logcat -d -b system,crash -t 80"),
            )
        }
        listOf(ada, grace, linus).forEach(::insert)
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, ContactsTestActivity::class.java)
                // The picker runs in the test activity's task: CLEAR_TASK drops one a failed test left on top,
                // which would otherwise come back to the front and keep this activity from resuming.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        ) as ContactsTestActivity
        module = ContactsModule(activity)
    }

    @After
    fun tearDown() {
        // A failing setUp leaves these unset; guarding them keeps its exception as the reported cause.
        if (::module.isInitialized) module.close()
        if (::activity.isInitialized) activity.finish()
        // A picker or chooser a failed test left open would keep the next setUp from starting its activity.
        device.pressHome()
        asShell {
            listOf(ada, grace, linus).mapNotNull(TestContact::rawContactId).forEach { id ->
                instrumentation.targetContext.contentResolver.delete(
                    ContactsContract.RawContacts.CONTENT_URI.buildUpon()
                        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true").build(),
                    "${ContactsContract.RawContacts._ID} = ?",
                    arrayOf(id.toString()),
                )
            }
        }
    }

    @Test
    fun theAppHasNoContactsPermission() {
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            instrumentation.targetContext.checkSelfPermission(Manifest.permission.READ_CONTACTS),
        )
    }

    @Test
    fun readingTheWholeAddressBookWithoutTheDeclarationNamesIt() {
        val result = call("list", emptyMap())

        assertEquals(ModuleResultStatus.FAILURE, result.status)
        assertEquals(READ_CONTACTS_NOT_DECLARED, result.text)
    }

    @Test
    fun aPickedContactCarriesOnlyItsNameAndThePhoneNumber() {
        val pending = pick("name,phoneNumbers", multiple = false)
        tap(ada.name)
        val items = pending.items()

        assertEquals(expectedAction(), lastAction())
        if (systemPicker) {
            // This APK targets 36, like PAM Native apps: without the extra the system
            // picker hands the intent on to an empty chooser.
            assertTrue(lastLaunched()!!.getBooleanExtra(PickRequest.EXTRA_USE_SYSTEM_CONTACTS_PICKER, false))
        }
        assertEquals(1, items.length())
        val contact = items.getJSONObject(0)
        assertEquals(ada.contactId.toString(), contact.getString("id"))
        assertEquals(ada.name, contact.getString("displayName"))
        assertEquals(listOf(ada.phone), contact.getJSONArray("phoneNumbers").strings())
        assertEquals("an email address was not requested", 0, contact.getJSONArray("emailAddresses").length())
        if (systemPicker) {
            assertEquals("Ada", contact.getString("givenName"))
            assertEquals("Picker$token", contact.getString("familyName"))
        }
    }

    @Test
    fun aNameOnlyPickReturnsNoPhoneOrEmail() {
        val pending = pick("name", multiple = false)
        tap(grace.name)
        val contact = pending.items().getJSONObject(0)

        assertEquals(grace.name, contact.getString("displayName"))
        assertEquals(0, contact.getJSONArray("phoneNumbers").length())
        assertEquals(0, contact.getJSONArray("emailAddresses").length())
    }

    @Test
    fun severalContactsWithOnlyTheirEmailAddresses() {
        assumeTrue("ACTION_PICK (below Android 17 or without its system picker) returns one contact", systemPicker)
        val pending = pick("emailAddresses", multiple = true)
        tap(ada.name)
        tap(linus.name)
        val items = pending.items()

        assertEquals(ACTION_PICK_CONTACTS, lastAction())
        val byEmail = (0 until items.length()).map(items::getJSONObject).associateBy {
            it.getJSONArray("emailAddresses").strings().single()
        }
        assertEquals(setOf(ada.email, linus.email), byEmail.keys)
        byEmail.values.forEach { contact ->
            assertEquals("a name was not requested", "", contact.getString("displayName"))
            assertEquals(0, contact.getJSONArray("phoneNumbers").length())
        }
    }

    @Test
    fun aCancelledPickerAnswersAnEmptyList() {
        val pending = pick("phoneNumbers", multiple = false)
        device.wait(Until.findObject(By.textContains(ada.name)), PICKER_TIMEOUT_MS)
            ?: throw AssertionError("the picker did not show ${ada.name}\n${diagnostics()}")
        device.pressBack()

        assertEquals(0, pending.items().length())
    }

    @Test
    fun aSecondPickerWhileOneIsOpenFails() {
        val first = pick("name", multiple = false)
        val second = call("pick", mapOf("fields" to WireValue.Text("name"), "multiple" to WireValue.Flag(false)))

        assertEquals(ModuleResultStatus.FAILURE, second.status)
        assertEquals("A contact picker is already open", second.text)
        device.wait(Until.findObject(By.textContains(ada.name)), PICKER_TIMEOUT_MS)
        device.pressBack()
        assertEquals(0, first.items().length())
    }

    private fun expectedAction(): String = if (systemPicker) ACTION_PICK_CONTACTS else Intent.ACTION_PICK

    private fun lastAction(): String? = lastLaunched()?.action

    private fun lastLaunched(): Intent? {
        var intent: Intent? = null
        instrumentation.runOnMainSync { intent = activity.launched.lastOrNull() }
        return intent
    }

    private fun lastIntent(): String? {
        var intent: String? = null
        instrumentation.runOnMainSync { intent = activity.launched.lastOrNull()?.let { "$it ${it.extras?.keySet()}" } }
        return intent
    }

    private fun pick(fields: String, multiple: Boolean): Pending =
        Pending().also { pending ->
            module.invoke(
                "pick",
                WireMap.encode(mapOf("fields" to WireValue.Text(fields), "multiple" to WireValue.Flag(multiple))),
            ) { status, payload -> pending.complete(status, payload) }
        }

    private fun call(method: String, values: Map<String, WireValue>): Pending =
        Pending().also { pending ->
            module.invoke(method, WireMap.encode(values)) { status, payload -> pending.complete(status, payload) }
            pending.await()
        }

    /**
     * Taps a contact in the picker. The system picker may also need a
     * confirmation (multiple selection), which [Pending.items] presses.
     */
    private fun tap(name: String) {
        val row = device.wait(Until.findObject(By.textContains(name)), PICKER_TIMEOUT_MS / 4) ?: scrollTo(name)
            ?: throw AssertionError("the picker did not show $name\n${diagnostics()}")
        row.click()
        device.waitForIdle()
    }

    /**
     * Scrolls the picker down to a contact. The Android 17 system picker (image CE2A.260420.051.A3) is a
     * BottomSheetScaffold peeking at 3/4 of the screen height: under its privacy banner, search bar and
     * section header only the first two rows fit on the CI emulator, so a third contact is off screen.
     */
    private fun scrollTo(name: String): UiObject2? {
        val selector = By.textContains(name)
        val deadline = System.currentTimeMillis() + PICKER_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            device.findObject(selector)?.let { return it }
            val list = device.findObjects(By.scrollable(true).pkg(OTHER_APP)).maxByOrNull { it.visibleBounds.height() }
            list?.scrollUntil(Direction.DOWN, Until.findObject(selector))?.let { return it }
            // No scrollable node, or not the list: drag the content up like a finger, which also expands a sheet.
            val x = device.displayWidth / 2
            device.swipe(x, device.displayHeight * 3 / 4, x, device.displayHeight / 4, SWIPE_STEPS)
            device.waitForIdle()
        }
        return device.findObject(selector)
    }

    private inner class Pending {
        private val done = CountDownLatch(1)
        @Volatile var status: ModuleResultStatus? = null
        @Volatile private var payload: ByteArray = ByteArray(0)
        val text: String get() = String(payload)

        fun complete(status: ModuleResultStatus, payload: ByteArray) {
            this.status = status
            this.payload = payload
            done.countDown()
        }

        fun await() {
            if (!done.await(PICKER_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw AssertionError("timed out: no module answer\n${diagnostics()}")
            }
        }

        /** Waits for the picked items, pressing the picker's confirm button if it shows one. */
        fun items(): JSONArray {
            val deadline = System.currentTimeMillis() + PICKER_TIMEOUT_MS
            while (!done.await(CONFIRM_POLL_MS, TimeUnit.MILLISECONDS)) {
                if (System.currentTimeMillis() > deadline) {
                    throw AssertionError("timed out: the picker did not answer\n${diagnostics()}")
                }
                confirmButton()?.click()
            }
            assertEquals("picker failed: $text", ModuleResultStatus.SUCCESS, status)
            return JSONArray((WireMap.decode(payload)["items"] as WireValue.Text).value)
        }
    }

    /**
     * The picker's confirm button. In the Android 17 system picker (Compose, image CE2A.260420.051.A3)
     * "Done" is a material3 Button whose clickable node carries the label as its content description,
     * while the visible "Done" text is a child that is not clickable, so a clickable node with that text
     * never exists there. Older pickers put the text on the clickable node itself.
     */
    private fun confirmButton() =
        device.findObject(By.clickable(true).enabled(true).pkg(OTHER_APP).text(CONFIRM))
            ?: device.findObject(By.clickable(true).enabled(true).pkg(OTHER_APP).desc(CONFIRM))
            ?: device.findObject(By.clickable(true).enabled(true).pkg(OTHER_APP).hasDescendant(By.text(CONFIRM)))

    private fun insert(contact: TestContact) {
        val ops = arrayListOf(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.GIVEN_NAME, contact.name.substringBefore(' '))
                .withValue(StructuredName.FAMILY_NAME, contact.name.substringAfter(' '))
                .build(),
        )
        contact.phone?.let { phone ->
            ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER, phone)
                .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
                .build()
        }
        ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, Email.CONTENT_ITEM_TYPE)
            .withValue(Email.ADDRESS, contact.email)
            .withValue(Email.TYPE, Email.TYPE_HOME)
            .build()
        asShell {
            val resolver = instrumentation.targetContext.contentResolver
            val rawUri = resolver.applyBatch(ContactsContract.AUTHORITY, ops)[0].uri!!
            contact.rawContactId = rawUri.lastPathSegment!!.toLong()
            resolver.query(rawUri, arrayOf(ContactsContract.RawContacts.CONTACT_ID), null, null, null)!!.use {
                assertTrue(it.moveToFirst())
                contact.contactId = it.getLong(0)
            }
        }
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().readText()
        }

    /** Writes test contacts as the shell, so the app itself never holds a contacts permission. */
    private fun <T> asShell(block: () -> T): T {
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        try {
            return block()
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    /** What was on screen and the last warnings, so a CI failure explains itself. */
    private fun diagnostics(): String {
        val hierarchy = ByteArrayOutputStream().also { runCatching { device.dumpWindowHierarchy(it) } }.toString()
        // Text, description and state of each labelled node, so a button that was never pressed shows why.
        val texts = Regex("""<node [^>]*>""").findAll(hierarchy).map { it.value }.mapNotNull { node ->
            fun attr(name: String) = Regex(""" $name="([^"]*)"""").find(node)?.groupValues?.get(1).orEmpty()
            val label = listOf(attr("text"), attr("content-desc")).filter(String::isNotEmpty).joinToString(" | ")
            if (label.isEmpty()) return@mapNotNull null
            val state = listOf("clickable", "scrollable", "enabled", "checked", "selected").filter { attr(it) == "true" }
            "${attr("package")}: $label $state ${attr("bounds")}"
        }.distinct().take(40).joinToString("\n")
        val logcat = runCatching {
            instrumentation.uiAutomation.executeShellCommand("logcat -d -t 60 *:W").use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().readText()
            }
        }.getOrDefault("")
        val handlers = if (Build.VERSION.SDK_INT >= PickRequest.SYSTEM_PICKER_SDK) {
            "system picker apps ${systemPickerHandlers(instrumentation.targetContext.packageManager)}; shell: " +
                shell("cmd package query-activities --brief -a $ACTION_PICK_CONTACTS").trim() +
                // pam-team#737: the API 37.0 image resolves the action to com.android.contactspicker yet shows the
                // chooser's "No apps can perform this action"; these tell a picker that hands off to an
                // unanswered intent apart from a launch the platform redirects, and show the feature flags.
                "\nflags:\n" + shell("aflags list").lineSequence()
                    .filter { "contacts_picker" in it || "contactspicker" in it }.take(20).joinToString("\n") +
                "\ntasks:\n" + shell("dumpsys activity activities").lineSequence()
                    .filter { "Hist " in it || "intent={" in it || "resultTo=" in it }.take(30).joinToString("\n") +
                "\npicker package:\n" + shell("dumpsys package com.android.contactspicker").lineSequence()
                    .filter { "enabled" in it || "permission" in it.lowercase() || "ContactsPicker" in it || "flags=" in it }
                    .take(30).joinToString("\n") +
                "\nstarts:\n" + shell("logcat -d -b main,system -t 400").lineSequence()
                    .filter { "START u" in it || "ActivityTaskManager" in it || "contactspicker" in it || "Resolver" in it || "Chooser" in it }
                    .toList().takeLast(40).joinToString("\n")
        } else {
            "API ${Build.VERSION.SDK_INT}"
        }
        return "foreground ${device.currentPackageName}; launched ${lastIntent()}; $handlers\n" +
            "screen:\n$texts\nlogcat:\n$logcat"
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)

    private class TestContact(val name: String, val phone: String?, val email: String) {
        var rawContactId: Long? = null
        var contactId: Long? = null
    }

    private companion object {
        const val PICKER_TIMEOUT_MS = 20_000L
        const val CONFIRM_POLL_MS = 1_500L
        const val SWIPE_STEPS = 20
        const val ACTION_PICK_CONTACTS = PickRequest.ACTION_PICK_CONTACTS
        /** The picker's confirm button (multiple selection), never "Add contact" and the like. */
        val CONFIRM: Pattern = Pattern.compile("(?i)(done|select|ok|confirm|continue|allow|add)( \\(\\d+\\))?")
        val OTHER_APP: Pattern = Pattern.compile("^(?!dev\\.pam\\.contacts).*")
    }
}
