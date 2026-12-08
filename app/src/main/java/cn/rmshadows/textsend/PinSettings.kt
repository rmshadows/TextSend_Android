package cn.rmshadows.textsend

import android.app.Application
import android.content.Context

/** 服务端固定 PIN（默认关，每次随机） */
object PinSettings {
    private const val PREF = "textsend_prefs"
    private const val KEY_ENABLED = "custom_pin_enabled"
    private const val KEY_PIN = "custom_pin"
    private const val KEY_ROTATE = "app_pin_rotate"
    private const val KEY_ROTATE_SEC = "app_pin_rotate_sec"
    private const val KEY_ROTATE_UNIT = "app_pin_rotate_unit"
    private const val KEY_ROTATE_SYNC = "app_pin_rotate_sync_web"

    private lateinit var app: Application

    fun init(application: Application) {
        app = application
    }

    fun isValidPin(pin: String?): Boolean {
        return pin != null && pin.matches(Regex("^\\d{8}$"))
    }

    fun isEnabled(): Boolean {
        if (!::app.isInitialized) {
            return false
        }
        return prefs().getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(on: Boolean) {
        if (!::app.isInitialized) {
            return
        }
        val edit = prefs().edit().putBoolean(KEY_ENABLED, on)
        if (on) {
            edit.putBoolean(KEY_ROTATE, false)
        }
        edit.apply()
    }

    /** 周期只换 PIN。与固定 PIN 互斥，默认关，间隔默认 30 秒。 */
    fun isRotateEnabled(): Boolean {
        if (!::app.isInitialized || isEnabled()) {
            return false
        }
        return prefs().getBoolean(KEY_ROTATE, false)
    }

    fun setRotateEnabled(on: Boolean) {
        if (!::app.isInitialized) {
            return
        }
        val edit = prefs().edit().putBoolean(KEY_ROTATE, on)
        if (on) {
            edit.putBoolean(KEY_ENABLED, false)
        }
        edit.apply()
    }

    fun getRotateSec(): Int {
        if (!::app.isInitialized) {
            return 30
        }
        val n = prefs().getInt(KEY_ROTATE_SEC, 30)
        return if (n in 10..1800) n else 30
    }

    fun isRotateMinutes(): Boolean {
        if (!::app.isInitialized) {
            return false
        }
        return prefs().getString(KEY_ROTATE_UNIT, "sec") == "min"
    }

    fun isRotateSyncWeb(): Boolean {
        if (!::app.isInitialized) {
            return false
        }
        return prefs().getBoolean(KEY_ROTATE_SYNC, false)
    }

    fun setRotateSyncWeb(on: Boolean) {
        if (!::app.isInitialized) {
            return
        }
        prefs().edit().putBoolean(KEY_ROTATE_SYNC, on).apply()
    }

    fun setRotateUnit(minutes: Boolean) {
        if (!::app.isInitialized) {
            return
        }
        prefs().edit().putString(KEY_ROTATE_UNIT, if (minutes) "min" else "sec").apply()
    }

    /** 秒 10–1800，分钟 1–30。合法返回 null。 */
    fun rotateReject(raw: Int, minutes: Boolean): String? {
        if (minutes) {
            if (raw < 1) {
                return "间隔最低 1 分钟，不足 1 分钟请改用秒"
            }
            if (raw > 30) {
                return "间隔最高 30 分钟"
            }
            return null
        }
        if (raw < 10) {
            return "间隔最低 10 秒"
        }
        if (raw > 1800) {
            return "间隔最高 30 分钟（1800 秒）"
        }
        return null
    }

    fun setRotateSec(sec: Int): Boolean {
        if (!::app.isInitialized || sec !in 10..1800) {
            return false
        }
        prefs().edit().putInt(KEY_ROTATE_SEC, sec).apply()
        return true
    }

    fun getPin(): String {
        if (!::app.isInitialized) {
            return ""
        }
        val pin = prefs().getString(KEY_PIN, "") ?: ""
        return if (isValidPin(pin)) pin else ""
    }

    fun setPin(pin: String) {
        if (!::app.isInitialized) {
            return
        }
        val s = pin.trim()
        if (s.isNotEmpty() && !isValidPin(s)) {
            return
        }
        prefs().edit().putString(KEY_PIN, s).apply()
    }

    private fun prefs() = app.getSharedPreferences(PREF, Context.MODE_PRIVATE)
}
