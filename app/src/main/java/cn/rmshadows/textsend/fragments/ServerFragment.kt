package cn.rmshadows.textsend.fragments

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import cn.rmshadows.textsend.ButtonFeel
import cn.rmshadows.textsend.Lang
import cn.rmshadows.textsend.FileTransfer
import cn.rmshadows.textsend.FixedListAdapter
import cn.rmshadows.textsend.LanAuthGate
import cn.rmshadows.textsend.LanDiscover
import cn.rmshadows.textsend.MainActivity
import cn.rmshadows.textsend.R
import cn.rmshadows.textsend.SendPrefs
import cn.rmshadows.textsend.WebBounce
import cn.rmshadows.textsend.WebHost
import cn.rmshadows.textsend.WebInbox
import cn.rmshadows.textsend.databinding.FragmentServerBinding
import cn.rmshadows.textsend.viewmodels.ServerFragmentViewModel
import cn.rmshadows.textsend.viewmodels.TextsendViewModel
import com.google.android.material.button.MaterialButton
import com.king.zxing.util.CodeUtils
import kotlinx.coroutines.launch
import protocol.FileIoCallback
import protocol.TsServer
import protocol.TsUri
import java.util.LinkedList


/**
 * A simple [Fragment] subclass as the second destination in the navigation.
 */
