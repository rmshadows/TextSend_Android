package cn.rmshadows.textsend.fragments

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.graphics.Rect
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.fragment.app.Fragment
import cn.rmshadows.textsend.ClientConnectionSettings
import cn.rmshadows.textsend.FileTransfer
import cn.rmshadows.textsend.LanAuthGate
import cn.rmshadows.textsend.Lang
import cn.rmshadows.textsend.LocaleSettings
import cn.rmshadows.textsend.LanDiscover
import cn.rmshadows.textsend.PinSettings
import cn.rmshadows.textsend.KeepAlive
import cn.rmshadows.textsend.R
import cn.rmshadows.textsend.ReceiveFolder
import cn.rmshadows.textsend.SendPrefs
import cn.rmshadows.textsend.ThemeSettings
import cn.rmshadows.textsend.WebBounce
import cn.rmshadows.textsend.WebHost
import cn.rmshadows.textsend.databinding.FragmentSettingsBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputLayout
import protocol.FileNames
import protocol.TsServer

class SettingsFragment : Fragment() {
    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private var applying = false
    /** 设置页黑名单草稿；保存时写回。 */
    private val blacklistItems = LinkedHashSet<String>()
    private var blacklistEditing: String? = null
    private val webBlacklistItems = LinkedHashSet<String>()
    private var webBlacklistEditing: String? = null
    private var imeLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var imeFocusListener: ViewTreeObserver.OnGlobalFocusChangeListener? = null
    private var imeScrollPosted = false
    /** 当前输入框按分钟显示。存盘仍是秒。 */
    private var pinRotateMinutes = false
    private var shortRotateMinutes = false

    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        applying = true
        binding.keepAliveSwitch.isChecked = granted
        applying = false
        KeepAlive.setEnabled(granted)
        if (!granted) {
            Toast.makeText(context, Lang.user("没有通知权限，保活通知出不来"), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        showStoredSettings()
        bindThemeCards()
        showSettingsPage(true)
        binding.settingsPageGeneral.setOnClickListener { showSettingsPage(true) }
        binding.settingsPageCompat.setOnClickListener { showSettingsPage(false) }
        binding.langZh.setOnClickListener { LocaleSettings.choose(requireActivity(), LocaleSettings.ZH) }
        binding.langEn.setOnClickListener { LocaleSettings.choose(requireActivity(), LocaleSettings.EN) }
        watchIme(binding.settingsScroll)
        binding.keepAliveSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            if (checked && Build.VERSION.SDK_INT >= 33 && !hasNotifPermission()) {
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return@setOnCheckedChangeListener
            }
            KeepAlive.setEnabled(checked)
        }
        val openNotifSettings = View.OnLongClickListener {
            openAppNotificationSettings()
            true
        }
        binding.keepAliveSwitch.setOnLongClickListener(openNotifSettings)
        binding.keepAliveRow.setOnLongClickListener(openNotifSettings)
        binding.qrAutoSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            KeepAlive.setQrAutoConnect(checked)
        }
        binding.rememberConnectionSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            ClientConnectionSettings.setRememberEnabled(checked)
        }
        binding.lanDiscoverSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            LanDiscover.setEnabled(checked)
            syncLanPortUi(checked)
            binding.lanDiscoverMode.isEnabled = checked
            binding.lanAnnounceSwitch.isEnabled = checked
        }
        binding.lanPortFollowSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            LanDiscover.setPortFollow(checked)
            syncLanPortUi(LanDiscover.isEnabled())
        }
        binding.lanAnnounceSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            LanDiscover.setAnnounce(checked)
        }
        binding.lanDiscoverMode.setOnCheckedChangeListener { _, id ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            LanDiscover.setAuto(id == R.id.lanDiscoverAuto)
        }
        binding.lanPauseSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            LanDiscover.setPauseWhenConnected(checked)
        }
        binding.lanDiscoverPortInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus || applying) {
                return@setOnFocusChangeListener
            }
            val port = binding.lanDiscoverPortInput.text?.toString()?.trim()?.toIntOrNull()
            if (port == null || !LanDiscover.setPort(port)) {
                Toast.makeText(context, R.string.settings_lan_port_invalid, Toast.LENGTH_SHORT).show()
                binding.lanDiscoverPortInput.setText(LanDiscover.getPort().toString())
            }
        }
        binding.authRateInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus || applying) {
                return@setOnFocusChangeListener
            }
            val n = binding.authRateInput.text?.toString()?.trim()?.toIntOrNull()
            if (n == null || !LanAuthGate.setRatePerMin(n)) {
                Toast.makeText(context, R.string.settings_auth_rate_invalid, Toast.LENGTH_SHORT).show()
                binding.authRateInput.setText(LanAuthGate.getRatePerMin().toString())
            }
        }
        binding.authCooldownInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus || applying) {
                return@setOnFocusChangeListener
            }
            val n = binding.authCooldownInput.text?.toString()?.trim()?.toIntOrNull()
            if (n == null || !LanAuthGate.setCooldownSec(n)) {
                Toast.makeText(context, R.string.settings_auth_cooldown_invalid, Toast.LENGTH_SHORT).show()
                binding.authCooldownInput.setText(LanAuthGate.getCooldownSec().toString())
            }
        }
        binding.authBlacklistAdd.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER
                    && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_DONE || enter) {
                commitBlacklistAdd()
                true
            } else {
                false
            }
        }
        binding.webExclusiveSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            val turningOn = checked && !SendPrefs.isWebAppExclusive()
            SendPrefs.setWebAppExclusive(checked)
            if (turningOn && TsServer.isRunningCurrent() && WebHost.isRunning()) {
                WebHost.stop()
                Toast.makeText(context, R.string.server_exclusive_stopped_web, Toast.LENGTH_SHORT).show()
            }
        }
        binding.webBlacklistAdd.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER
                    && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_DONE || enter) {
                commitWebBlacklistAdd()
                true
            } else {
                false
            }
        }
        binding.customPinSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            if (checked && !PinSettings.isValidPin(binding.customPinInput.text?.toString())) {
                applying = true
                binding.customPinSwitch.isChecked = false
                applying = false
                Toast.makeText(context, R.string.settings_custom_pin_invalid, Toast.LENGTH_SHORT).show()
                return@setOnCheckedChangeListener
            }
            PinSettings.setEnabled(checked)
            if (checked) {
                applying = true
                binding.pinRotateSwitch.isChecked = false
                applying = false
            }
            syncPinRotateUi()
        }
        binding.customPinInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus || applying) {
                return@setOnFocusChangeListener
            }
            val pin = binding.customPinInput.text?.toString()?.trim() ?: ""
            if (pin.isNotEmpty() && !PinSettings.isValidPin(pin)) {
                Toast.makeText(context, R.string.settings_custom_pin_invalid, Toast.LENGTH_SHORT).show()
                binding.customPinInput.setText(PinSettings.getPin())
                return@setOnFocusChangeListener
            }
            PinSettings.setPin(pin)
        }
        binding.pinRotateSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            PinSettings.setRotateEnabled(checked)
            if (checked) {
                applying = true
                binding.customPinSwitch.isChecked = false
                applying = false
            }
            syncPinRotateUi()
        }
        binding.pinRotateInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                commitPinRotateSec()
            }
        }
        binding.pinRotateInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                commitPinRotateSec()
                true
            } else {
                false
            }
        }
        binding.pinRotateUnitSec.setOnClickListener { switchPinUnit(false) }
        binding.pinRotateUnitMin.setOnClickListener { switchPinUnit(true) }
        binding.pinRotateSyncSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            PinSettings.setRotateSyncWeb(checked)
            if (!checked) {
                showShortRotateAmount()
            }
            syncShortCodeUi()
        }
        binding.shortCodeSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            SendPrefs.setWebShortCodeEnabled(checked)
            syncShortCodeUi()
        }
        binding.shortCodeRotateSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            SendPrefs.setWebShortCodeRotate(checked)
            syncShortCodeUi()
        }
        binding.shortCodeRotateInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !binding.pinRotateSyncSwitch.isChecked) {
                commitShortRotateSec()
            }
        }
        binding.shortRotateUnitSec.setOnClickListener { switchShortUnit(false) }
        binding.shortRotateUnitMin.setOnClickListener { switchShortUnit(true) }
        binding.shortCodeRotateInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                commitShortRotateSec()
                true
            } else {
                false
            }
        }
        binding.webBounceSwitch.setOnCheckedChangeListener { _, checked ->
            if (applying) {
                return@setOnCheckedChangeListener
            }
            if (checked) {
                val err = WebBounce.validateBase(binding.webBounceBaseInput.text?.toString())
                if (err != null) {
                    applying = true
                    binding.webBounceSwitch.isChecked = false
                    applying = false
                    Toast.makeText(context, Lang.user(err), Toast.LENGTH_SHORT).show()
                    return@setOnCheckedChangeListener
                }
            }
            SendPrefs.setWebBounceEnabled(checked)
            syncBounceUi()
        }
        binding.webBounceBaseInput.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                commitBounceBase()
            }
        }
        refreshCacheSize()
        binding.buttonClearCache.setOnClickListener {
            val n = FileTransfer.clearSendCache(requireContext())
            if (n < 0) {
                Toast.makeText(context, Lang.user("发送中不能清除缓存"), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            refreshCacheSize()
            Toast.makeText(context, getString(R.string.settings_cache_cleared, FileTransfer.formatBytes(n)), Toast.LENGTH_SHORT).show()
        }
        binding.inboxPathText.text = getString(
            R.string.settings_inbox_hint,
            FileNames.FOLDER
        )
        binding.buttonOpenInbox.setOnClickListener {
            ReceiveFolder.openManager(requireContext())
        }
        binding.buttonBrowseInbox.setOnClickListener {
            ReceiveFolder.browse(requireContext())
        }
        binding.buttonResetSettings.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.settings_reset)
                .setMessage(R.string.settings_reset_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_reset) { _, _ -> resetSettings() }
                .show()
        }
        binding.buttonHelp.setOnClickListener {
            val body = layoutInflater.inflate(R.layout.dialog_help, null)
            body.findViewById<android.widget.TextView>(R.id.helpBody).text =
                HtmlCompat.fromHtml(
                    getString(R.string.about_help),
                    HtmlCompat.FROM_HTML_MODE_LEGACY
                )
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.settings_help)
                .setView(body)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            refreshCacheSize()
            applying = true
            binding.keepAliveSwitch.isChecked = KeepAlive.isEnabled()
            applying = false
        }
    }

    private fun hasNotifPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 33) {
            return true
        }
        return ContextCompat.checkSelfPermission(
            requireContext(),
            Manifest.permission.POST_NOTIFICATIONS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun openAppNotificationSettings() {
        val ctx = context ?: return
        val pkg = ctx.packageName
        val intents = listOf(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.fromParts("package", pkg, null))
        )
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        Toast.makeText(ctx, Lang.user("打不开系统通知设置"), Toast.LENGTH_SHORT).show()
    }

    private fun showStoredSettings() {
        applying = true
        binding.keepAliveSwitch.isChecked = KeepAlive.isEnabled()
        binding.qrAutoSwitch.isChecked = KeepAlive.isQrAutoConnect()
        binding.rememberConnectionSwitch.isChecked = ClientConnectionSettings.isRememberEnabled()
        binding.lanDiscoverSwitch.isChecked = LanDiscover.isEnabled()
        binding.lanPauseSwitch.isChecked = LanDiscover.isPauseWhenConnected()
        binding.lanPortFollowSwitch.isChecked = LanDiscover.isPortFollow()
        syncLanPortUi(LanDiscover.isEnabled())
        binding.lanDiscoverMode.isEnabled = LanDiscover.isEnabled()
        binding.lanAnnounceSwitch.isChecked = LanDiscover.isAnnounce()
        binding.lanAnnounceSwitch.isEnabled = LanDiscover.isEnabled()
        if (LanDiscover.isAuto()) {
            binding.lanDiscoverAuto.isChecked = true
        } else {
            binding.lanDiscoverManual.isChecked = true
        }
        binding.authRateInput.setText(LanAuthGate.getRatePerMin().toString())
        binding.authCooldownInput.setText(LanAuthGate.getCooldownSec().toString())
        loadBlacklistDraft()
        binding.webExclusiveSwitch.isChecked = SendPrefs.isWebAppExclusive()
        loadWebBlacklistDraft()
        binding.customPinSwitch.isChecked = PinSettings.isEnabled()
        binding.customPinInput.setText(PinSettings.getPin())
        binding.pinRotateSwitch.isChecked = PinSettings.isRotateEnabled()
        binding.pinRotateSyncSwitch.isChecked = PinSettings.isRotateSyncWeb()
        showPinRotateAmount()
        showShortRotateAmount()
        binding.shortCodeSwitch.isChecked = SendPrefs.isWebShortCodeEnabled()
        binding.shortCodeRotateSwitch.isChecked = SendPrefs.isWebShortCodeRotateSaved()
        binding.webBounceSwitch.isChecked = SendPrefs.isWebBounceEnabled()
        binding.webBounceBaseInput.setText(SendPrefs.getWebBounceBase())
        applying = false
        syncPinRotateUi()
        syncShortCodeUi()
        syncBounceUi()
    }

    private fun showSettingsPage(general: Boolean) {
        binding.settingsGeneral.visibility = if (general) View.VISIBLE else View.GONE
        binding.settingsCompat.visibility = if (general) View.GONE else View.VISIBLE
        binding.settingsScroll.scrollTo(0, 0)
        paintSettingsTab(binding.settingsPageGeneral, general)
        paintSettingsTab(binding.settingsPageCompat, !general)
        val english = LocaleSettings.get(requireContext()) == LocaleSettings.EN
        paintSettingsTab(binding.langZh, !english)
        paintSettingsTab(binding.langEn, english)
    }

    /** 选中的一截填上主题色，另一截留在轨道里。 */
    private fun paintSettingsTab(button: MaterialButton, selected: Boolean) {
        val ta = requireContext().obtainStyledAttributes(
            intArrayOf(
                com.google.android.material.R.attr.colorPrimary,
                com.google.android.material.R.attr.colorOnPrimary,
                com.google.android.material.R.attr.colorOnSurfaceVariant
            )
        )
        val primary = ta.getColor(0, 0)
        val onPrimary = ta.getColor(1, 0)
        val muted = ta.getColor(2, 0)
        ta.recycle()
        if (selected) {
            button.backgroundTintList = ColorStateList.valueOf(primary)
            button.setTextColor(onPrimary)
            button.setTypeface(button.typeface, Typeface.BOLD)
        } else {
            button.backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            button.setTextColor(muted)
            button.setTypeface(Typeface.create(button.typeface, Typeface.NORMAL))
        }
    }

    private fun syncPinRotateUi() {
        val fixed = binding.customPinSwitch.isChecked
        val edit = !fixed && binding.pinRotateSwitch.isChecked
        binding.pinRotateSwitch.isEnabled = !fixed
        setFieldEnabled(binding.pinRotateInput, edit)
        binding.pinRotateUnitSec.isEnabled = edit
        binding.pinRotateUnitMin.isEnabled = edit
        // 先输入再开开关。关着时如果框是灰的，8 位永远填不进去。
        setFieldEnabled(binding.customPinInput, true)
    }

    /** 短码总开关开着就能改间隔。同步开着时这一栏只展示 PIN 的间隔。 */
    private fun syncShortCodeUi() {
        val on = binding.shortCodeSwitch.isChecked
        val follow = binding.pinRotateSyncSwitch.isChecked
        binding.shortCodeRotateSwitch.isEnabled = on
        val edit = on && binding.shortCodeRotateSwitch.isChecked && !follow
        setFieldEnabled(binding.shortCodeRotateInput, edit)
        binding.shortRotateUnitSec.isEnabled = edit
        binding.shortRotateUnitMin.isEnabled = edit
        if (follow) {
            mirrorShortFromPin()
        }
    }

    private fun setFieldEnabled(input: TextView, enabled: Boolean) {
        input.isEnabled = enabled
        var node = input.parent
        repeat(4) {
            val current = node
            if (current is TextInputLayout) {
                current.isEnabled = enabled
                return
            }
            node = current?.parent
        }
    }

    private fun syncBounceUi() {
        binding.webBounceBaseInput.isEnabled = true
    }

    private fun showPinRotateAmount() {
        val sec = PinSettings.getRotateSec()
        val minutes = PinSettings.isRotateMinutes() && sec >= 60 && sec % 60 == 0
        pinRotateMinutes = minutes
        binding.pinRotateInput.setText(if (minutes) (sec / 60).toString() else sec.toString())
        paintPinUnit()
    }

    private fun paintPinUnit() {
        paintSettingsTab(binding.pinRotateUnitSec, !pinRotateMinutes)
        paintSettingsTab(binding.pinRotateUnitMin, pinRotateMinutes)
    }

    private fun switchPinUnit(minutes: Boolean) {
        if (minutes == pinRotateMinutes) {
            paintPinUnit()
            return
        }
        val n = binding.pinRotateInput.text?.toString()?.trim()?.toIntOrNull()
        if (n == null) {
            Toast.makeText(context, Lang.user("请先填写整数"), Toast.LENGTH_SHORT).show()
            paintPinUnit()
            return
        }
        if (minutes) {
            if (n >= 60 && n % 60 == 0 && n / 60 <= 30) {
                pinRotateMinutes = true
                binding.pinRotateInput.setText((n / 60).toString())
            } else if (n in 1..30) {
                pinRotateMinutes = true
            } else {
                Toast.makeText(context, Lang.user(if (n > 30) "换成分钟须是整分，或先改成 1–30" else "请先改成 1–30 再换成分钟"), Toast.LENGTH_SHORT).show()
                paintPinUnit()
                return
            }
        } else {
            if (n < 1 || n > 30) {
                Toast.makeText(context, Lang.user("分钟须为 1–30 的整数"), Toast.LENGTH_SHORT).show()
                paintPinUnit()
                return
            }
            pinRotateMinutes = false
            binding.pinRotateInput.setText((n * 60).toString())
        }
        paintPinUnit()
        commitPinRotateSec()
    }

    private fun commitPinRotateSec() {
        val n = binding.pinRotateInput.text?.toString()?.trim()?.toIntOrNull()
        if (n == null) {
            Toast.makeText(context, Lang.user("请填写更换间隔"), Toast.LENGTH_SHORT).show()
            showPinRotateAmount()
            return
        }
        val why = PinSettings.rotateReject(n, pinRotateMinutes)
        if (why != null) {
            Toast.makeText(context, Lang.user(why), Toast.LENGTH_SHORT).show()
            showPinRotateAmount()
            return
        }
        val sec = if (pinRotateMinutes) n * 60 else n
        if (!PinSettings.setRotateSec(sec)) {
            Toast.makeText(context, Lang.user("间隔须为 10–1800 秒"), Toast.LENGTH_SHORT).show()
            showPinRotateAmount()
            return
        }
        PinSettings.setRotateUnit(pinRotateMinutes)
        if (binding.pinRotateSyncSwitch.isChecked) {
            mirrorShortFromPin()
        }
    }

    private fun showShortRotateAmount() {
        if (PinSettings.isRotateSyncWeb()) {
            mirrorShortFromPin()
            return
        }
        val sec = SendPrefs.getWebShortCodeRotateSec()
        val minutes = SendPrefs.isShortRotateMinutes() && sec >= 60 && sec % 60 == 0
        shortRotateMinutes = minutes
        binding.shortCodeRotateInput.setText(if (minutes) (sec / 60).toString() else sec.toString())
        paintShortUnit()
    }

    private fun paintShortUnit() {
        paintSettingsTab(binding.shortRotateUnitSec, !shortRotateMinutes)
        paintSettingsTab(binding.shortRotateUnitMin, shortRotateMinutes)
    }

    private fun mirrorShortFromPin() {
        shortRotateMinutes = pinRotateMinutes
        binding.shortCodeRotateInput.setText(binding.pinRotateInput.text)
        paintShortUnit()
    }

    private fun switchShortUnit(minutes: Boolean) {
        if (binding.pinRotateSyncSwitch.isChecked || minutes == shortRotateMinutes) {
            paintShortUnit()
            return
        }
        val n = binding.shortCodeRotateInput.text?.toString()?.trim()?.toIntOrNull()
        if (n == null) {
            Toast.makeText(context, Lang.user("请先填写整数"), Toast.LENGTH_SHORT).show()
            paintShortUnit()
            return
        }
        if (minutes) {
            if (n >= 60 && n % 60 == 0 && n / 60 <= 30) {
                shortRotateMinutes = true
                binding.shortCodeRotateInput.setText((n / 60).toString())
            } else if (n in 1..30) {
                shortRotateMinutes = true
            } else {
                Toast.makeText(context, Lang.user(if (n > 30) "换成分钟须是整分，或先改成 1–30" else "请先改成 1–30 再换成分钟"), Toast.LENGTH_SHORT).show()
                paintShortUnit()
                return
            }
        } else {
            if (n < 1 || n > 30) {
                Toast.makeText(context, Lang.user("分钟须为 1–30 的整数"), Toast.LENGTH_SHORT).show()
                paintShortUnit()
                return
            }
            shortRotateMinutes = false
            binding.shortCodeRotateInput.setText((n * 60).toString())
        }
        paintShortUnit()
        commitShortRotateSec()
    }

    private fun commitShortRotateSec() {
        if (binding.pinRotateSyncSwitch.isChecked) {
            return
        }
        val n = binding.shortCodeRotateInput.text?.toString()?.trim()?.toIntOrNull()
        if (n == null) {
            Toast.makeText(context, Lang.user("请填写短码更换间隔"), Toast.LENGTH_SHORT).show()
            showShortRotateAmount()
            return
        }
        val why = PinSettings.rotateReject(n, shortRotateMinutes)
        if (why != null) {
            Toast.makeText(context, Lang.user(why), Toast.LENGTH_SHORT).show()
            showShortRotateAmount()
            return
        }
        val sec = if (shortRotateMinutes) n * 60 else n
        if (!SendPrefs.setWebShortCodeRotateSec(sec)) {
            Toast.makeText(context, Lang.user("间隔须为 10–1800 秒"), Toast.LENGTH_SHORT).show()
            showShortRotateAmount()
            return
        }
        SendPrefs.setShortRotateUnit(shortRotateMinutes)
    }

    private fun commitBounceBase() {
        val raw = binding.webBounceBaseInput.text?.toString()?.trim() ?: ""
        val expanded = WebBounce.expandBase(raw)
        if (expanded == null) {
            Toast.makeText(context, Lang.user(WebBounce.validateBase(raw) ?: "跳转页地址无效"), Toast.LENGTH_SHORT).show()
            if (binding.webBounceSwitch.isChecked) {
                applying = true
                binding.webBounceSwitch.isChecked = false
                applying = false
                SendPrefs.setWebBounceEnabled(false)
            }
            return
        }
        if (binding.webBounceSwitch.isChecked && expanded.isEmpty()) {
            Toast.makeText(context, Lang.user("请填写跳转页地址"), Toast.LENGTH_SHORT).show()
            applying = true
            binding.webBounceSwitch.isChecked = false
            applying = false
            SendPrefs.setWebBounceEnabled(false)
            return
        }
        if (expanded != raw) {
            binding.webBounceBaseInput.setText(expanded)
        }
        SendPrefs.setWebBounceBase(expanded)
    }

    private fun syncLanPortUi(discoverOn: Boolean) {
        val follow = LanDiscover.isPortFollow()
        binding.lanPauseSwitch.isEnabled = discoverOn
        binding.lanPortFollowSwitch.isEnabled = discoverOn
        binding.lanDiscoverPortInput.setText(LanDiscover.getPort().toString())
        binding.lanDiscoverPortInput.isEnabled = discoverOn && !follow
    }

    private fun resetSettings() {
        val ctx = context ?: return
        val themeWas = ThemeSettings.get(ctx)
        val langWas = LocaleSettings.get(ctx)
        ctx.getSharedPreferences("textsend_prefs", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("keep_alive", false)
            .putBoolean("qr_auto_connect", true)
            .putBoolean("client_remember_enabled", false)
            .remove("client_last_ip")
            .remove("client_last_port")
            .remove("client_last_pin")
            .putBoolean("lan_discover", false)
            .putBoolean("lan_discover_auto", true)
            .putBoolean("lan_discover_announce", true)
            .putBoolean("lan_discover_pause", true)
            .putBoolean("lan_discover_port_follow", true)
            .putInt("lan_discover_port", 54300)
            .putInt("connect_port", 54300)
            .putInt("auth_rate_per_min", 3)
            .putInt("auth_cooldown_sec", 10)
            .putString("auth_blacklist", "")
            .putString("send_target", "all")
            .putBoolean("web_app_exclusive", false)
            .putString("web_blacklist", "")
            .putBoolean("custom_pin_enabled", false)
            .putString("custom_pin", "")
            .putBoolean("app_pin_rotate", false)
            .putInt("app_pin_rotate_sec", 30)
            .putString("app_pin_rotate_unit", "sec")
            .putBoolean("app_pin_rotate_sync_web", false)
            .putBoolean("web_short_code", false)
            .putBoolean("web_short_code_rotate", false)
            .putInt("web_short_code_rotate_sec", 180)
            .putString("web_short_code_rotate_unit", "sec")
            .putBoolean("web_bounce", false)
            .putString("web_bounce_base", "")
            .putString("ui_lang", LocaleSettings.ZH)
            .commit()
        KeepAlive.setEnabled(false)
        LanDiscover.setEnabled(false)
        SendPrefs.setSendTarget(SendPrefs.TARGET_ALL)
        SendPrefs.setWebAppExclusive(false)
        SendPrefs.setWebBlacklist(emptyList())
        showStoredSettings()
        val langChanged = langWas != LocaleSettings.ZH
        if (langChanged) {
            LocaleSettings.apply(ctx)
        }
        if (themeWas != ThemeSettings.DEFAULT) {
            applying = true
            ThemeSettings.applyChoice(requireActivity(), ThemeSettings.DEFAULT)
            return
        }
        if (langChanged) {
            return
        }
        refreshThemeSelection()
        applying = false
        Toast.makeText(ctx, R.string.settings_reset_done, Toast.LENGTH_SHORT).show()
    }

    private fun bindThemeCards() {
        val cards = listOf(
            binding.themeDefault to ThemeSettings.DEFAULT,
            binding.themeDark to ThemeSettings.DARK,
            binding.themePaper to ThemeSettings.PAPER,
            binding.themeSlate to ThemeSettings.SLATE
        )
        val current = ThemeSettings.get(requireContext())
        cards.forEach { (card, id) ->
            markThemeCard(card, id == current)
            card.setOnClickListener {
                if (id == ThemeSettings.get(requireContext())) {
                    return@setOnClickListener
                }
                ThemeSettings.applyChoice(requireActivity(), id)
            }
        }
    }

    private fun refreshThemeSelection() {
        val current = ThemeSettings.get(requireContext())
        listOf(
            binding.themeDefault to ThemeSettings.DEFAULT,
            binding.themeDark to ThemeSettings.DARK,
            binding.themePaper to ThemeSettings.PAPER,
            binding.themeSlate to ThemeSettings.SLATE
        ).forEach { (card, id) -> markThemeCard(card, id == current) }
    }

    private fun markThemeCard(card: MaterialCardView, selected: Boolean) {
        card.isChecked = selected
        card.strokeWidth = if (selected) 3 else 1
        val ta = requireContext().obtainStyledAttributes(
            intArrayOf(
                com.google.android.material.R.attr.colorPrimary,
                com.google.android.material.R.attr.colorOutline
            )
        )
        val primary = ta.getColor(0, 0)
        val outline = ta.getColor(1, 0)
        ta.recycle()
        card.strokeColor = if (selected) primary else outline
    }

    private fun refreshCacheSize() {
        val n = FileTransfer.sendCacheBytes(requireContext())
        binding.cacheSizeText.text = getString(R.string.settings_cache_size, FileTransfer.formatBytes(n))
    }

    private fun loadBlacklistDraft() {
        blacklistItems.clear()
        blacklistItems.addAll(LanAuthGate.getBlacklist())
        blacklistEditing = null
        if (_binding != null) {
            binding.authBlacklistAdd.setText("")
        }
        renderBlacklist()
    }

    private fun normalizeBlacklistHost(raw: String): String {
        var h = raw.trim()
        if (h.startsWith("[") && h.endsWith("]") && h.length > 2) {
            h = h.substring(1, h.length - 1)
        }
        if (h.length > 7 && h.regionMatches(0, "::ffff:", 0, 7, ignoreCase = true)) {
            h = h.substring(7)
        }
        return h.lowercase()
    }

    private fun commitBlacklistAdd() {
        if (_binding == null) {
            return
        }
        val next = normalizeBlacklistHost(binding.authBlacklistAdd.text?.toString().orEmpty())
        if (next.isEmpty()) {
            blacklistEditing = null
            binding.authBlacklistAdd.setText("")
            renderBlacklist()
            return
        }
        blacklistEditing?.let { blacklistItems.remove(it) }
        blacklistEditing = null
        blacklistItems.add(next)
        binding.authBlacklistAdd.setText("")
        persistBlacklistDraft()
        renderBlacklist()
    }

    private fun startBlacklistEdit(host: String) {
        blacklistEditing = host
        binding.authBlacklistAdd.setText(host)
        binding.authBlacklistAdd.setSelection(host.length)
        binding.authBlacklistAdd.requestFocus()
        renderBlacklist()
    }

    private fun removeBlacklistItem(host: String) {
        blacklistItems.remove(host)
        if (host == blacklistEditing) {
            blacklistEditing = null
            binding.authBlacklistAdd.setText("")
        }
        persistBlacklistDraft()
        renderBlacklist()
    }

    private fun persistBlacklistDraft() {
        LanAuthGate.setBlacklist(blacklistItems)
    }

    private fun loadWebBlacklistDraft() {
        webBlacklistItems.clear()
        webBlacklistItems.addAll(SendPrefs.getWebBlacklist())
        webBlacklistEditing = null
        if (_binding != null) {
            binding.webBlacklistAdd.setText("")
        }
        renderWebBlacklist()
    }

    private fun commitWebBlacklistAdd() {
        if (_binding == null) {
            return
        }
        val next = normalizeBlacklistHost(binding.webBlacklistAdd.text?.toString().orEmpty())
        if (next.isEmpty()) {
            webBlacklistEditing = null
            binding.webBlacklistAdd.setText("")
            renderWebBlacklist()
            return
        }
        webBlacklistEditing?.let { webBlacklistItems.remove(it) }
        webBlacklistEditing = null
        webBlacklistItems.add(next)
        binding.webBlacklistAdd.setText("")
        persistWebBlacklistDraft()
        renderWebBlacklist()
    }

    private fun startWebBlacklistEdit(host: String) {
        webBlacklistEditing = host
        binding.webBlacklistAdd.setText(host)
        binding.webBlacklistAdd.setSelection(host.length)
        binding.webBlacklistAdd.requestFocus()
        renderWebBlacklist()
    }

    private fun removeWebBlacklistItem(host: String) {
        webBlacklistItems.remove(host)
        if (host == webBlacklistEditing) {
            webBlacklistEditing = null
            binding.webBlacklistAdd.setText("")
        }
        persistWebBlacklistDraft()
        renderWebBlacklist()
    }

    private fun persistWebBlacklistDraft() {
        SendPrefs.setWebBlacklist(webBlacklistItems)
    }

    private fun renderBlacklist() {
        renderHostList(
            binding.authBlacklistList,
            blacklistItems,
            blacklistEditing,
            onEdit = { startBlacklistEdit(it) },
            onRemove = { removeBlacklistItem(it) }
        )
    }

    private fun renderWebBlacklist() {
        renderHostList(
            binding.webBlacklistList,
            webBlacklistItems,
            webBlacklistEditing,
            onEdit = { startWebBlacklistEdit(it) },
            onRemove = { removeWebBlacklistItem(it) }
        )
    }

    private fun renderHostList(
        box: LinearLayout,
        items: LinkedHashSet<String>,
        editing: String?,
        onEdit: (String) -> Unit,
        onRemove: (String) -> Unit
    ) {
        if (_binding == null) {
            return
        }
        box.removeAllViews()
        val density = resources.displayMetrics.density
        val visible = items.filter { it != editing }
        if (visible.isEmpty()) {
            val empty = TextView(requireContext())
            empty.text = getString(R.string.settings_auth_blacklist_empty)
            empty.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            empty.setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
            box.addView(empty)
            return
        }
        val outline = android.util.TypedValue()
        requireContext().theme.resolveAttribute(
            com.google.android.material.R.attr.colorOutline,
            outline,
            true
        )
        val outlineColor = if (outline.resourceId != 0) {
            ContextCompat.getColor(requireContext(), outline.resourceId)
        } else {
            outline.data
        }
        for (host in visible) {
            val rowBg = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.TRANSPARENT)
                setStroke((1 * density).toInt(), outlineColor)
            }
            val row = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rowBg
                gravity = android.view.Gravity.CENTER_VERTICAL
                clipChildren = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (44 * density).toInt()
                ).apply { topMargin = (6 * density).toInt() }
            }
            val ipLab = TextView(requireContext()).apply {
                text = host
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                setPadding((10 * density).toInt(), 0, (4 * density).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { onEdit(host) }
            }
            val onSurface = android.util.TypedValue()
            requireContext().theme.resolveAttribute(
                com.google.android.material.R.attr.colorOnSurface,
                onSurface,
                true
            )
            val delColor = if (onSurface.resourceId != 0) {
                ContextCompat.getColor(requireContext(), onSurface.resourceId)
            } else {
                onSurface.data
            }
            val del = TextView(requireContext()).apply {
                text = "×"
                contentDescription = getString(R.string.settings_auth_blacklist_delete)
                gravity = android.view.Gravity.CENTER
                setTextColor(delColor)
                textSize = 20f
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    (44 * density).toInt(),
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
                setOnClickListener { onRemove(host) }
            }
            row.addView(ipLab)
            row.addView(del)
            box.addView(row)
        }
    }

    /** 键盘盖住底部输入框时，把正在输入的那一格滚到键盘上方。 */
    private fun watchIme(scroll: ScrollView) {
        val observer = scroll.viewTreeObserver
        imeLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { scheduleLift(scroll) }
        observer.addOnGlobalLayoutListener(imeLayoutListener)
        imeFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus != null) {
                scheduleLift(scroll)
            }
        }
        observer.addOnGlobalFocusChangeListener(imeFocusListener)
    }

    private fun scheduleLift(scroll: ScrollView) {
        if (imeScrollPosted || !scroll.isAttachedToWindow) {
            return
        }
        imeScrollPosted = true
        scroll.post {
            imeScrollPosted = false
            if (scroll.isAttachedToWindow) {
                liftFocusedField(scroll)
            }
        }
    }

    private fun liftFocusedField(scroll: ScrollView) {
        val frame = Rect()
        scroll.getWindowVisibleDisplayFrame(frame)
        val loc = IntArray(2)
        scroll.getLocationOnScreen(loc)
        val covered = (loc[1] + scroll.height - frame.bottom).coerceAtLeast(0)
        if (scroll.paddingBottom != covered) {
            scroll.setPadding(scroll.paddingLeft, scroll.paddingTop, scroll.paddingRight, covered)
        }
        if (covered <= 0) {
            return
        }
        val focus = scroll.findFocus() ?: return
        if (focus === scroll) {
            return
        }
        val rect = Rect()
        focus.getDrawingRect(rect)
        try {
            scroll.offsetDescendantRectToMyCoords(focus, rect)
        } catch (_: IllegalArgumentException) {
            return
        }
        val margin = (48 * resources.displayMetrics.density).toInt()
        val visibleBottom = scroll.scrollY + scroll.height - scroll.paddingBottom - margin
        val visibleTop = scroll.scrollY + margin
        when {
            rect.bottom > visibleBottom -> scroll.scrollBy(0, rect.bottom - visibleBottom)
            rect.top < visibleTop -> scroll.scrollBy(0, rect.top - visibleTop)
        }
    }

    private fun clearImeWatch() {
        val scroll = _binding?.settingsScroll ?: return
        val observer = scroll.viewTreeObserver
        if (observer.isAlive) {
            imeLayoutListener?.let { observer.removeOnGlobalLayoutListener(it) }
            imeFocusListener?.let { observer.removeOnGlobalFocusChangeListener(it) }
        }
        imeLayoutListener = null
        imeFocusListener = null
    }

    override fun onDestroyView() {
        clearImeWatch()
        if (_binding != null && !applying) {
            val rate = binding.authRateInput.text?.toString()?.trim()?.toIntOrNull()
            if (rate != null) {
                LanAuthGate.setRatePerMin(rate)
            }
            val cool = binding.authCooldownInput.text?.toString()?.trim()?.toIntOrNull()
            if (cool != null) {
                LanAuthGate.setCooldownSec(cool)
            }
            commitBlacklistAdd()
            persistBlacklistDraft()
            commitWebBlacklistAdd()
            persistWebBlacklistDraft()
        }
        super.onDestroyView()
        _binding = null
    }
}
