package dev.pam.contacts

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import dev.pam.nativeapp.ActivityResultHost

/**
 * A foreground Activity for the instrumented tests, standing in for the PAM
 * Native activity's [ActivityResultHost]: same request bookkeeping, and a
 * launch that throws (no handler) leaves no callback behind, as in PamActivity.
 */
class ContactsTestActivity : Activity(), ActivityResultHost {
    private val pending = mutableMapOf<Int, (Int, Intent?) -> Unit>()
    private var nextRequest = 1

    /** Every intent launched for a result, in order (main thread). */
    val launched = mutableListOf<Intent>()

    override val isActivityResultHostActive: Boolean
        get() = !isFinishing && !isDestroyed

    override fun launchForResult(intent: Intent, callback: (Int, Intent?) -> Unit) {
        val request = nextRequest++
        pending[request] = callback
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, request)
            launched += intent
        } catch (error: RuntimeException) {
            pending.remove(request)
            throw error
        }
    }

    override fun launchIntentSenderForResult(sender: IntentSender, callback: (Int, Intent?) -> Unit) {
        val request = nextRequest++
        pending[request] = callback
        @Suppress("DEPRECATION")
        startIntentSenderForResult(sender, request, null, 0, 0, 0)
    }

    @Deprecated("Activity result APIs of the platform Activity, as the PAM Native activity uses")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val callback = pending.remove(requestCode)
        if (callback != null) {
            callback(resultCode, data)
        } else {
            @Suppress("DEPRECATION")
            super.onActivityResult(requestCode, resultCode, data)
        }
    }
}