class ServerFragment : Fragment(), InputPortNumberDialogFragment.OnInputPortReceived,
    InputIpAddressDialogFragment.OnInputIpReceived {
    private var _binding: FragmentServerBinding? = null
    private var onceCreate = true
    private var spinnerIps: List<String>? = null
    private var spinnerPrefer: String? = null
    private var lastAutoCopiedPsk = ""
    private var sessionDialog: AlertDialog? = null
    private var sessionList: LinearLayout? = null
    private var sessionSig = ""
    private var sessionTargets: List<SessionTarget> = emptyList()
    private var sessionCursor = 0
    private var ownsWebFileIo = false

    /** 仅网页收文件时（还在服务端页）刷进度；进聊天页后由 Messenger 接管。 */
    private val webFileIo = object : FileIoCallback {
        override fun onProgress(incoming: Boolean, name: String, done: Long, total: Long, seq: Int, of: Int) {
            val act = activity ?: return
            act.runOnUiThread {
                val b = _binding ?: return@runOnUiThread
                if (!incoming) {
                    return@runOnUiThread
                }
                b.webFileBar.visibility = View.VISIBLE
                b.webFileName.text = name
                val pct = if (total > 0) ((done * 1000L) / total).toInt().coerceIn(0, 1000) else 0
                b.webFileProgress.progress = pct
                val shown = if (total > 0) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
                b.webFileMeta.text = Lang.s(R.string.L_in_1_s, shown)
            }
        }

        override fun onReceived(name: String, where: String) {
            val act = activity ?: return
            act.runOnUiThread {
                hideWebFileBar()
                if (name.isNotBlank()) {
                    Toast.makeText(context, Lang.user("已保存 $name"), Toast.LENGTH_SHORT).show()
                }
            }
        }

        override fun onReceiveFailed(name: String, err: String) {
            val act = activity ?: return
            act.runOnUiThread {
                hideWebFileBar()
                val tip = when {
                    err.contains("已取消") -> "已取消"
                    else -> "接收失败 $name: $err"
                }
                Toast.makeText(context, Lang.user(tip), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun hideWebFileBar() {
        val b = _binding ?: return
        b.webFileBar.visibility = View.GONE
        b.webFileName.text = ""
        b.webFileMeta.text = ""
        b.webFileProgress.progress = 0
    }

    private class SessionTarget(
        val pending: Boolean,
        val host: String,
        val card: LinearLayout,
        val webIndex: Int = -1
    )

    // This property is only valid between onCreateView and
    // onDestroyView.
    private val binding get() = _binding!!
    private lateinit var adapter: ArrayAdapter<String>

    // https://developer.android.com/codelabs/basic-android-kotlin-training-shared-viewmodel?hl=zh-cn#4
    private val tsviewModel: TextsendViewModel by activityViewModels()
    private lateinit var viewModel: ServerFragmentViewModel

    // 实现接口
    override fun onInputIpReceived(input: String) {
        val oldIpList = viewModel.uiState.value.netIps
        oldIpList.removeLast() // 去除最后一个
        oldIpList.add(input) // 添加新的IP
        oldIpList.add(viewModel.CUSTOM_INPUT_FLAG) // 添加自定义条目
        viewModel.update(input, null, oldIpList, null, null, null) // 更新下拉框列表
    }

    override fun onInputPortReceived(input: String) {
        viewModel.update(null, input, null, null, null, null)
        input.toIntOrNull()?.takeIf { it in 1..65535 }?.let { LanDiscover.setConnectPort(it) }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentServerBinding.inflate(inflater, container, false)
        // 更新ui状态
        tsviewModel.update(2, true, null, null, null, null, null)
        viewModel = ViewModelProvider(this)[ServerFragmentViewModel::class.java]
        // 防止IP从Message界面返回后还更新
        if (onceCreate) {
            // 更新IP
            viewModel.getDeviceIP()
            onceCreate = false
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
//            repeatOnLifecycle(viewLifecycleOwner.lifecycle.currentState) {
                viewModel.uiState.collect {
                    if (_binding == null) {
                        return@collect
                    }
                    if (it.listenError.isNotEmpty()) {
                        val ctx = context
                        if (ctx != null) {
                            Toast.makeText(ctx, Lang.user(it.listenError), Toast.LENGTH_LONG).show()
                            viewModel.update(null, null, null, null, null, null, null, null, "")
                        }
                    }
                    // 更新二维码。生成失败只提示，不能让收集协程把进程带走。
                    try {
                        if (it.serverRunning && it.pskB64.isNotEmpty()) {
                            val port = it.serverListenPort.toIntOrNull()
                            if (port != null) {
                                val uri = TsUri.format(it.preferIpAddr, port, it.pskB64)
                                binding.qrImageView.setImageBitmap(generateQRCode(uri))
                            }
                        } else {
                            val bitmap =
                                ResourcesCompat.getDrawable(resources, R.mipmap.ic_textsend, null)
                            binding.qrImageView.setImageDrawable(bitmap)
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                    // 更新切换按钮
                    if (it.serverRunning) {
                        binding.serverStartBtn.setText(R.string.server_stop_btn)
                        binding.multiClientBtn.text = Lang.s(R.string.L_messages) + it.clientCount.toString()
                    } else if (WebHost.isRunning()) {
                        binding.serverStartBtn.setText(R.string.server_start_btn)
                        binding.multiClientBtn.text = Lang.s(R.string.L_messages_web)
                    } else {
                        binding.serverStartBtn.setText(R.string.server_start_btn)
                        // 不在运行才会显示切换模式
                        if (it.maxConnection == 1) {
                            binding.multiClientBtn.setText(R.string.server_switch_btn_multi)
                        } else {
                            binding.multiClientBtn.setText(R.string.server_switch_btn_one)
                        }
                    }
                    // 更新下拉框
                    binding.showPortTextView.text = Lang.s(R.string.L_port_1_s, it.serverListenPort)
                    if (it.serverRunning && it.pin.isNotEmpty()) {
                        binding.pinButton.visibility = View.VISIBLE
                        binding.pinButton.text = pinLabel(it.pin, it.pinRemainSec)
                    } else {
                        binding.pinButton.visibility = View.GONE
                    }
                    if (it.serverRunning && it.pskB64.isNotEmpty() && it.pskB64 != lastAutoCopiedPsk) {
                        lastAutoCopiedPsk = it.pskB64
                        try {
                            copyPskUri()
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                    if (!it.serverRunning) {
                        lastAutoCopiedPsk = ""
                    }
                    binding.serverTextView.setText(
                        if (it.serverRunning) R.string.server_copy_hint
                        else R.string.server_port_hint
                    )
                    val ips = it.netIps
                    val prefer = it.preferIpAddr
                    if (ips !== spinnerIps || prefer != spinnerPrefer) {
                        spinnerIps = ips
                        spinnerPrefer = prefer
                        adapter = updateSpinnerAdapter(ips)
                        binding.ipPortSpinner.setAdapter(adapter)
                        val idx = ips.indexOf(prefer)
                        if (idx >= 0) {
                            binding.ipPortSpinner.setText(ips[idx], false)
                        }
                    }
                    updateSessionButton(it.serverRunning)
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LanAuthGate.snap.collect { snap ->
                    if (_binding == null) {
                        return@collect
                    }
                    updateSessionButton(viewModel.uiState.value.serverRunning)
                }
            }
        }

        adapter = updateSpinnerAdapter(viewModel.uiState.value.netIps)
        binding.ipPortSpinner.setAdapter(adapter)
        binding.ipPortSpinner.keyListener = null
        binding.ipPortSpinner.setOnItemClickListener { parent, _, pos, _ ->
            if (_binding == null || pos < 0) {
                return@setOnItemClickListener
            }
            val sip = parent.getItemAtPosition(pos).toString()
            if (sip == viewModel.CUSTOM_INPUT_FLAG) {
                val df = InputIpAddressDialogFragment()
                df.setOnInputListener(this@ServerFragment)
                df.show(childFragmentManager, InputIpAddressDialogFragment.TAG)
                return@setOnItemClickListener
            }
            if (viewModel.uiState.value.preferIpAddr != sip) {
                viewModel.update(sip, null, null, null, null, null)
            }
        }
        bindSendTargetSpinner()
        return binding.root
    }

    private fun bindSendTargetSpinner() {
        val labels = resources.getStringArray(R.array.server_send_target_options).toList()
        val adapter = FixedListAdapter(requireContext(), R.layout.item_ip_dropdown, labels)
        binding.sendTargetSpinner.setAdapter(adapter)
        binding.sendTargetSpinner.keyListener = null
        binding.sendTargetSpinner.threshold = Int.MAX_VALUE
        val idx = SendPrefs.getSendTargetIndex().coerceIn(0, labels.lastIndex)
        binding.sendTargetSpinner.setText(labels[idx], false)
        binding.sendTargetSpinner.setOnClickListener {
            binding.sendTargetSpinner.showDropDown()
        }
        binding.sendTargetSpinner.setOnItemClickListener { _, _, pos, _ ->
            if (pos in labels.indices) {
                SendPrefs.setSendTargetIndex(pos)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // 用户模式切换
        binding.multiClientBtn.setOnClickListener {
            if (viewModel.uiState.value.serverRunning || WebHost.isRunning()) {
                findNavController().navigate(R.id.action_ServerFragment_to_messengerFragment)
            } else {
                if (viewModel.uiState.value.maxConnection == 1) {
                    // 多用户模式最多支持7人
                    viewModel.update(null, null, null, null, 7, null)
                    binding.multiClientBtn.setText(R.string.server_switch_btn_one)
                } else {
                    // 返回单用户模式
                    viewModel.update(null, null, null, null, 1, null)
                    binding.multiClientBtn.setText(R.string.server_switch_btn_multi)
                }
            }
        }

        binding.webBridgeBtn.setOnClickListener { showWebDialog() }
        binding.webFileCancel.setOnClickListener {
            WebInbox.abortActive()
            hideWebFileBar()
            Toast.makeText(context, Lang.user("已取消"), Toast.LENGTH_SHORT).show()
        }

        binding.serverStartBtn.setOnClickListener {
            if (viewModel.uiState.value.serverRunning) {
                // 停止服务
                viewModel.stopServer(tsviewModel, viewModel)
            } else {
                (activity as? MainActivity)?.prepareSessionKeepAlive()
                val stoppedWeb = viewModel.startServer(tsviewModel, viewModel)
                if (stoppedWeb) {
                    Toast.makeText(context, R.string.server_exclusive_stopped_web, Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.serverStartBtn.setOnLongClickListener {
            if (!viewModel.uiState.value.serverRunning) {
                showPortDialog()
            }
            true
        }

        binding.showPortTextView.setOnClickListener {
            if (!viewModel.uiState.value.serverRunning) {
                showPortDialog()
            }
        }
        binding.showPortTextView.setOnLongClickListener {
            if (!viewModel.uiState.value.serverRunning) {
                showPortDialog()
            }
            true
        }
        binding.pinButton.setOnClickListener {
            copyPinUri()
        }
        binding.pinButton.setOnLongClickListener {
            copyPinOnly()
            true
        }
        binding.sessionButton.setOnClickListener {
            showSessionDialog()
        }
        binding.qrImageView.setOnClickListener {
            copyPskUri()
        }
    }

    private fun showPortDialog() {
        val df = InputPortNumberDialogFragment()
        df.setOnInputListener(this)
        df.show(childFragmentManager, InputPortNumberDialogFragment.TAG)
    }

    private fun updateSessionButton(serverRunning: Boolean) {
        if (_binding == null) {
            return
        }
        binding.authPendingBox.visibility = View.GONE
        binding.aliveClientsBox.visibility = View.GONE
        val pending = if (serverRunning) LanAuthGate.snap.value.pending else emptyList()
        val alive = if (serverRunning) TsServer.listAliveClientsCurrent() else emptyList()
        val web = if (WebHost.isRunning()) WebHost.listenerHosts() else emptyList()
        val online = alive.size + web.size
        binding.sessionButton.text = when {
            !serverRunning && web.isEmpty() -> getString(R.string.server_session_idle)
            pending.isNotEmpty() -> getString(R.string.server_session_pending, pending.size, online)
            else -> getString(R.string.server_session_online, online)
        }
        if (!serverRunning && web.isEmpty()) {
            dismissSessionDialog()
            return
        }
        if (sessionDialog?.isShowing == true) {
            fillSessionList(pending, alive, web)
        }
    }

    override fun onStart() {
        super.onStart()
        WebHost.onChanged = {
            if (_binding != null) {
                updateSessionButton(viewModel.uiState.value.serverRunning)
                if (!viewModel.uiState.value.serverRunning && WebHost.isRunning()) {
                    binding.multiClientBtn.text = Lang.s(R.string.L_messages_web)
                }
            }
        }
    }

    private fun showSessionDialog() {
        if (!isAdded || _binding == null) {
            return
        }
        if (!viewModel.uiState.value.serverRunning && !WebHost.isRunning()) {
            Toast.makeText(context, R.string.server_session_need_start, Toast.LENGTH_SHORT).show()
            return
        }
        if (sessionDialog?.isShowing == true) {
            updateSessionButton(true)
            return
        }
        val density = resources.displayMetrics.density
        val root = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
        }
        val box = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
        }
        sessionList = box
        root.addView(box, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        val close = reviewButton(getString(R.string.server_session_close), true) {
            dismissSessionDialog()
        }
        (close.layoutParams as LinearLayout.LayoutParams).topMargin = (12 * density).toInt()
        root.addView(close)
        val scroll = ScrollView(requireContext()).apply {
            addView(root)
        }
        val running = viewModel.uiState.value.serverRunning
        fillSessionList(
            if (running) LanAuthGate.snap.value.pending else emptyList(),
            if (running) TsServer.listAliveClientsCurrent() else emptyList(),
            if (WebHost.isRunning()) WebHost.listenerHosts() else emptyList()
        )
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.server_session_title)
            .setView(scroll)
            .setOnDismissListener {
                sessionDialog = null
                sessionList = null
                sessionSig = ""
                sessionTargets = emptyList()
                sessionCursor = 0
            }
            .create()
        dialog.setOnKeyListener { _, keyCode, event -> onSessionKey(keyCode, event) }
        sessionDialog = dialog
        dialog.show()
    }

    private fun onSessionKey(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || event.isCtrlPressed || event.isMetaPressed) {
            return false
        }
        val handled = when (keyCode) {
            KeyEvent.KEYCODE_Y -> "allow"
            KeyEvent.KEYCODE_N -> "deny"
            KeyEvent.KEYCODE_B -> "block"
            KeyEvent.KEYCODE_K -> "kick"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            else -> return false
        }
        if (event.repeatCount > 0) {
            return true
        }
        when (handled) {
            "up" -> moveSessionCursor(-1)
            "down" -> moveSessionCursor(1)
            else -> sessionAct(handled)
        }
        return true
    }

    private fun fillSessionList(
        pending: List<LanAuthGate.PendingItem>,
        alive: List<TsServer.AliveClient>,
        web: List<String>
    ) {
        val box = sessionList ?: return
        val max = viewModel.uiState.value.maxConnection.toInt().coerceAtLeast(1)
        val sig = pending.joinToString("|") { "${it.host}\u0000${it.name}\u0000${it.at}\u0000${it.sas}" } +
            "#" + alive.joinToString("|") { "${it.host}\u0000${it.port}\u0000${it.name}" } +
            "#" + web.joinToString("|") + "|$max"
        if (sig == sessionSig && box.childCount > 0) {
            return
        }
        sessionSig = sig
        box.removeAllViews()
        val keepHost = sessionTargets.getOrNull(sessionCursor)?.host
        val built = ArrayList<SessionTarget>()
        val density = resources.displayMetrics.density
        box.addView(sectionTitle(getString(R.string.server_auth_pending_title) + "  ${pending.size}"))
        if (pending.isEmpty()) {
            box.addView(mutedLine(getString(R.string.server_session_no_pending)))
        } else {
            for (item in pending) {
                val card = buildAuthRow(item)
                built.add(SessionTarget(true, item.host, card))
                box.addView(card)
            }
            if (pending.size > 1) {
                val denyAll = reviewButton(getString(R.string.server_auth_deny_all), true) {
                    LanAuthGate.denyAll()
                }
                (denyAll.layoutParams as LinearLayout.LayoutParams).topMargin = (8 * density).toInt()
                box.addView(denyAll)
            }
        }
        val online = alive.size + web.size
        val aliveTitle = if (max > 1 && web.isEmpty()) {
            getString(R.string.server_alive_clients_title) + "  $online / $max"
        } else {
            getString(R.string.server_alive_clients_title) + "  $online"
        }
        box.addView(sectionTitle(aliveTitle).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = (12 * density).toInt()
        })
        if (alive.isEmpty() && web.isEmpty()) {
            box.addView(mutedLine(getString(R.string.server_session_no_clients)))
        } else {
            for (c in alive) {
                val card = buildAliveRow(c)
                built.add(SessionTarget(false, c.host, card))
                box.addView(card)
            }
            web.forEachIndexed { index, host ->
                val card = buildWebRow(index, host)
                built.add(SessionTarget(false, host, card, index))
                box.addView(card)
            }
            if (alive.size + web.size > 1) {
                val kickAll = reviewButton(getString(R.string.server_kick_all), true) {
                    for (c in TsServer.listAliveClientsCurrent()) {
                        TsServer.kickHostCurrent(c.host)
                    }
                    WebHost.dropAllListeners()
                    sessionSig = ""
                    updateSessionButton(true)
                }
                (kickAll.layoutParams as LinearLayout.LayoutParams).topMargin = (8 * density).toInt()
                box.addView(kickAll)
            }
        }
        sessionTargets = built
        val kept = built.indexOfFirst { it.host == keepHost }
        sessionCursor = when {
            built.isEmpty() -> 0
            kept >= 0 -> kept
            else -> sessionCursor.coerceIn(0, built.lastIndex)
        }
        markSessionCursor()
        box.addView(TextView(requireContext()).apply {
            text = getString(R.string.server_session_keys)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            alpha = 0.65f
            setPadding(0, (12 * density).toInt(), 0, 0)
        })
    }

    private fun sectionTitle(text: String): TextView {
        return TextView(requireContext()).apply {
            this.text = text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun mutedLine(text: String): TextView {
        return TextView(requireContext()).apply {
            this.text = text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            alpha = 0.6f
        }
    }

    private fun dismissSessionDialog() {
        try {
            sessionDialog?.dismiss()
        } catch (_: Exception) {
        }
        sessionDialog = null
        sessionList = null
        sessionSig = ""
    }

    private fun buildAuthRow(item: LanAuthGate.PendingItem): LinearLayout {
        val hostLine = if (item.sas.isBlank()) item.host else "${item.host}  ·  " + Lang.s(R.string.L_check_1_s, item.sas)
        return deviceCard(
            item.name, hostLine,
            getString(R.string.server_auth_keys_line),
            listOf(
                reviewButton(getString(R.string.server_auth_allow), false, "Y") {
                    LanAuthGate.decide(item.host, "allow")
                },
                reviewButton(getString(R.string.server_auth_deny), false, "N") {
                    LanAuthGate.decide(item.host, "deny")
                },
                reviewButton(getString(R.string.server_auth_blacklist), false, "B") {
                    LanAuthGate.decide(item.host, "blacklist")
                }
            )
        )
    }

    private fun buildWebRow(index: Int, host: String): LinearLayout {
        return deviceCard(
            Lang.s(R.string.L_web_1_s, WebHost.currentWay()),
            host,
            getString(R.string.server_web_keys_line),
            listOf(
                reviewButton(getString(R.string.server_kick), false, "K") {
                    WebHost.dropListener(index, host)
                    sessionSig = ""
                    updateSessionButton(true)
                },
                reviewButton(getString(R.string.server_auth_blacklist), false, "B") {
                    SendPrefs.addWebBlacklist(host)
                    Toast.makeText(context, Lang.user("已拉黑并踢下线 $host"), Toast.LENGTH_SHORT).show()
                    sessionSig = ""
                    updateSessionButton(true)
                }
            )
        )
    }

    private fun buildAliveRow(client: TsServer.AliveClient): LinearLayout {
        val title = client.name.ifBlank { client.host }
        val host = if (client.name.isBlank()) "" else client.host
        return deviceCard(
            title, host,
            getString(R.string.server_alive_keys_line),
            listOf(
                reviewButton(getString(R.string.server_kick), false, "K") {
                    TsServer.kickHostCurrent(client.host)
                    sessionSig = ""
                    updateSessionButton(true)
                },
                reviewButton(getString(R.string.server_auth_blacklist), false, "B") {
                    LanAuthGate.addBlacklist(client.host)
                    TsServer.kickHostCurrent(client.host)
                    sessionSig = ""
                    updateSessionButton(true)
                }
            )
        )
    }

    private fun moveSessionCursor(delta: Int) {
        if (sessionTargets.isEmpty()) {
            return
        }
        val n = sessionTargets.size
        sessionCursor = (sessionCursor + delta + n) % n
        markSessionCursor()
    }

    private fun markSessionCursor() {
        val density = resources.displayMetrics.density
        val normal = themeColor(com.google.android.material.R.attr.colorOutline)
        val hot = themeColor(com.google.android.material.R.attr.colorPrimary)
        sessionTargets.forEachIndexed { index, target ->
            val bg = target.card.background as? GradientDrawable ?: return@forEachIndexed
            val on = index == sessionCursor
            bg.setStroke(((if (on) 2f else 1f) * density).toInt().coerceAtLeast(1), if (on) hot else normal)
        }
    }

    private fun sessionAct(action: String) {
        val target = sessionTargets.getOrNull(sessionCursor)
        if (target == null) {
            Toast.makeText(context, R.string.server_key_none, Toast.LENGTH_SHORT).show()
            return
        }
        when (action) {
            "allow", "deny" -> {
                if (!target.pending) {
                    Toast.makeText(context, R.string.server_key_need_pending, Toast.LENGTH_SHORT).show()
                    return
                }
                LanAuthGate.decide(target.host, if (action == "allow") "allow" else "deny")
            }
            "block" -> {
                if (target.webIndex >= 0) {
                    SendPrefs.addWebBlacklist(target.host)
                    Toast.makeText(context, Lang.user("已拉黑并踢下线 ${target.host}"), Toast.LENGTH_SHORT).show()
                    sessionSig = ""
                    updateSessionButton(true)
                } else if (target.pending) {
                    LanAuthGate.decide(target.host, "blacklist")
                } else {
                    LanAuthGate.addBlacklist(target.host)
                    TsServer.kickHostCurrent(target.host)
                    sessionSig = ""
                    updateSessionButton(true)
                }
            }
            "kick" -> {
                if (target.pending) {
                    Toast.makeText(context, R.string.server_key_kick_pending, Toast.LENGTH_SHORT).show()
                    return
                }
                if (target.webIndex >= 0) {
                    WebHost.dropListener(target.webIndex, target.host)
                } else {
                    TsServer.kickHostCurrent(target.host)
                }
                sessionSig = ""
                updateSessionButton(true)
            }
        }
    }

    /** 一台设备一个直角方框。快捷键说明直接写在按钮下面，不靠悬停或长按。 */
    private fun deviceCard(
        title: String,
        host: String,
        keysLine: String?,
        buttons: List<MaterialButton>
    ): LinearLayout {
        val density = resources.displayMetrics.density
        val card = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(themeColor(com.google.android.material.R.attr.colorSurfaceContainerLow))
                setStroke((1 * density).toInt().coerceAtLeast(1), themeColor(com.google.android.material.R.attr.colorOutline))
                cornerRadius = 0f
            }
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }
        card.addView(TextView(requireContext()).apply {
            text = title.ifBlank { host }
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
        })
        if (host.isNotBlank() && host != title) {
            card.addView(TextView(requireContext()).apply {
                text = host
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                alpha = 0.7f
                setPadding(0, (2 * density).toInt(), 0, 0)
            })
        }
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * density).toInt() }
        }
        buttons.forEachIndexed { index, button ->
            val lp = button.layoutParams as LinearLayout.LayoutParams
            if (index > 0) {
                lp.marginStart = (6 * density).toInt()
            }
            row.addView(button)
        }
        card.addView(row)
        if (!keysLine.isNullOrBlank()) {
            card.addView(TextView(requireContext()).apply {
                text = keysLine
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
                alpha = 0.65f
                setPadding(0, (6 * density).toInt(), 0, 0)
            })
        }
        return card
    }

    private fun reviewButton(
        label: String,
        fillWidth: Boolean,
        key: String? = null,
        onClick: () -> Unit
    ): MaterialButton {
        val density = resources.displayMetrics.density
        val height = (40 * density).toInt()
        return MaterialButton(
            requireContext(),
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = if (key.isNullOrBlank()) label else "$label  $key"
            contentDescription = label
            isAllCaps = false
            stateListAnimator = null
            elevation = 0f
            shapeAppearanceModel = shapeAppearanceModel.toBuilder().setAllCornerSizes(0f).build()
            cornerRadius = 0
            insetTop = 0
            insetBottom = 0
            minWidth = 0
            minimumWidth = 0
            minHeight = height
            setPadding((4 * density).toInt(), 0, (4 * density).toInt(), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = if (fillWidth) {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height)
            } else {
                LinearLayout.LayoutParams(0, height, 1f)
            }
            setOnClickListener { onClick() }
            ButtonFeel.arm(this)
        }
    }

    private fun themeColor(attr: Int): Int {
        val tv = TypedValue()
        val theme = requireContext().theme
        if (!theme.resolveAttribute(attr, tv, true)) {
            return 0xFF888888.toInt()
        }
        return if (tv.resourceId != 0) requireContext().getColor(tv.resourceId) else tv.data
    }

    private fun copyPinUri() {
        val st = viewModel.uiState.value
        if (!st.serverRunning || st.pin.isEmpty()) {
            return
        }
        if (st.preferIpAddr.isBlank() || st.preferIpAddr == viewModel.CUSTOM_INPUT_FLAG) {
            showCopyToast("请先选择局域网 IP")
            return
        }
        copyText(TsUri.format(st.preferIpAddr, st.serverListenPort.toInt(), st.pin), "已复制 PIN 连接串")
    }

    /** 倒计时跟在 PIN 后面，字小一点，但要能看见。 */
    private fun pinLabel(pin: String, remainSec: Long): CharSequence {
        if (remainSec < 0) {
            return "PIN  $pin"
        }
        val suffix = "  ${remainSec}s"
        val label = "PIN  $pin$suffix"
        val span = SpannableString(label)
        span.setSpan(RelativeSizeSpan(0.72f), label.length - suffix.length, label.length, 0)
        return span
    }

    private fun copyPinOnly() {
        val pin = viewModel.uiState.value.pin
        if (pin.isEmpty()) {
            return
        }
        copyText(pin, "已复制 PIN")
    }

    private fun copyPskUri() {
        val st = viewModel.uiState.value
        if (!st.serverRunning || st.pskB64.isEmpty()) {
            return
        }
        if (st.preferIpAddr.isBlank() || st.preferIpAddr == viewModel.CUSTOM_INPUT_FLAG) {
            showCopyToast("请先选择局域网 IP")
            return
        }
        copyText(TsUri.format(st.preferIpAddr, st.serverListenPort.toInt(), st.pskB64), "已复制密钥连接串")
    }

    private fun copyText(text: String, toast: String) {
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("textsend", text))
        showCopyToast(toast)
    }

    private fun showCopyToast(text: String) {
        Toast.makeText(context, Lang.user(text), Toast.LENGTH_SHORT).show()
    }

    /**
     * 更新下拉框列表
     */
    private fun updateSpinnerAdapter(linkedList: LinkedList<String>): ArrayAdapter<String> {
        return object : ArrayAdapter<String>(
            requireContext(),
            R.layout.item_ip_dropdown,
            linkedList
        ) {
            private fun label(raw: String): String {
                return if (raw == viewModel.CUSTOM_INPUT_FLAG) {
                    Lang.s(R.string.L_enter_manually)
                } else {
                    raw
                }
            }

            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val view = super.getView(position, convertView, parent)
                (view as? android.widget.TextView)?.text = label(getItem(position) ?: "")
                return view
            }

            override fun getDropDownView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val view = super.getDropDownView(position, convertView, parent)
                (view as? android.widget.TextView)?.text = label(getItem(position) ?: "")
                return view
            }
        }
    }

    /**
     * 生成二维码
     */
    private var webWay = 'B'

    private fun showWebDialog() {
        val ctx = context ?: return
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val gap = (6 * density).toInt()
        val rowH = (32 * density).toInt()
        val radius = (6 * density).toInt()
        val primary = themeColor(com.google.android.material.R.attr.colorPrimary)
        val onPrimary = themeColor(com.google.android.material.R.attr.colorOnPrimary)
        val secondary = themeColor(com.google.android.material.R.attr.colorSecondary)
        val onSecondary = themeColor(com.google.android.material.R.attr.colorOnSecondary)
        if (WebHost.isRunning()) {
            webWay = WebHost.currentWay()
        }
        val box = LinearLayout(ctx)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad, pad, pad)
        val ways = LinearLayout(ctx)
        ways.orientation = LinearLayout.HORIZONTAL
        ways.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        val wayA = MaterialButton(ctx)
        val wayB = MaterialButton(ctx)
        val wayC = MaterialButton(ctx)
        var afterWay: () -> Unit = {}
        val hint = TextView(ctx)
        var starting = false
        val webTick = Handler(Looper.getMainLooper())
        val port = EditText(ctx)
        port.inputType = InputType.TYPE_CLASS_NUMBER
        port.setText(if (WebHost.isRunning()) WebHost.port().toString() else WebHost.DEFAULT_PORT.toString())
        port.gravity = android.view.Gravity.CENTER
        port.setPadding(gap, 0, gap, 0)
        port.minWidth = 0
        port.minimumWidth = 0
        port.minHeight = 0
        port.minimumHeight = 0
        port.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        port.includeFontPadding = false
        val fieldBg = GradientDrawable()
        fieldBg.cornerRadius = radius.toFloat()
        fieldBg.setColor(Color.TRANSPARENT)
        fieldBg.setStroke((density).toInt().coerceAtLeast(1), themeColor(R.attr.tsFieldStroke))
        port.background = fieldBg
        val state = TextView(ctx)
        val urlView = TextView(ctx)
        urlView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        urlView.setTextColor(primary)
        urlView.setTextIsSelectable(true)
        urlView.setPadding(0, gap, 0, 0)
        urlView.visibility = View.GONE
        val shortCode = TextView(ctx)
        shortCode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        shortCode.setPadding(0, gap, 0, 0)
        val linkBtn = MaterialButton(ctx)
        val muted = themeColor(android.R.attr.textColorSecondary)
        hint.setTextColor(muted)
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        val qrBox = FrameLayout(ctx)
        qrBox.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gap }
        val qrText = TextView(ctx)
        qrText.gravity = android.view.Gravity.CENTER
        qrText.setTextColor(muted)
        qrText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        qrText.setPadding(gap, gap, gap, gap)
        qrText.text = Lang.s(R.string.L_qr_after_start)
        val qr = ImageView(ctx)
        qr.scaleType = ImageView.ScaleType.FIT_CENTER
        qr.visibility = View.GONE
        val screenH = resources.displayMetrics.heightPixels
        val qrRoom = (screenH * 0.62f - 230 * density).toInt()
        val qrSize = (196 * density).toInt().coerceAtMost(qrRoom.coerceAtLeast((140 * density).toInt()))
        qr.layoutParams = FrameLayout.LayoutParams(qrSize, qrSize, android.view.Gravity.CENTER)
        qrBox.addView(qrText, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.CENTER
        ))
        qrBox.addView(qr)
        fun paintWay(button: MaterialButton, on: Boolean) {
            button.cornerRadius = radius
            button.insetTop = 0
            button.insetBottom = 0
            button.minWidth = 0
            button.minimumWidth = 0
            button.minHeight = 0
            button.minimumHeight = 0
            val side = (8 * density).toInt()
            button.setPadding(side, 0, side, 0)
            if (on) {
                button.backgroundTintList = ColorStateList.valueOf(primary)
                button.setTextColor(onPrimary)
                button.strokeWidth = 0
            } else {
                button.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                button.setTextColor(primary)
                button.strokeWidth = (density).toInt().coerceAtLeast(1)
                button.strokeColor = ColorStateList.valueOf(primary)
            }
        }
        val caBtn = MaterialButton(ctx)
        fun paintWays() {
            paintWay(wayA, webWay == 'A')
            paintWay(wayB, webWay == 'B')
            paintWay(wayC, webWay == 'C')
            hint.text = when (webWay) {
                'A' -> Lang.s(R.string.L_plain_text_scan_token_do_not_send_pa)
                'C' -> Lang.s(R.string.L_https_the_body_stays_encrypted_the_r)
                else -> Lang.s(R.string.L_encrypted_body_only_one_of_a_b_or_c_)
            }
            caBtn.visibility = if (webWay == 'C') View.VISIBLE else View.GONE
        }
        fun slim(view: MaterialButton) {
            view.isAllCaps = false
            view.gravity = android.view.Gravity.CENTER
            view.maxLines = 1
            view.ellipsize = TextUtils.TruncateAt.END
            view.minWidth = 0
            view.minimumWidth = 0
            view.minHeight = 0
            view.minimumHeight = 0
            view.insetTop = 0
            view.insetBottom = 0
            view.cornerRadius = radius
            view.includeFontPadding = false
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            val side = (8 * density).toInt()
            view.setPadding(side, 0, side, 0)
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                view, 10, 13, 1, TypedValue.COMPLEX_UNIT_SP
            )
        }
        fun chip(view: MaterialButton, label: String, mark: Char) {
            view.text = label
            slim(view)
            view.layoutParams = LinearLayout.LayoutParams(0, rowH, 1f).apply {
                if (ways.childCount > 0) {
                    marginStart = gap
                }
            }
            view.setOnClickListener {
                webWay = mark
                paintWays()
                afterWay()
            }
            ways.addView(view)
        }
        chip(wayA, Lang.s(R.string.L_a_plain), 'A')
        chip(wayB, Lang.s(R.string.L_b_encrypted), 'B')
        chip(wayC, Lang.s(R.string.L_c_cert), 'C')
        paintWays()
        hint.setPadding(0, gap, 0, gap)
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        state.setPadding(0, gap, 0, 0)
        var shownQr: String? = null
        fun lanUrl(): String? {
            if (!WebHost.isRunning()) {
                return null
            }
            return WebHost.pageUrl(viewModel.uiState.value.preferIpAddr)
        }
        fun currentUrl(): String? {
            if (!WebHost.isRunning() || WebHost.currentWay() != webWay) {
                return null
            }
            val lan = lanUrl() ?: return null
            return WebBounce.forQr(lan)
        }
        fun paintShortCode() {
            val onThis = WebHost.isRunning() && WebHost.currentWay() == webWay
            val code = if (onThis) WebHost.currentShortCode() else null
            if (code == null) {
                shortCode.visibility = View.GONE
                return
            }
            val left = WebHost.shortCodeRemainSec()
            shortCode.visibility = View.VISIBLE
            shortCode.text = if (left < 0) {
                Lang.s(R.string.L_web_code_1_s, code)
            } else {
                Lang.s(R.string.L_web_code_1_s_2_ss, code, left)
            }
        }
        val power = MaterialButton(ctx)
        val sessionBtn = MaterialButton(ctx)
        fun hideQr(text: String) {
            shownQr = null
            if (qr.visibility == View.GONE && qrText.visibility == View.VISIBLE &&
                qrText.text.toString() == text
            ) {
                return
            }
            qr.setImageDrawable(null)
            qr.visibility = View.GONE
            qrText.text = text
            qrText.visibility = View.VISIBLE
            val lp = qrBox.layoutParams
            lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
            qrBox.minimumHeight = (40 * density).toInt()
            qrBox.layoutParams = lp
        }
        fun showQr(url: String) {
            qrText.visibility = View.GONE
            qr.visibility = View.VISIBLE
            val lp = qrBox.layoutParams
            lp.height = qrSize
            qrBox.minimumHeight = 0
            qrBox.layoutParams = lp
            if (url == shownQr) {
                return
            }
            shownQr = url
            try {
                qr.setImageBitmap(generateQRCode(url))
            } catch (_: Throwable) {
                hideQr(Lang.s(R.string.L_qr_after_start))
            }
        }
        fun paintPower() {
            val running = WebHost.isRunning()
            val active = if (running) WebHost.currentWay() else '\u0000'
            val onThis = running && active == webWay
            power.isEnabled = !starting
            if (!starting) {
                power.text = when {
                    onThis -> Lang.s(R.string.L_stop)
                    running -> Lang.s(R.string.L_switch_and_start)
                    else -> Lang.s(R.string.L_start)
                }
            }
            sessionBtn.isEnabled = onThis && !starting
            sessionBtn.alpha = if (sessionBtn.isEnabled) 1f else 0.45f
        }
        fun refresh() {
            WebHost.maybeRotateShortCode()
            paintShortCode()
            paintPower()
            val running = WebHost.isRunning()
            val active = if (running) WebHost.currentWay() else '\u0000'
            val onThis = running && active == webWay
            val lan = if (onThis) lanUrl() else null
            if (lan == null) {
                val placeholder = when {
                    onThis -> Lang.s(R.string.L_web_session_expired)
                    running -> Lang.s(R.string.L_running_switch, active.toString(), WebHost.port())
                    else -> Lang.s(R.string.L_qr_after_start)
                }
                state.text = when {
                    onThis -> Lang.s(R.string.L_web_session_expired)
                    running -> Lang.s(R.string.L_running_switch, active.toString(), WebHost.port())
                    else -> Lang.s(R.string.L_not_running_ts_is_unchanged)
                }
                urlView.text = ""
                urlView.visibility = View.GONE
                hideQr(placeholder)
                return
            }
            val bounced = WebBounce.forQr(lan)
            val url = bounced ?: lan
            if (urlView.text.toString() != url) {
                urlView.text = url
            }
            urlView.visibility = View.VISIBLE
            if (bounced == null) {
                val why = WebBounce.validateBase(SendPrefs.getWebBounceBase()) ?: "跳转页地址无效"
                state.text = Lang.user(why) + Lang.s(R.string.L_qr_paused_the_link_is_under_the_code)
                hideQr(Lang.s(R.string.L_qr_paused_the_link_is_under_the_code).trimStart('。'))
                return
            }
            val via = if (SendPrefs.isWebBounceEnabled() && url != lan) Lang.s(R.string.L_via_public_link) else ""
            state.text = Lang.s(R.string.L_web) + "${WebHost.currentWay()}  0.0.0.0:${WebHost.port()}" +
                Lang.s(R.string.L_browsers) + "${WebHost.listenerCount()}$via"
            showQr(url)
        }
        afterWay = { refresh() }
        fun barButton(view: MaterialButton, label: String) {
            view.text = label
            slim(view)
            view.layoutParams = LinearLayout.LayoutParams(0, rowH, 1f).apply {
                marginStart = gap
            }
        }
        barButton(power, Lang.s(R.string.L_start))
        barButton(sessionBtn, Lang.s(R.string.L_refresh_session))
        sessionBtn.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        sessionBtn.setTextColor(primary)
        sessionBtn.strokeWidth = (density).toInt().coerceAtLeast(1)
        sessionBtn.strokeColor = ColorStateList.valueOf(primary)
        val portRow = LinearLayout(ctx)
        portRow.orientation = LinearLayout.HORIZONTAL
        portRow.gravity = android.view.Gravity.CENTER_VERTICAL
        portRow.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = gap }
        val portLabel = TextView(ctx)
        portLabel.text = Lang.s(R.string.L_web_port)
        portLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        portLabel.setTextColor(themeColor(android.R.attr.textColorPrimary))
        portLabel.setPadding(0, 0, gap, 0)
        port.layoutParams = LinearLayout.LayoutParams((64 * density).toInt(), rowH)
        portRow.addView(portLabel)
        portRow.addView(port)
        portRow.addView(power)
        portRow.addView(sessionBtn)
        fun begin(portNum: Int) {
            if (starting) {
                return
            }
            val way = webWay
            var stoppedApp = false
            if (SendPrefs.isWebAppExclusive() && viewModel.uiState.value.serverRunning) {
                viewModel.stopServer(tsviewModel, viewModel)
                stoppedApp = true
            }
            starting = true
            paintPower()
            Thread {
                val err = try {
                    WebHost.start(ctx, portNum, way)
                } catch (t: Throwable) {
                    t.message ?: "启动失败"
                }
                webTick.post {
                    starting = false
                    if (!isAdded) {
                        return@post
                    }
                    if (err != null) {
                        Toast.makeText(ctx, Lang.user(err), Toast.LENGTH_LONG).show()
                    } else if (stoppedApp) {
                        Toast.makeText(ctx, R.string.server_exclusive_stopped_app, Toast.LENGTH_SHORT).show()
                    }
                    refresh()
                }
            }.apply {
                isDaemon = true
                name = "web-host-start"
            }.start()
        }
        power.setOnClickListener {
            val running = WebHost.isRunning()
            val onThis = running && WebHost.currentWay() == webWay
            if (onThis) {
                WebHost.stop()
                refresh()
                return@setOnClickListener
            }
            val p = port.text.toString().toIntOrNull() ?: WebHost.DEFAULT_PORT
            begin(p)
        }
        sessionBtn.setOnClickListener {
            if (!WebHost.isRunning() || WebHost.currentWay() != webWay) {
                return@setOnClickListener
            }
            WebHost.refreshSession()
            refresh()
        }
        caBtn.text = Lang.s(R.string.L_root_cert)
        slim(caBtn)
        caBtn.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, rowH
        ).apply { topMargin = gap }
        caBtn.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        caBtn.setTextColor(primary)
        caBtn.strokeWidth = (density).toInt().coerceAtLeast(1)
        caBtn.strokeColor = ColorStateList.valueOf(primary)
        caBtn.setOnClickListener {
            if (!WebHost.isRunning() || WebHost.currentWay() != 'C') {
                Toast.makeText(ctx, Lang.user("先用 C 档启动"), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val file = WebHost.caCertFile()
            if (file == null || !file.isFile) {
                Toast.makeText(ctx, Lang.user("还没有根证书"), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "application/x-x509-ca-cert"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "textsend-ca.crt")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                ctx.startActivity(Intent.createChooser(share, Lang.s(R.string.L_root_cert)))
            } catch (_: Exception) {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ca", file.absolutePath))
                Toast.makeText(ctx, Lang.user("已复制根证书路径"), Toast.LENGTH_SHORT).show()
            }
        }
        paintWays()
        linkBtn.text = Lang.s(R.string.L_copy_link)
        slim(linkBtn)
        linkBtn.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, rowH
        ).apply { topMargin = gap }
        val linkHint = TextView(ctx)
        linkHint.text = Lang.s(R.string.L_tap_to_copy_hold_until_it_says_brows)
        linkHint.setPadding(0, gap, 0, 0)
        val normalBg = ColorStateList.valueOf(Color.TRANSPARENT)
        val normalText = primary
        linkBtn.backgroundTintList = normalBg
        linkBtn.setTextColor(normalText)
        linkBtn.strokeWidth = (density).toInt().coerceAtLeast(1)
        linkBtn.strokeColor = ColorStateList.valueOf(primary)
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var tracking = false
        var armed = false
        val arm = Runnable {
            if (!tracking) {
                return@Runnable
            }
            armed = true
            linkBtn.text = Lang.s(R.string.L_browser)
            linkBtn.backgroundTintList = ColorStateList.valueOf(secondary)
            linkBtn.setTextColor(onSecondary)
            linkBtn.strokeWidth = 0
        }
        fun inside(e: MotionEvent): Boolean {
            return e.x >= -slop && e.y >= -slop &&
                e.x < linkBtn.width + slop && e.y < linkBtn.height + slop
        }
        fun restoreLink() {
            linkBtn.removeCallbacks(arm)
            tracking = false
            armed = false
            linkBtn.isPressed = false
            linkBtn.text = Lang.s(R.string.L_copy_link)
            linkBtn.backgroundTintList = normalBg
            linkBtn.setTextColor(normalText)
            linkBtn.strokeWidth = (density).toInt().coerceAtLeast(1)
            linkBtn.strokeColor = ColorStateList.valueOf(primary)
        }
        fun shownLink(): String? {
            val shown = urlView.text?.toString()?.trim().orEmpty()
            if (shown.isNotEmpty()) {
                return shown
            }
            return currentUrl()
        }
        fun copyOrNeedStart() {
            val url = shownLink()
            if (url == null) {
                Toast.makeText(ctx, Lang.user("先启动，再复制链接"), Toast.LENGTH_SHORT).show()
                return
            }
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("textsend", url))
            Toast.makeText(ctx, Lang.user("已复制链接"), Toast.LENGTH_SHORT).show()
        }
        fun openOrNeedStart() {
            val url = shownLink()
            if (url == null) {
                Toast.makeText(ctx, Lang.user("先启动，再打开链接"), Toast.LENGTH_SHORT).show()
                return
            }
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
                Toast.makeText(ctx, Lang.user("打不开浏览器"), Toast.LENGTH_SHORT).show()
            }
        }
        linkBtn.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tracking = true
                    armed = false
                    linkBtn.isPressed = true
                    linkBtn.removeCallbacks(arm)
                    linkBtn.postDelayed(arm, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (tracking && !inside(e)) {
                        restoreLink()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val fireLong = tracking && armed && inside(e)
                    val fireShort = tracking && !armed && inside(e)
                    restoreLink()
                    if (fireLong) {
                        openOrNeedStart()
                    } else if (fireShort) {
                        copyOrNeedStart()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    restoreLink()
                    true
                }
                else -> false
            }
        }
        box.addView(ways)
        box.addView(hint)
        box.addView(state)
        box.addView(shortCode)
        box.addView(portRow)
        box.addView(caBtn)
        box.addView(qrBox)
        box.addView(urlView)
        box.addView(linkBtn)
        box.addView(linkHint)
        val scroll = ScrollView(ctx)
        scroll.isFillViewport = false
        scroll.addView(box, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        fun fitScroll() {
            scroll.post {
                val maxH = (resources.displayMetrics.heightPixels * 0.62f).toInt()
                val lp = scroll.layoutParams ?: return@post
                val want = if (box.height > maxH) maxH else ViewGroup.LayoutParams.WRAP_CONTENT
                if (lp.height != want) {
                    lp.height = want
                    scroll.layoutParams = lp
                }
            }
        }
        refresh()
        fitScroll()
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(Lang.s(R.string.L_web_2))
            .setView(scroll)
            .setPositiveButton(Lang.s(R.string.L_close), null)
            .create()
        val webRun = object : Runnable {
            override fun run() {
                if (!dialog.isShowing) {
                    return
                }
                refresh()
                fitScroll()
                webTick.postDelayed(this, 1000)
            }
        }
        dialog.setOnDismissListener {
            webTick.removeCallbacks(webRun)
            linkBtn.removeCallbacks(arm)
        }
        dialog.setOnShowListener { webTick.post(webRun) }
        dialog.show()
    }

    private fun generateQRCode(content: String): Bitmap {
        var logo: Bitmap? = null
        val drawable = ResourcesCompat.getDrawable(resources, R.mipmap.ic_textsend, null)
        if (drawable != null) {
            logo = drawableToBitmap(drawable)
        }
        return CodeUtils.createQRCode(content, 600, logo, 0.1f)
    }

    /**
     * 将 Drawable 转换为 Bitmap 的方法
     */
    private fun drawableToBitmap(drawable: Drawable): Bitmap {
        if (drawable is BitmapDrawable) {
            return drawable.bitmap
        }
        val width = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 1
        val height = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 1
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    override fun onResume() {
        super.onResume()
        if (FileTransfer.callback == null) {
            FileTransfer.callback = webFileIo
            ownsWebFileIo = true
        }
    }

    override fun onPause() {
        if (ownsWebFileIo && FileTransfer.callback === webFileIo) {
            FileTransfer.callback = null
            ownsWebFileIo = false
        }
        super.onPause()
    }

    override fun onDestroyView() {
        dismissSessionDialog()
        if (ownsWebFileIo && FileTransfer.callback === webFileIo) {
            FileTransfer.callback = null
            ownsWebFileIo = false
        }
        val dest = runCatching { findNavController().currentDestination?.id }.getOrNull()
        // 进聊天或设置时服务还要留着。左上角返回、系统返回回到客户端时要停。
        val keepRunning = dest == R.id.messengerFragment || dest == R.id.settingsFragment
        super.onDestroyView()
        if (!keepRunning && viewModel.uiState.value.serverRunning) {
            viewModel.stopServer(tsviewModel, viewModel)
        }
        if (!keepRunning && tsviewModel.uiState.value.uiIndex.toInt() != 3) {
            tsviewModel.update(1, false, false, null, null, null, -1)
        }
        _binding = null
    }
}
