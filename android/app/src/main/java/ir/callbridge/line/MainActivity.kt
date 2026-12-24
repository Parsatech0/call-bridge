package ir.callbridge.line

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val controller: CallBridgeController
        get() = (application as CallBridgeApp).controller

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by controller.ui.collectAsStateWithLifecycle()
            CallBridgeTheme {
                CallBridgeScreen(
                    state = state,
                    onServerUrlChange = controller::setServerUrlInput,
                    onConnect = { controller.connectToServer() },
                    onResetPairing = { controller.resetPairing() },
                    onStartDemoCall = { caller -> controller.startDemoCall(caller) },
                    onEndCall = { controller.endCall() },
                    onToggleMute = { controller.toggleMute() },
                    onAutoRejectChange = { controller.setAutoReject(it) },
                    onForwardingNumberChange = { controller.setForwardingNumber(it) },
                    onOpenDialerForForwarding = { number -> openForwardingDialer(number) },
                    onRequestCallScreeningRole = { requestCallScreeningRole() },
                    onDismissMessage = { controller.clearMessages() },
                )
            }
        }
    }

    /** Opens the dialer pre-filled with the GSM unconditional call-forwarding code. */
    private fun openForwardingDialer(number: String) {
        val target = number.trim()
        if (target.isEmpty()) {
            Toast.makeText(this, "اول شماره مقصد فورواردینگ را وارد کنید", Toast.LENGTH_SHORT).show()
            return
        }
        val code = "*21*$target#"
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(code)))
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "امکان باز کردن شماره‌گیر نبود", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestCallScreeningRole() {
        val roleManager = getSystemService(Context.ROLE_SERVICE) as? RoleManager
        if (roleManager == null) {
            Toast.makeText(this, "مدیریت نقش‌ها در این دستگاه در دسترس نیست", Toast.LENGTH_SHORT).show()
            return
        }
        if (roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && !roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)) {
            try {
                startActivity(roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
            } catch (_: Exception) {
                Toast.makeText(this, "امکان درخواست دسترسی نبود", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(this, "این قابلیت یا از قبل فعال است یا در دستگاه پشتیبانی نمی‌شود", Toast.LENGTH_SHORT).show()
        }
    }
}
