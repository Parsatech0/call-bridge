package ir.callbridge.line

import android.app.Application

class CallBridgeApp : Application() {
    lateinit var controller: CallBridgeController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = CallBridgeController(this)
    }
}
