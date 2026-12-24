package ir.callbridge.line

import android.telecom.Call
import android.telecom.CallScreeningService

/**
 * Optional helper for the "real SIM" mode (README, section «حالت واقعی با SIP»).
 *
 * When the user enables "رد خودکار" in the app and grants this app the Call
 * Screening role, incoming cellular calls are rejected. Combined with the
 * carrier conditional call forwarding rule ("forward when busy") to the SIP
 * number, the call is then handled by the SIP bridge instead of this phone.
 */
class LineCallScreeningService : CallScreeningService() {
    override fun onScreenCall(callDetails: Call.Details) {
        val number = try {
            callDetails.handle?.schemeSpecificPart
        } catch (_: Throwable) {
            null
        } ?: "ناشناس"
        val prefs = Prefs(this)
        val reject = prefs.autoReject
        (application as? CallBridgeApp)?.controller?.onLineCallScreened(number, reject)
        val response = CallResponse.Builder()
            .setDisallowCall(reject)
            .setRejectCall(reject)
            .setSkipCallLog(false)
            .setSkipNotification(false)
            .build()
        respondToCall(callDetails, response)
    }
}
