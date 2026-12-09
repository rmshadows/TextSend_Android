package cn.rmshadows.textsend

import android.app.Application
import protocol.FileNames

class TextsendApp : Application() {
    override fun onCreate() {
        LocaleSettings.apply(this)
        Lang.bind(this)
        ThemeSettings.applyNightMode(ThemeSettings.get(this))
        super.onCreate()
        FileNames.init(this)
        KeepAlive.init(this)
        PinSettings.init(this)
        SendPrefs.init(this)
        ClientConnectionSettings.init(this)
        LanDiscover.init(this)
        LanAuthGate.init(this)
    }
}
