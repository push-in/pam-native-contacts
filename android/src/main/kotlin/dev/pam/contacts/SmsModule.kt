package dev.pam.contacts

import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.modules.NativeModule

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue

/**
 * The SMS composer, only for apps with `"plugins": {"contacts": {"sms": true}}` in pam-native.json.
 * That option merges the `smsto:` query and the [OPTION] meta-data; without it the module answers
 * unavailable and refuses to compose, as on iOS, where the composer is not even compiled.
 */
class SmsModule(
    private val activity: Context,
    private val enabled: () -> Boolean = { optionEnabled(activity) },
) : NativeModule {
    private val main = Handler(Looper.getMainLooper())

    override fun invoke(method: String, payload: ByteArray, completion: ModuleCompletion) {
        main.post {
            runCatching {
                when (method) {
                    "isAvailable" -> availability(completion)
                    "compose" -> compose(payload, completion)
                    else -> error("Unknown SMS method $method")
                }
            }.onFailure { error ->
                completion.complete(
                    ModuleResultStatus.FAILURE,
                    (error.message ?: "SMS operation failed").toByteArray(),
                )
            }
        }
    }

    private fun availability(completion: ModuleCompletion) {
        val available = enabled() && smsIntent(listOf("0"), "").resolveActivity(activity.packageManager) != null
        completion.complete(
            ModuleResultStatus.SUCCESS,
            WireMap.encode(mapOf("available" to WireValue.Flag(available))),
        )
    }

    private fun compose(payload: ByteArray, completion: ModuleCompletion) {
        require(enabled()) { OPTION_OFF }
        val values = WireMap.decode(payload)
        val recipients = values.text("recipients").lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .toList()
        require(recipients.isNotEmpty()) { "SMS requires at least one recipient" }
        require(recipients.size <= 50) { "SMS supports at most 50 recipients" }
        require(recipients.all { it.toByteArray().size <= 128 }) { "SMS recipient is too long" }
        val body = values.text("body")
        require(body.toByteArray().size <= 10_000) { "SMS body is too long" }
        val intent = smsIntent(recipients, body)
        require(intent.resolveActivity(activity.packageManager) != null) {
            "No SMS application is available"
        }
        if (activity !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(intent)
        completion.complete(ModuleResultStatus.SUCCESS, ByteArray(0))
    }

    companion object {
        /** `<meta-data>` the `sms` option merges into `<application>`. */
        const val OPTION = "dev.pam.contacts.sms"
        const val OPTION_OFF =
            "The SMS composer is off: add \"plugins\": {\"contacts\": {\"sms\": true}} to pam-native.json"

        internal fun optionEnabled(context: Context): Boolean = runCatching {
            val packageManager = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(
                    context.packageName,
                    PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            }
            info.metaData?.getBoolean(OPTION, false) == true
        }.getOrDefault(false)

        internal fun smsIntent(recipients: List<String>, body: String): Intent =
            Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.fromParts("smsto", recipients.joinToString(";"), null)
                if (body.isNotEmpty()) putExtra("sms_body", body)
            }
    }

    private fun Map<String, WireValue>.text(key: String): String =
        (this[key] as? WireValue.Text)?.value ?: ""
}
