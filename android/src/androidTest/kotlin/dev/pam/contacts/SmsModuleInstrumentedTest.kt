package dev.pam.contacts

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmsModuleInstrumentedTest {
    @Test
    fun composerIntentTargetsOnlySmsAppsAndCarriesDraft() {
        val intent = SmsModule.smsIntent(
            listOf("+5511999990000", "+5511888880000"),
            "Convite do Zé Chat",
        )

        assertEquals(Intent.ACTION_SENDTO, intent.action)
        assertEquals("smsto", intent.data?.scheme)
        assertEquals(
            "+5511999990000;+5511888880000",
            intent.data?.schemeSpecificPart,
        )
        assertEquals("Convite do Zé Chat", intent.getStringExtra("sms_body"))
    }

    @Test
    fun pluginManifestMakesTheSmsComposerVisible() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // The shell sees every package; the app only what its merged manifest queries
        // (Android 11+ package visibility; the host manifest no longer queries smsto:).
        val output = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(
                "cmd package query-activities --brief -a android.intent.action.SENDTO -d smsto:0",
            ),
        ).bufferedReader().use { it.readText() }
        assumeTrue("no SMS app on this device", output.lines().any { '/' in it })

        val intent = SmsModule.smsIntent(listOf("0"), "")
        assertNotNull(intent.resolveActivity(instrumentation.targetContext.packageManager))
    }

    @Test
    fun emptyBodyDoesNotAddAnSmsExtra() {
        val intent = SmsModule.smsIntent(listOf("+5511999990000"), "")

        assertEquals(false, intent.hasExtra("sms_body"))
    }

    @Test
    fun theSmsOptionFragmentTurnsTheComposerOn() {
        // The harness merges android/src/sms/AndroidManifest.xml, as an app with
        // "plugins": {"contacts": {"sms": true}} does.
        assertTrue(SmsModule.optionEnabled(InstrumentationRegistry.getInstrumentation().targetContext))
    }

    @Test
    fun withoutTheSmsOptionTheComposerIsUnavailableAndRefusesToOpen() {
        val module = SmsModule(InstrumentationRegistry.getInstrumentation().targetContext, enabled = { false })

        val availability = call(module, "isAvailable", emptyMap())
        assertEquals(ModuleResultStatus.SUCCESS, availability.first)
        assertEquals(WireValue.Flag(false), WireMap.decode(availability.second)["available"])

        val compose = call(
            module,
            "compose",
            mapOf("recipients" to WireValue.Text("+5511999990000"), "body" to WireValue.Text("Oi")),
        )
        assertEquals(ModuleResultStatus.FAILURE, compose.first)
        assertEquals(SmsModule.OPTION_OFF, String(compose.second))
    }

    private fun call(
        module: SmsModule,
        method: String,
        values: Map<String, WireValue>,
    ): Pair<ModuleResultStatus, ByteArray> {
        val done = CountDownLatch(1)
        val result = AtomicReference<Pair<ModuleResultStatus, ByteArray>>()
        module.invoke(method, WireMap.encode(values)) { status, payload ->
            result.set(status to payload)
            done.countDown()
        }
        assertTrue("no answer to $method", done.await(5, TimeUnit.SECONDS))
        return result.get()
    }
}
