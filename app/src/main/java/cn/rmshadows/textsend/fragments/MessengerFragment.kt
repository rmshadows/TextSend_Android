package cn.rmshadows.textsend.fragments

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.activity.OnBackPressedCallback
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import cn.rmshadows.textsend.FileTransfer
import cn.rmshadows.textsend.Lang
import cn.rmshadows.textsend.LanAuthGate
import cn.rmshadows.textsend.SendPrefs
import cn.rmshadows.textsend.WebHost
import cn.rmshadows.textsend.WebInbox
import cn.rmshadows.textsend.FolderPickActivity
import cn.rmshadows.textsend.GalleryPickActivity
import cn.rmshadows.textsend.ClientLink
import cn.rmshadows.textsend.KeepAlive
import cn.rmshadows.textsend.R
import cn.rmshadows.textsend.ShareInbox
import cn.rmshadows.textsend.databinding.FragmentMessengerBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import cn.rmshadows.textsend.viewmodels.TextsendViewModel
import kotlinx.coroutines.launch
import protocol.FileIoCallback
import protocol.Protocol
import protocol.TsClient
import protocol.TsPeer
import protocol.TsServer
import utils.Constant
import java.util.concurrent.atomic.AtomicBoolean


class MessengerFragment : Fragment() {
    private var _binding: FragmentMessengerBinding? = null
    private var peopleDialog: AlertDialog? = null
    private var peopleBox: LinearLayout? = null
    private val binding get() = _binding!!
    private val tsviewModel: TextsendViewModel by activityViewModels()
    private var lastClipData: String = ""
    private var sending = false
    private val cancelSend = AtomicBoolean(false)
    private val cancelling = AtomicBoolean(false)
    private val cancelUiDone = AtomicBoolean(false)
    private var fileLoopRunning = false
    private var lastProgBytes = -1L
    private var lastProgAt = 0L
    private var lastUiAt = 0L
    private var speedWindowBytes = 0L
    private var speedWindowAt = 0L
    private var speedText = ""
    private var shownName = ""
    private var ignoreProgressUntil = 0L
    private var pendingCapListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var leaving = false
    private val holdArms = ArrayList<Pair<MaterialButton, Runnable>>()

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        enqueueUris(uris)
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            enqueueTree(uri)
        }
    }

    private val pickFolderApp = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            return@registerForActivityResult
        }
        val data = result.data
        if (data?.getBooleanExtra(FolderPickActivity.EXTRA_USE_SAF, false) == true) {
            pickFolder.launch(null)
            return@registerForActivityResult
        }
        val paths = data?.getStringArrayListExtra(FolderPickActivity.EXTRA_PATHS)
        if (!paths.isNullOrEmpty()) {
            enqueueLocalDirs(paths)
        }
    }

    private val pickGallery = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            return@registerForActivityResult
        }
        val extras = if (Build.VERSION.SDK_INT >= 33) {
            result.data?.getParcelableArrayListExtra(GalleryPickActivity.EXTRA_URIS, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            result.data?.getParcelableArrayListExtra(GalleryPickActivity.EXTRA_URIS)
        }
        enqueueUris(extras ?: urisFromPicker(result.data))
    }

    private val askMedia = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (hasGalleryAccess()) {
            startGallery()
        } else {
            Toast.makeText(context, Lang.user("需要相册权限才能多选图片"), Toast.LENGTH_SHORT).show()
        }
    }

    private val fileIo = object : FileIoCallback {
        override fun onProgress(incoming: Boolean, name: String, done: Long, total: Long, seq: Int, of: Int) {
            uiProgress(incoming, name, done, total, seq, of)
        }

        override fun onReceived(name: String, where: String) {
            uiFileDone("已保存 $name", where)
        }

        override fun onReceiveFailed(name: String, err: String) {
            when {
                err.contains("冷却") -> uiFileDone(err, null)
                err.contains("对端取消") -> uiFileDone("对面已取消", null)
                err.contains("已取消") -> uiFileDone("已取消", null)
                else -> uiFileDone("接收失败 $name: $err", null)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMessengerBinding.inflate(inflater, container, false)
        tsviewModel.update(3, null, null, null, null, null, null)
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                tsviewModel.uiState.collect {
                    if (it.messageContent == Constant.CF) {
                        cleanEditText()
                        tsviewModel.update(null, null, null, null, null, "", null)
                    } else if (it.messageContent.isNotEmpty() && it.messageContent != lastClipData) {
                        lastClipData = it.messageContent
                        copyToClickboard(it.messageContent)
                    }
                    refreshPeopleButton()
                    refreshLinkStatus()
                    if (!it.isServerMode && !it.isClientConnected && TsClient.peer?.isAlive != true &&
                        !ClientLink.reconnecting
                    ) {
                        if (findNavController().currentDestination?.id == R.id.messengerFragment) {
                            Log.d(Constant.TAG, "onCreateView: 消息界面主动返回")
                            leaveMessenger(remote = true)
                        }
                    }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LanAuthGate.snap.collect {
                    if (_binding == null) {
                        return@collect
                    }
                    refreshPeopleButton()
                    if (peopleDialog?.isShowing == true) {
                        fillPeople()
                    }
                }
            }
        }
        return binding.root
    }

    private lateinit var appCtx: Context

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        appCtx = requireContext().applicationContext
        FileTransfer.callback = fileIo
        FileTransfer.onPendingChanged = {
            activity?.runOnUiThread { refreshPendingList() }
        }
        TsClient.peer?.setFileIo(fileIo)
        TsServer.setFileIoCurrent(fileIo)
        pendingCapListener = ViewTreeObserver.OnGlobalLayoutListener { capPendingHeight() }
        binding.root.viewTreeObserver.addOnGlobalLayoutListener(pendingCapListener)
        refreshPendingList()
        ShareInbox.onOffer = {
            activity?.runOnUiThread { applySharedText() }
        }
        applySharedText()

        binding.buttonClearPending.setOnClickListener {
            if (!FileTransfer.clearPending()) {
                Toast.makeText(context, Lang.user("发送中不能清空"), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(context, Lang.user("已清空待发列表"), Toast.LENGTH_SHORT).show()
        }

        binding.sessionButton.setOnClickListener { showPeople() }
        bindSendTargetSpinner()
        refreshPeopleButton()
        refreshLinkStatus()

        binding.buttonSend.setOnClickListener {
            if (FileTransfer.pendingCount() > 0) {
                if (fileLoopRunning) {
                    Toast.makeText(context, Lang.user("正在发送文件"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                startFileLoop()
                return@setOnClickListener
            }
            val text = binding.editText.text.toString()
            if (text.isBlank() || sending) {
                return@setOnClickListener
            }
            sending = true
            val serverMode = tsviewModel.uiState.value.isServerMode
            Thread({
                try {
                    if (serverMode) {
                        val route = SendPrefs.routeSend()
                        if (route.block != null) {
                            uiSendDone(false, text, route.block)
                            return@Thread
                        }
                        var delivered = 0
                        if (route.app) {
                            val n = TsServer.sendToAllCurrent(text)
                            if (n > 0) {
                                delivered += n
                            }
                        }
                        if (route.web) {
                            val web = WebHost.pushText(text)
                            when {
                                web == 1 -> delivered++
                                web == -1 && delivered == 0 -> {
                                    uiSendDone(false, text, "文字超过 64KB")
                                    return@Thread
                                }
                            }
                        }
                        if (delivered > 0) {
                            uiSendDone(true, text, null)
                        } else {
                            uiSendDone(false, text, route.block ?: "没有已连接的客户端")
                        }
                        return@Thread
                    } else {
                        val peer = TsClient.peer
                        if (peer == null || !peer.isAlive) {
                            uiSendDone(
                                false,
                                text,
                                if (ClientLink.reconnecting) "连接断开，正在重连" else "尚未握手或已断开"
                            )
                            return@Thread
                        }
                        peer.sendText(text)
                    }
                    uiSendDone(true, text, null)
                } catch (e: Exception) {
                    e.printStackTrace()
                    uiSendDone(false, text, "发送失败: ${e.message}")
                }
            }, "ts-send").start()
        }

        binding.buttonFile.setOnClickListener {
            openSystemGallery()
        }
        bindHoldAction(binding.buttonFile, R.string.messager_file_btn, R.string.messager_file_long) {
            openFileManager()
        }
        bindHoldAction(binding.buttonSend, R.string.messager_send_btn, R.string.messager_send_long) {
            pickFolderApp.launch(Intent(requireContext(), FolderPickActivity::class.java))
        }
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    leaveMessenger(remote = false)
                }
            }
        )

        binding.buttonCancelFile.setOnClickListener {
            cancelSend.set(true)
            cancelling.set(true)
            TsClient.peer?.cancelFile()
            TsServer.cancelFilesCurrent()
            WebInbox.abortActive()
            if (fileLoopRunning) {
                _binding?.filePercent?.text = Lang.s(R.string.L_cancelling)
                _binding?.fileMeta?.text = Lang.s(R.string.L_stopping)
            } else {
                finishCancelUi()
            }
        }
    }

    private fun bindHoldAction(button: MaterialButton, shortLabel: Int, longLabel: Int, action: () -> Unit) {
        val bg = button.backgroundTintList
        val stroke = button.strokeColor
        val textColor = button.textColors
        val holdBg = ColorStateList.valueOf(
            MaterialColors.getColor(button, com.google.android.material.R.attr.colorSecondary)
        )
        val holdStroke = ColorStateList.valueOf(
            MaterialColors.getColor(button, com.google.android.material.R.attr.colorSecondary)
        )
        val holdText = MaterialColors.getColor(button, com.google.android.material.R.attr.colorOnSecondary)
        val slop = ViewConfiguration.get(button.context).scaledTouchSlop
        var tracking = false
        var armed = false
        val arm = Runnable {
            if (!tracking || _binding == null) {
                return@Runnable
            }
            armed = true
            button.text = getString(longLabel)
            button.backgroundTintList = holdBg
            button.strokeColor = holdStroke
            button.setTextColor(holdText)
        }
        fun inside(e: MotionEvent): Boolean {
            return e.x >= -slop && e.y >= -slop &&
                e.x < button.width + slop && e.y < button.height + slop
        }
        fun restore() {
            button.removeCallbacks(arm)
            tracking = false
            armed = false
            button.isPressed = false
            button.text = getString(shortLabel)
            button.backgroundTintList = bg
            button.strokeColor = stroke
            button.setTextColor(textColor)
        }
        holdArms.add(button to arm)
        // 占住 touch 槽，并打标防止 ButtonFeel 布局回调再盖掉长按
        button.setTag(R.id.tag_btn_hold, true)
        button.setTag(R.id.tag_btn_feel, true)
        button.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tracking = true
                    armed = false
                    button.isPressed = true
                    button.performHapticFeedback(
                        HapticFeedbackConstants.KEYBOARD_TAP,
                        HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
                    )
                    button.removeCallbacks(arm)
                    button.postDelayed(arm, ViewConfiguration.getLongPressTimeout().toLong())
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (tracking && !inside(e)) {
                        restore()
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val fireLong = tracking && armed && inside(e)
                    val fireShort = tracking && !armed && inside(e)
                    restore()
                    if (fireLong) {
                        action()
                    } else if (fireShort) {
                        button.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    restore()
                    true
                }
                else -> false
            }
        }
    }

    private fun openSystemGallery() {
        val perms = mediaPermissions()
        val need = perms.filter {
            ContextCompat.checkSelfPermission(requireContext(), it) != PackageManager.PERMISSION_GRANTED
        }
        if (need.isEmpty()) {
            startGallery()
        } else {
            askMedia.launch(need.toTypedArray())
        }
    }

    private fun startGallery() {
        val left = (Protocol.FILE_BATCH_MAX - FileTransfer.flatCount()).coerceAtLeast(1)
        val i = Intent(requireContext(), GalleryPickActivity::class.java)
        i.putExtra(GalleryPickActivity.EXTRA_MAX, left)
        pickGallery.launch(i)
    }

    private fun hasGalleryAccess(): Boolean {
        val ctx = requireContext()
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_IMAGES) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_VIDEO) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private fun mediaPermissions(): Array<String> {
        val list = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            list.add(Manifest.permission.READ_MEDIA_IMAGES)
            list.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            list.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            list.add(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
        return list.toTypedArray()
    }

    private fun openFileManager() {
        pickFiles.launch(arrayOf("*/*"))
    }

    private fun urisFromPicker(data: Intent?): List<Uri> {
        if (data == null) {
            return emptyList()
        }
        val out = LinkedHashSet<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { out.add(it) }
            }
        }
        data.data?.let { out.add(it) }
        val streams = if (Build.VERSION.SDK_INT >= 33) {
            data.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            data.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        }
        streams?.forEach { uri ->
            if (uri != null) {
                out.add(uri)
            }
        }
        @Suppress("DEPRECATION")
        data.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { out.add(it) }
        return out.toList()
    }

    private fun enqueueLocalDirs(paths: List<String>) {
        val app = requireContext().applicationContext
        Toast.makeText(app, Lang.user("正在扫描文件夹…"), Toast.LENGTH_SHORT).show()
        Thread({
            var name = ""
            var added = 0
            for (p in paths) {
                val dir = java.io.File(p)
                val r = try {
                    FileTransfer.ingestLocalDir(dir)
                } catch (e: Exception) {
                    e.printStackTrace()
                    "" to 0
                }
                if (r.second > 0) {
                    name = r.first
                    added += r.second
                }
            }
            activity?.runOnUiThread {
                if (_binding == null) {
                    return@runOnUiThread
                }
                if (added == 0) {
                    Toast.makeText(app, Lang.user("文件夹是空的或无法读取"), Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                Toast.makeText(app, Lang.user("已加入文件夹 $name（$added 个文件），点发送才传"), Toast.LENGTH_SHORT).show()
                refreshPendingList()
            }
        }, "ts-ingest-local").start()
    }

    private fun enqueueTree(uri: Uri) {
        val app = requireContext().applicationContext
        try {
            app.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        Toast.makeText(app, Lang.user("正在扫描文件夹…"), Toast.LENGTH_SHORT).show()
        Thread({
            val (treeName, added) = try {
                FileTransfer.ingestSharedFolder(app, uri)
            } catch (e: Exception) {
                e.printStackTrace()
                "" to 0
            }
            activity?.runOnUiThread {
                if (_binding == null) {
                    return@runOnUiThread
                }
                if (added == 0) {
                    Toast.makeText(app, Lang.user("文件夹是空的或无法读取"), Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                Toast.makeText(app, Lang.user("已加入文件夹 $treeName（$added 个文件），点发送才传"), Toast.LENGTH_SHORT).show()
                refreshPendingList()
            }
        }, "ts-ingest-tree").start()
    }

    private fun enqueueUris(uris: List<android.net.Uri>?) {
        if (uris.isNullOrEmpty()) {
            return
        }
        val act = requireContext()
        val app = act.applicationContext
        if (uris.size == 1 && FileTransfer.isFolderUri(app, uris[0])) {
            enqueueTree(uris[0])
            return
        }
        for (uri in uris) {
            try {
                act.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
        }
        Toast.makeText(app, Lang.user("正在加入待发…"), Toast.LENGTH_SHORT).show()
        Thread({
            var added = 0
            var overflow = false
            for (uri in uris) {
                if (FileTransfer.isFolderUri(app, uri)) {
                    added += FileTransfer.ingestSharedFolder(app, uri).second
                    continue
                }
                if (FileTransfer.flatCount() >= Protocol.FILE_BATCH_MAX) {
                    overflow = true
                    break
                }
                val item = try {
                    FileTransfer.ingest(app, uri)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (FileTransfer.add(item)) {
                    added++
                }
            }
            val a = added
            val over = overflow
            activity?.runOnUiThread {
                if (_binding == null) {
                    return@runOnUiThread
                }
                if (a == 0 && !over) {
                    Toast.makeText(app, Lang.user("无法读取所选文件"), Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                if (over) {
                    Toast.makeText(app, Lang.user("待发最多 ${Protocol.FILE_BATCH_MAX} 个"), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(app, Lang.user("已加入待发（+$a），点发送才传"), Toast.LENGTH_SHORT).show()
                }
                refreshPendingList()
            }
        }, "ts-ingest").start()
    }

    private fun refreshPendingList() {
        val b = _binding ?: return
        val items = FileTransfer.snapshot()
        b.pendingList.removeAllViews()
        if (items.isEmpty()) {
            b.pendingBox.visibility = View.GONE
            return
        }
        b.pendingBox.visibility = View.VISIBLE
        b.pendingTitle.text = getString(R.string.messager_pending_title, items.size)
        capPendingHeight()
        val inflater = layoutInflater
        for ((i, item) in items.withIndex()) {
            val row = inflater.inflate(R.layout.item_pending_file, b.pendingList, false)
            row.findViewById<android.widget.TextView>(R.id.pendingIndex).text = "${i + 1}."
            row.findViewById<android.widget.TextView>(R.id.pendingName).text =
                if (!item.treeName.isNullOrBlank() && !item.relPath.isNullOrBlank()) {
                    "${item.treeName}/${item.relPath}"
                } else {
                    item.name
                }
            row.findViewById<android.widget.ImageButton>(R.id.pendingRemove).setOnClickListener {
                if (fileLoopRunning) {
                    Toast.makeText(context, Lang.user("发送中不能移除"), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                FileTransfer.removeId(item.id)
            }
            b.pendingList.addView(row)
        }
    }

    private fun startFileLoop() {
        if (fileLoopRunning) {
            return
        }
        if (FileTransfer.pendingCount() == 0) {
            return
        }
        fileLoopRunning = true
        FileTransfer.beginSend()
        cancelSend.set(false)
        cancelling.set(false)
        cancelUiDone.set(false)
        ignoreProgressUntil = 0L
        TsClient.peer?.prepareOutgoingSend()
        TsServer.prepareOutgoingCurrent()
        val serverMode = tsviewModel.uiState.value.isServerMode
        val resolver = appCtx.contentResolver
        val sentByGroup = HashMap<String, Int>()
        Thread({
            try {
                while (!cancelSend.get()) {
                    val batch = FileTransfer.snapshot()
                    if (batch.isEmpty()) {
                        break
                    }
                    for (item in batch) {
                        if (cancelSend.get()) {
                            break
                        }
                        val g = item.treeName ?: ""
                        val left = FileTransfer.snapshot().count { (it.treeName ?: "") == g }
                        val done = sentByGroup[g] ?: 0
                        sendOne(serverMode, resolver, item, done + 1, done + left)
                        sentByGroup[g] = done + 1
                        FileTransfer.remove(item)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                val msg = e.message ?: e.javaClass.simpleName
                when {
                    cancelSend.get() -> { }
                    msg.contains("cancelled") -> uiFileDone("对面已取消", null)
                    msg.contains("no-inbox") -> uiFileDone("对面无法保存这个文件（路径无效或已取消）", null)
                    else -> uiFileDone("发送失败: $msg", null)
                }
            } finally {
                val localCancel = cancelSend.get()
                fileLoopRunning = false
                FileTransfer.endSend()
                val act = activity
                act?.runOnUiThread {
                    if (localCancel) {
                        finishCancelUi()
                    } else {
                        hideFileBar()
                    }
                    refreshPendingList()
                }
            }
        }, "ts-file").start()
    }

    private fun sendOne(
        serverMode: Boolean,
        resolver: android.content.ContentResolver,
        item: FileTransfer.Item,
        seq: Int,
        of: Int
    ) {
        val opener: TsPeer.StreamOpener = if (item.cacheFile != null) {
            TsPeer.StreamOpener { java.io.FileInputStream(item.cacheFile) }
        } else {
            val uri = item.uri ?: throw java.io.IOException("无法读取文件")
            val cr = activity?.contentResolver ?: resolver
            TsPeer.StreamOpener {
                try {
                    cr.openInputStream(uri)
                } catch (_: Exception) {
                    null
                } ?: if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                    java.io.FileInputStream(java.io.File(uri.path!!))
                } else {
                    throw java.io.IOException("无法读取文件")
                }
            }
        }
        val cancelled = java.util.function.BooleanSupplier { cancelSend.get() }
        if (serverMode) {
            val route = SendPrefs.routeSend()
            if (route.block != null) {
                throw java.io.IOException(route.block)
            }
            var sent = 0
            if (route.app) {
                try {
                    val n = TsServer.sendFileToAllCurrent(
                        item.name, item.size, opener, cancelled, item.treeName, item.relPath, seq, of
                    )
                    if (n > 0) {
                        sent += n
                        if (n > 1) {
                            uiToast("已发给 $n 端：${item.name}")
                        }
                    } else if (!route.web) {
                        throw java.io.IOException(
                            if (n < 0) "服务未运行" else "没有已连接的客户端"
                        )
                    }
                } catch (e: Exception) {
                    if (cancelSend.get() || e.message == "cancelled" || !route.web) {
                        throw e
                    }
                }
            }
            if (route.web) {
                try {
                    val web = WebHost.pushFile(item.name, item.size, item.treeName, item.relPath) {
                        opener.open()
                    }
                    when (web) {
                        1 -> {
                            sent++
                            uiProgress(false, item.name, item.size, item.size, seq, of)
                        }
                        -1 -> if (sent == 0) throw java.io.IOException("文件超过 20GB")
                        -2 -> if (sent == 0) throw java.io.IOException("网页待收已满")
                        else -> if (sent == 0) throw java.io.IOException("兼容模式会话已过期")
                    }
                } catch (e: Exception) {
                    if (sent == 0) {
                        throw e
                    }
                }
            }
            if (sent == 0) {
                throw java.io.IOException(route.block ?: "没有已连接的客户端")
            }
        } else {
            val peer = TsClient.peer
            if (peer == null || !peer.isAlive) {
                throw java.io.IOException(
                    if (ClientLink.reconnecting) "连接断开，正在重连" else "尚未握手或已断开"
                )
            }
            if (!peer.supportsFile()) {
                throw java.io.IOException("对端还不支持文件传输")
            }
            peer.sendFile(item.name, item.size, opener, cancelled, item.treeName, item.relPath, seq, of)
        }
        item.cacheFile?.delete()
    }

    private fun uiProgress(incoming: Boolean, name: String, done: Long, total: Long, seq: Int, of: Int) {
        val act = activity ?: return
        act.runOnUiThread {
            if (cancelling.get() || System.currentTimeMillis() < ignoreProgressUntil) {
                return@runOnUiThread
            }
            if (incoming && done == 0L) {
                cancelUiDone.set(false)
            }
            val b = _binding ?: return@runOnUiThread
            b.fileBar.visibility = View.VISIBLE
            val now = System.currentTimeMillis()
            if (lastProgBytes >= 0 && done >= lastProgBytes) {
                speedWindowBytes += done - lastProgBytes
            }
            lastProgBytes = done
            lastProgAt = now
            if (speedWindowAt == 0L) {
                speedWindowAt = now
            }
            val elapsed = now - speedWindowAt
            if (elapsed >= 400) {
                speedText = formatSpeed(speedWindowBytes * 1000.0 / elapsed)
                speedWindowBytes = 0
                speedWindowAt = now
            }
            val finished = total > 0 && done >= total
            if (!finished && lastUiAt > 0 && now - lastUiAt < 200 && name == shownName) {
                return@runOnUiThread
            }
            lastUiAt = now
            val pct = if (total > 0) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
            b.fileProgress.progress = pct * 10
            b.filePercent.text = "$pct%"
            val dir = if (incoming) Lang.s(R.string.L_in) else Lang.s(R.string.L_out)
            val xy = if (of > 1 && seq > 0) "  $seq/$of" else ""
            val spd = if (speedText.isNotEmpty()) "  ·  $speedText" else ""
            b.fileMeta.text = "$dir$xy$spd"
            if (name != shownName) {
                shownName = name
                b.fileName.text = name
            }
        }
    }

    private fun hideFileBar() {
        cancelling.set(false)
        ignoreProgressUntil = System.currentTimeMillis() + 300L
        lastProgBytes = -1L
        lastUiAt = 0L
        speedWindowBytes = 0
        speedWindowAt = 0L
        speedText = ""
        shownName = ""
        val b = _binding ?: return
        b.fileBar.visibility = View.GONE
        b.filePercent.text = ""
        b.fileMeta.text = ""
        b.fileName.text = ""
        b.fileProgress.progress = 0
    }

    private fun finishCancelUi() {
        val first = cancelUiDone.compareAndSet(false, true)
        hideFileBar()
        if (first) {
            Toast.makeText(context, Lang.user("已取消"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun uiFileDone(msg: String, where: String?) {
        val act = activity ?: return
        act.runOnUiThread {
            if (msg.contains("冷却")) {
                cancelUiDone.set(true)
                hideFileBar()
                refreshPendingList()
                Toast.makeText(context, Lang.user(msg), Toast.LENGTH_LONG).show()
                return@runOnUiThread
            }
            if (msg == "对面已取消") {
                cancelUiDone.set(true)
                hideFileBar()
                refreshPendingList()
                Toast.makeText(context, Lang.user("对面已取消"), Toast.LENGTH_SHORT).show()
                return@runOnUiThread
            }
            if (msg == "已取消" || cancelling.get()) {
                finishCancelUi()
                refreshPendingList()
                return@runOnUiThread
            }
            val b = _binding
            if (!fileLoopRunning && b != null) {
                hideFileBar()
            }
            refreshPendingList()
            val extra = if (where.isNullOrBlank()) "" else "\n$where"
            Toast.makeText(context, Lang.user(msg + extra), Toast.LENGTH_SHORT).show()
        }
    }

    private fun uiToast(msg: String) {
        val act = activity ?: return
        act.runOnUiThread {
            Toast.makeText(context, Lang.user(msg), Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatSpeed(bps: Double): String {
        if (bps < 0) {
            return ""
        }
        if (bps < 1024) {
            return String.format("%.0f B/s", bps)
        }
        if (bps < 1024 * 1024) {
            return String.format("%.1f KB/s", bps / 1024)
        }
        return String.format("%.1f MB/s", bps / (1024 * 1024))
    }

    private fun uiSendDone(ok: Boolean, sent: String, err: String?) {
        val act = activity ?: return
        act.runOnUiThread {
            sending = false
            if (ok) {
                val now = _binding?.editText?.text?.toString()
                if (sent == now) {
                    tsviewModel.cleanEditText()
                }
            } else if (err != null) {
                Toast.makeText(context, Lang.user(err), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun leaveMessenger(remote: Boolean) {
        if (leaving) {
            return
        }
        leaving = true
        hideIme()
        if (fileLoopRunning) {
            cancelSend.set(true)
            cancelling.set(true)
            TsClient.peer?.cancelFile()
            TsServer.cancelFilesCurrent()
            WebInbox.abortActive()
        }
        if (!tsviewModel.uiState.value.isServerMode) {
            ClientLink.stop()
            TsClient.close()
            tsviewModel.update(1, null, false, null, null, null, -1)
            KeepAlive.sessionActive = false
            KeepAlive.sessionPort = 0
        }
        if (remote) {
            Toast.makeText(context, Lang.user("Disconnect."), Toast.LENGTH_SHORT).show()
        }
        val nav = findNavController()
        if (nav.currentDestination?.id == R.id.messengerFragment) {
            nav.popBackStack()
        }
    }

    private fun hideIme() {
        val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return
        val token = activity?.currentFocus?.windowToken ?: view?.windowToken ?: return
        imm.hideSoftInputFromWindow(token, 0)
    }

    private fun applySharedText() {
        val b = _binding ?: return
        val text = ShareInbox.take() ?: return
        val cur = b.editText.text?.toString().orEmpty()
        if (cur.isBlank()) {
            b.editText.setText(text)
        } else {
            b.editText.setText(cur.trimEnd() + "\n" + text)
        }
        b.editText.setSelection(b.editText.text?.length ?: 0)
    }

    private fun cleanEditText() {
        binding.editText.text.clear()
    }

    private fun copyToClickboard(text: String) {
        val clipboardManager =
            requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip: ClipData = ClipData.newPlainText("copy text", text)
        clipboardManager.setPrimaryClip(clip)
        println("已复制到剪辑板。")
    }

    private fun capPendingHeight() {
        val b = _binding ?: return
        val h = b.root.height
        if (h <= 0) {
            return
        }
        val max = (h * 0.5f).toInt().coerceAtLeast(120)
        val lp = b.pendingBox.layoutParams as? ConstraintLayout.LayoutParams ?: return
        if (lp.matchConstraintMaxHeight != max) {
            lp.matchConstraintMaxHeight = max
            b.pendingBox.layoutParams = lp
        }
    }

    override fun onStart() {
        super.onStart()
        if (tsviewModel.uiState.value.isServerMode) {
            WebHost.onChanged = {
                if (_binding != null) {
                    refreshPeopleButton()
                    if (peopleDialog?.isShowing == true) {
                        fillPeople()
                    }
                }
            }
        }
        refreshPeopleButton()
    }

    private fun bindSendTargetSpinner() {
        paintSendTargetBtn()
        binding.sendTargetBtn.setOnClickListener { showSendTargetMenu() }
    }

    private fun paintSendTargetBtn() {
        val b = _binding ?: return
        val labels = resources.getStringArray(R.array.server_send_target_options)
        val idx = SendPrefs.getSendTargetIndex().coerceIn(0, labels.lastIndex)
        b.sendTargetBtn.text = labels[idx] + " ▾"
        b.sendTargetBtn.contentDescription = getString(R.string.server_send_target) + " " + labels[idx]
    }

    private fun showSendTargetMenu() {
        val labels = resources.getStringArray(R.array.server_send_target_options)
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.server_send_target)
            .setSingleChoiceItems(labels, SendPrefs.getSendTargetIndex().coerceIn(0, labels.lastIndex)) { d, which ->
                SendPrefs.setSendTargetIndex(which)
                paintSendTargetBtn()
                d.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshLinkStatus() {
        val b = _binding ?: return
        if (tsviewModel.uiState.value.isServerMode) {
            b.linkStatus.visibility = View.GONE
            return
        }
        val port = KeepAlive.sessionPort
        val reconnecting = ClientLink.reconnecting
        b.linkStatus.visibility = View.VISIBLE
        b.linkStatus.text = when {
            reconnecting && port > 0 -> getString(R.string.keepalive_reconnecting_port, port)
            reconnecting -> getString(R.string.keepalive_reconnecting)
            port > 0 -> getString(R.string.messager_link_ok_port, port)
            else -> getString(R.string.messager_link_ok)
        }
        val color = if (reconnecting) {
            MaterialColors.getColor(b.linkStatus, com.google.android.material.R.attr.colorError)
        } else {
            MaterialColors.getColor(b.linkStatus, com.google.android.material.R.attr.colorOnSurface)
        }
        b.linkStatus.setTextColor(color)
        val sendColor = if (reconnecting) {
            MaterialColors.getColor(b.buttonSend, com.google.android.material.R.attr.colorError)
        } else {
            MaterialColors.getColor(b.buttonSend, com.google.android.material.R.attr.colorPrimary)
        }
        b.buttonSend.backgroundTintList = ColorStateList.valueOf(sendColor)
    }

    private fun refreshPeopleButton() {
        val b = _binding ?: return
        val server = tsviewModel.uiState.value.isServerMode
        b.rowMeta.visibility = if (server) View.VISIBLE else View.GONE
        if (!server) {
            peopleDialog?.dismiss()
            return
        }
        paintSendTargetBtn()
        val running = TsServer.isRunningCurrent()
        val pending = if (running) LanAuthGate.snap.value.pending.size else 0
        val alive = if (running) TsServer.listAliveClientsCurrent().size else 0
        val web = if (WebHost.isRunning()) WebHost.listenerCount() else 0
        val online = alive + web
        b.sessionButton.text = when {
            !running && web == 0 -> getString(R.string.server_session_idle)
            pending > 0 -> getString(R.string.server_session_pending, pending, online)
            else -> getString(R.string.server_session_online, online)
        }
        // 有待授权时用主色，文字按钮也能一眼看到
        val color = if (pending > 0) {
            MaterialColors.getColor(b.sessionButton, com.google.android.material.R.attr.colorPrimary)
        } else {
            MaterialColors.getColor(b.sessionButton, com.google.android.material.R.attr.colorOnSurface)
        }
        b.sessionButton.setTextColor(color)
    }

    private fun showPeople() {
        if (!isAdded || _binding == null) {
            return
        }
        if (!TsServer.isRunningCurrent() && !WebHost.isRunning()) {
            Toast.makeText(context, R.string.server_session_need_start, Toast.LENGTH_SHORT).show()
            return
        }
        if (peopleDialog?.isShowing == true) {
            fillPeople()
            return
        }
        val box = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        peopleBox = box
        fillPeople()
        val scroll = ScrollView(requireContext()).apply { addView(box) }
        peopleDialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.server_session_title)
            .setView(scroll)
            .setPositiveButton(R.string.server_session_close, null)
            .setOnDismissListener {
                peopleDialog = null
                peopleBox = null
            }
            .create()
        peopleDialog?.show()
    }

    private fun fillPeople() {
        val box = peopleBox ?: return
        box.removeAllViews()
        val density = resources.displayMetrics.density
        val running = TsServer.isRunningCurrent()
        val pending = if (running) LanAuthGate.snap.value.pending else emptyList()
        val alive = if (running) TsServer.listAliveClientsCurrent() else emptyList()
        val web = if (WebHost.isRunning()) WebHost.listenerHosts() else emptyList()

        box.addView(peopleSection(getString(R.string.server_auth_pending_title) + "  ${pending.size}"))
        if (pending.isEmpty()) {
            box.addView(peopleMuted(getString(R.string.server_session_no_pending)))
        } else {
            for (item in pending) {
                val title = item.name.ifBlank { item.host }
                val hostLine = if (item.sas.isBlank()) item.host else "${item.host}  ·  " + Lang.s(R.string.L_check_1_s, item.sas)
                box.addView(
                    peopleCard(
                        title,
                        if (hostLine == title) "" else hostLine,
                        listOf(
                            peopleAction(getString(R.string.server_auth_allow)) {
                                LanAuthGate.decide(item.host, "allow")
                            },
                            peopleAction(getString(R.string.server_auth_deny)) {
                                LanAuthGate.decide(item.host, "deny")
                            },
                            peopleAction(getString(R.string.server_auth_blacklist)) {
                                LanAuthGate.decide(item.host, "blacklist")
                            }
                        )
                    )
                )
            }
        }

        box.addView(peopleSection(getString(R.string.server_alive_clients_title) + "  ${alive.size + web.size}"))
        if (alive.isEmpty() && web.isEmpty()) {
            box.addView(peopleMuted(getString(R.string.server_session_no_clients)))
        }
        for (c in alive) {
            val title = c.name.ifBlank { c.host }
            val host = if (c.name.isBlank()) "" else c.host
            box.addView(
                peopleCard(
                    title,
                    host,
                    listOf(
                        peopleAction(getString(R.string.server_kick)) {
                            TsServer.kickHostCurrent(c.host)
                            refreshPeopleButton()
                            fillPeople()
                        },
                        peopleAction(getString(R.string.server_auth_blacklist)) {
                            LanAuthGate.addBlacklist(c.host)
                            TsServer.kickHostCurrent(c.host)
                            Toast.makeText(context, Lang.user("已拉黑并踢下线 ${c.host}"), Toast.LENGTH_SHORT).show()
                            refreshPeopleButton()
                            fillPeople()
                        }
                    )
                )
            )
        }
        web.forEachIndexed { index, host ->
            box.addView(
                peopleCard(
                    Lang.s(R.string.L_web_1_s, WebHost.currentWay()),
                    host,
                    listOf(
                        peopleAction(getString(R.string.server_kick)) {
                            WebHost.dropListener(index, host)
                            refreshPeopleButton()
                            fillPeople()
                        },
                        peopleAction(getString(R.string.server_auth_blacklist)) {
                            SendPrefs.addWebBlacklist(host)
                            Toast.makeText(context, Lang.user("已拉黑并踢下线 $host"), Toast.LENGTH_SHORT).show()
                            refreshPeopleButton()
                            fillPeople()
                        }
                    )
                )
            )
        }
        if (alive.size + web.size > 1) {
            val kickAll = peopleAction(getString(R.string.server_kick_all), fill = true) {
                for (c in TsServer.listAliveClientsCurrent()) {
                    TsServer.kickHostCurrent(c.host)
                }
                WebHost.dropAllListeners()
                refreshPeopleButton()
                fillPeople()
            }
            (kickAll.layoutParams as LinearLayout.LayoutParams).topMargin = (8 * density).toInt()
            box.addView(kickAll)
        }
    }

    private fun peopleSection(text: String): TextView {
        val density = resources.displayMetrics.density
        return TextView(requireContext()).apply {
            this.text = text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setPadding(0, (10 * density).toInt(), 0, 0)
        }
    }

    private fun peopleMuted(text: String): TextView {
        return TextView(requireContext()).apply {
            this.text = text
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            alpha = 0.6f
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

    /** 一台设备一个框：标题 + 操作按钮并排。 */
    private fun peopleCard(title: String, host: String, buttons: List<MaterialButton>): LinearLayout {
        val density = resources.displayMetrics.density
        val fill = themeColor(com.google.android.material.R.attr.colorSurfaceContainerLow)
        val stroke = themeColor(com.google.android.material.R.attr.colorOutline)
        val card = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(fill)
                setStroke((1 * density).toInt().coerceAtLeast(1), stroke)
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
        return card
    }

    private fun peopleAction(label: String, fill: Boolean = false, onClick: () -> Unit): MaterialButton {
        val density = resources.displayMetrics.density
        val height = (40 * density).toInt()
        return MaterialButton(
            requireContext(),
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = label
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
            layoutParams = if (fill) {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height)
            } else {
                LinearLayout.LayoutParams(0, height, 1f)
            }
            setOnClickListener { onClick() }
        }
    }

    override fun onDestroyView() {
        peopleDialog?.dismiss()
        peopleDialog = null
        peopleBox = null
        for ((button, arm) in holdArms) {
            button.removeCallbacks(arm)
        }
        holdArms.clear()
        _binding?.root?.viewTreeObserver?.let { obs ->
            pendingCapListener?.let { obs.removeOnGlobalLayoutListener(it) }
        }
        pendingCapListener = null
        val destId = try {
            findNavController().currentDestination?.id
        } catch (_: Exception) {
            null
        }
        super.onDestroyView()
        if (FileTransfer.callback === fileIo) {
            FileTransfer.callback = null
        }
        FileTransfer.onPendingChanged = null
        if (ShareInbox.onOffer != null) {
            ShareInbox.onOffer = null
        }
        // 去设置页只是 replace 当前页，isRemoving 也会为 true，不能当断开。
        // 只有回到连接页或退出 Activity 才关连接。
        val leaveToHome = destId == R.id.ClientFragment || destId == R.id.ServerFragment
        if (!tsviewModel.uiState.value.isServerMode && (leaving || leaveToHome)) {
            ClientLink.stop()
            TsClient.close()
            tsviewModel.update(1, null, false, null, null, null, -1)
            KeepAlive.sessionActive = false
            KeepAlive.sessionPort = 0
        }
        _binding = null
    }
}
