package ir.callbridge.line

import android.content.Context

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("callbridge", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString(KEY_SERVER_URL, null) ?: DEFAULT_SERVER_URL
        set(value) {
            sp.edit().putString(KEY_SERVER_URL, value).apply()
        }

    var token: String?
        get() = sp.getString(KEY_TOKEN, null)
        set(value) {
            sp.edit().putString(KEY_TOKEN, value).apply()
        }

    var code: String?
        get() = sp.getString(KEY_CODE, null)
        set(value) {
            sp.edit().putString(KEY_CODE, value).apply()
        }

    var autoReject: Boolean
        get() = sp.getBoolean(KEY_AUTO_REJECT, false)
        set(value) {
            sp.edit().putBoolean(KEY_AUTO_REJECT, value).apply()
        }

    var forwardingNumber: String
        get() = sp.getString(KEY_FORWARDING_NUMBER, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_FORWARDING_NUMBER, value).apply()
        }

    companion object {
        /** 10.0.2.2 is the host machine as seen from the Android emulator. */
        const val DEFAULT_SERVER_URL = "ws://10.0.2.2:8787/ws"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_TOKEN = "token"
        private const val KEY_CODE = "code"
        private const val KEY_AUTO_REJECT = "auto_reject"
        private const val KEY_FORWARDING_NUMBER = "forwarding_number"
    }
}
