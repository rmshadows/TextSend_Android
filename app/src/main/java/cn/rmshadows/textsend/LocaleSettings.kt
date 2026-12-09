package cn.rmshadows.textsend

import android.app.Activity
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/** 界面语言。默认中文，不跟随系统，避免装上英文资源后英文手机突然变英文。 */
object LocaleSettings {
    const val ZH = "zh"
    const val EN = "en"

    private const val PREF = "textsend_prefs"
    private const val KEY = "ui_lang"

    @Volatile
    private var english = false

    fun isEnglish(): Boolean = english

    fun get(context: Context): String {
        val raw = context.applicationContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY, ZH)
        return if (raw == EN) EN else ZH
    }

    fun apply(context: Context) {
        val tag = get(context)
        english = tag == EN
        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        if (current != tag) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
        }
    }

    fun choose(activity: Activity, lang: String) {
        val next = if (lang == EN) EN else ZH
        if (next == get(activity)) {
            return
        }
        english = next == EN
        activity.applicationContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, next)
            .commit()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(next))
    }
}
