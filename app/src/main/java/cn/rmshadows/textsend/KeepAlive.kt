package cn.rmshadows.textsend

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * 设置里「连接保活」默认开。开启且会话进行中才拉前台通知。
 * 会话进行中持有 Wi‑Fi 锁，避免空闲时射频休眠把连接掐掉。
 */
object KeepAlive {
    private const val PREF = "textsend_prefs"
    private const val KEY = "keep_alive"
    private const val KEY_QR_AUTO = "qr_auto_connect"
    private const val TAG = "Textsend"

    private lateinit var app: Application
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    var lastStartError: String? = null
        private set

    @Volatile
    var onStartError: ((String) -> Unit)? = null

    @Volatile
    var sessionActive: Boolean = false
        set(value) {
            field = value
            sync()
        }

    /** 当前会话端口。服务端是监听口，客户端是对方端口。 */
    @Volatile
    var sessionPort: Int = 0

    /** 服务已经调用过 startForeground。没到位之前不能 stopService，否则系统会杀进程。 */
    @Volatile
    var foregroundPosted: Boolean = false

    fun init(application: Application) {
        app = application
    }

    fun isEnabled(): Boolean {
        if (!::app.isInitialized) {
            return true
        }
        return app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY, true)
    }

    fun setEnabled(on: Boolean) {
        if (!::app.isInitialized) {
            return
        }
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        sync()
    }

    /** 扫码成功后自动连接。默认开。 */
    fun isQrAutoConnect(): Boolean {
        if (!::app.isInitialized) {
            return true
        }
        return app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_QR_AUTO, true)
    }

    fun setQrAutoConnect(on: Boolean) {
        if (!::app.isInitialized) {
            return
        }
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_QR_AUTO, on).apply()
    }

    fun noteStartError(msg: String) {
        lastStartError = msg
        onStartError?.invoke(msg)
    }

    fun clearStartError() {
        lastStartError = null
    }

    fun sync() {
        if (!::app.isInitialized) {
            return
        }
        holdWifi(sessionActive)
        val i = Intent(app, KeepAliveService::class.java)
        try {
            // 选相册会把主界面停掉，努比亚等机会掐掉局域网套接字；仅用户打开保活时拉前台。
            if (sessionActive && isEnabled()) {
                ContextCompat.startForegroundService(app, i)
            } else if (foregroundPosted) {
                app.stopService(i)
                lastStartError = null
            }
        } catch (e: Exception) {
            noteStartError(e.message ?: e.javaClass.simpleName)
            Log.w(TAG, "keepalive start failed", e)
        }
    }

    private fun holdWifi(on: Boolean) {
        try {
            if (on) {
                val lock = wifiLock ?: run {
                    val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    @Suppress("DEPRECATION")
                    wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "textsend:session").also {
                        it.setReferenceCounted(false)
                        wifiLock = it
                    }
                }
                if (!lock.isHeld) {
                    lock.acquire()
                }
            } else {
                val lock = wifiLock
                if (lock != null && lock.isHeld) {
                    lock.release()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "wifi lock failed", e)
        }
    }
}
