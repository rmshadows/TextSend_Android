package cn.rmshadows.textsend

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.text.method.LinkMovementMethod
import com.king.zxing.util.CodeUtils
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.text.HtmlCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.navigateUp
import androidx.navigation.ui.setupActionBarWithNavController
import cn.rmshadows.textsend.databinding.ActivityMainBinding
import cn.rmshadows.textsend.viewmodels.TextsendViewModel
import kotlinx.coroutines.launch
import protocol.Protocol
import protocol.TsClient
import protocol.TsServer
import kotlin.system.exitProcess


class MainActivity : AppCompatActivity() {
    private lateinit var appBarConfiguration: AppBarConfiguration
    private lateinit var binding: ActivityMainBinding
    private lateinit var viewModel: TextsendViewModel
    private var shareAgain: ShareJob? = null

    private val audioReadPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val job = shareAgain
        shareAgain = null
        if (job == null) {
            return@registerForActivityResult
        }
        if (!granted) {
            Toast.makeText(this, Lang.user("没有读取音频的权限，分享的录音加不进来"), Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        enqueueShare(job, asked = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        val navController = navController()
        appBarConfiguration = AppBarConfiguration(navController.graph)
        setupActionBarWithNavController(navController, appBarConfiguration)

        viewModel = ViewModelProvider(this)[TextsendViewModel::class.java]
        restoreLiveSession()
        if (savedInstanceState == null) {
            handleShare(intent)
            goMessengerIfConnected()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        restoreLiveSession()
        handleShare(intent)
        goMessengerIfConnected()
    }

    private fun sessionAlive(): Boolean {
        val client = TsClient.peer?.isAlive == true
        val server = TsServer.isRunningCurrent()
        return client || server
    }

    private fun restoreLiveSession() {
        val peer = TsClient.peer
        if (peer != null && peer.isAlive) {
            viewModel.update(3, false, true, null, null, null, 2)
            return
        }
        if (TsServer.isRunningCurrent()) {
            val n = TsServer.aliveCountCurrent()
            viewModel.update(3, true, n > 0, null, null, null, if (n > 0) 2 else -1)
        }
    }

    private fun goMessengerIfConnected() {
        if (!sessionAlive()) {
            return
        }
        binding.root.post {
            val nav = navController()
            when (nav.currentDestination?.id) {
                R.id.messengerFragment -> { }
                R.id.ClientFragment -> nav.navigate(R.id.action_ClientFragment_to_messengerFragment)
                R.id.ServerFragment -> nav.navigate(R.id.action_ServerFragment_to_messengerFragment)
            }
        }
    }

    private fun handleShare(intent: Intent?) {
        if (intent == null) {
            return
        }
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) {
            return
        }
        val hint = FileTransfer.folderHint(
            intent.getStringExtra(Intent.EXTRA_SUBJECT)
                ?: intent.getStringExtra(Intent.EXTRA_TITLE)
                ?: intent.clipData?.description?.label?.toString()
        )
        val uris = shareUris(intent)
        val grant = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        android.util.Log.i(
            "Textsend",
            "share: action=$action type=${intent.type} grant=$grant " +
                "uris=${uris.joinToString(" | ").ifBlank { "-" }} " +
                "extras=${intent.extras?.keySet()?.joinToString(",") ?: "-"}"
        )
        if (uris.isEmpty()) {
            return
        }
        for (uri in uris) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
        }
        intent.action = Intent.ACTION_MAIN
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.data = null
        enqueueShare(ShareJob(uris, hint, intent.type), asked = false)
    }

    private fun enqueueShare(job: ShareJob, asked: Boolean) {
        val app = applicationContext
        Toast.makeText(this, Lang.user("正在加入待发…"), Toast.LENGTH_SHORT).show()
        Thread({
            var added = 0
            var overflow = false
            var folderName: String? = null
            val asFolder = FileTransfer.ingestShareAsFolder(app, job.uris, job.hint)
            if (asFolder != null) {
                folderName = asFolder.first
                added = asFolder.second
            } else {
                for (uri in job.uris) {
                    if (FileTransfer.flatCount() >= Protocol.FILE_BATCH_MAX) {
                        overflow = true
                        break
                    }
                    val item = FileTransfer.ingest(app, uri)
                    if (item == null) {
                        android.util.Log.w("Textsend", "share: ingest null $uri")
                        continue
                    }
                    if (FileTransfer.add(item)) {
                        added++
                    }
                }
            }
            val a = added
            val over = overflow
            val folder = folderName
            runOnUiThread {
                if (a == 0 && !over && !asked && audioPermissionMissing(job)) {
                    shareAgain = job
                    audioReadPermission.launch(audioPermissionName())
                    return@runOnUiThread
                }
                if (a == 0 && !over) {
                    Toast.makeText(this, Lang.user(if (folder != null) "无法读取分享的文件夹" else "无法读取分享的文件"), Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                if (over) {
                    Toast.makeText(this, Lang.user("待发最多 ${Protocol.FILE_BATCH_MAX} 个"), Toast.LENGTH_SHORT).show()
                }
                val connected = sessionAlive() || viewModel.uiState.value.isClientConnected
                val msg = when {
                    folder != null && a > 0 ->
                        "已加入文件夹 $folder（$a 个文件），" +
                            if (connected) "点发送才传" else "连上后到消息页点发送"
                    connected -> getString(R.string.messager_share_added_connected) + "（+$a）"
                    else -> getString(R.string.messager_share_added) + "（+$a）"
                }
                Toast.makeText(this, Lang.user(msg), Toast.LENGTH_SHORT).show()
            }
        }, "ts-share-ingest").start()
    }

    private fun audioPermissionMissing(job: ShareJob): Boolean {
        if (ContextCompat.checkSelfPermission(this, audioPermissionName()) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (job.type?.startsWith("audio/") == true) {
            return true
        }
        val exts = listOf(".mp3", ".m4a", ".aac", ".wav", ".flac", ".ogg", ".opus", ".amr", ".3gp", ".wma")
        return job.uris.any { uri ->
            val n = Uri.decode(uri.toString()).lowercase()
            exts.any { ext -> n.endsWith(ext) }
        }
    }

    private fun audioPermissionName(): String {
        return if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    private data class ShareJob(
        val uris: List<Uri>,
        val hint: String?,
        val type: String?
    )

    private fun shareUris(intent: Intent): List<Uri> {
        val out = LinkedHashSet<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { out.add(it) }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                IntentCompat.getParcelableArrayListExtra(
                    intent, Intent.EXTRA_STREAM, Uri::class.java
                )?.forEach { if (it != null) out.add(it) }
            }
        }
        intent.data?.let { out.add(it) }
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { out.add(it) }
            }
        }
        return out.toList()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // Inflate the menu; this adds items to the action bar if it is present.
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        // Handle action bar item clicks here. The action bar will
        // automatically handle clicks on the Home/Up button, so long
        // as you specify a parent activity in AndroidManifest.xml.
        return when (item.itemId) {
            R.id.action_switch -> {
                switchClientServer()
                true
            }

            R.id.action_settings -> {
                val navController = navController()
                if (navController.currentDestination?.id != R.id.settingsFragment) {
                    navController.navigate(R.id.action_global_to_settings)
                }
                true
            }

            R.id.action_help -> {
                showHelp()
                true
            }

            R.id.action_about -> {
                showAbout()
                true
            }

            R.id.action_quit -> {
                // 退出
                val alertDialogBuilder: AlertDialog.Builder = AlertDialog.Builder(this)
                // 如果import中有R，则失效
                alertDialogBuilder.setIcon(R.mipmap.ic_launcher)
                alertDialogBuilder.setTitle("Textsend for Android")
                alertDialogBuilder.setMessage("Quit Textsend for Android ?")
                alertDialogBuilder.setPositiveButton("Quit") { _, _ -> run { exitProcess(0) } }
                alertDialogBuilder.setNegativeButton("Cancel") { _, _ -> } //...To-do
                alertDialogBuilder.show()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onPrepareOptionsMenu(menu: Menu?): Boolean {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect {
                    // 非客户端禁用切换按钮
                    // https://developer.android.com/develop/ui/views/components/menus?hl=zh-cn
                    if (menu != null) {
                        menu.getItem(0).isEnabled = it.uiIndex == 1
                    }
                }
            }
        }
        return super.onPrepareOptionsMenu(menu)
    }

    private fun showAbout() {
        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val primary = themeAttr(com.google.android.material.R.attr.colorPrimary)
        val muted = themeAttr(android.R.attr.textColorSecondary)
        val message = StringBuilder()
        message.append("<b>")
        message.append(getString(R.string.app_name_full))
        message.append("</b><br/><br/>Version: ")
        message.append(getString(R.string.app_version))
        message.append("<br/>Author: ")
        message.append(getString(R.string.app_Author))
        message.append("<br/>LICENSE: ")
        message.append(getString(R.string.app_License))
        message.append("<br/>Github: ")
        message.append("<a href='${getString(R.string.github)}'>${getString(R.string.github)}</a>")
        val info = TextView(this)
        info.text = HtmlCompat.fromHtml(message.toString(), HtmlCompat.FROM_HTML_MODE_LEGACY)
        info.movementMethod = LinkMovementMethod.getInstance()
        val title = TextView(this)
        title.text = Lang.s(R.string.L_android_download)
        title.setTypeface(title.typeface, Typeface.BOLD)
        title.setPadding(0, pad, 0, (6 * density).toInt())
        val qr = ImageView(this)
        qr.visibility = View.GONE
        qr.adjustViewBounds = true
        val cap = TextView(this)
        cap.text = Lang.s(R.string.L_scan_to_download)
        cap.gravity = Gravity.CENTER_HORIZONTAL
        cap.setTextColor(muted)
        cap.visibility = View.GONE
        val qrSize = (160 * density).toInt()
        fun showQr(url: String) {
            qr.setImageBitmap(CodeUtils.createQRCode(url, qrSize))
            qr.visibility = View.VISIBLE
            cap.visibility = View.VISIBLE
        }
        fun link(label: String, url: String): TextView {
            val view = TextView(this)
            view.text = label
            view.setTextColor(primary)
            view.setTypeface(view.typeface, Typeface.BOLD)
            view.setPadding((4 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), (8 * density).toInt())
            view.setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: Exception) {
                    Toast.makeText(this, R.string.L_cannot_open_a_browser, Toast.LENGTH_SHORT).show()
                }
            }
            view.setOnLongClickListener {
                showQr(url)
                true
            }
            view.setOnHoverListener { _, event ->
                if (event.action == MotionEvent.ACTION_HOVER_ENTER) {
                    showQr(url)
                }
                false
            }
            return view
        }
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(link("GitHub", "https://github.com/rmshadows/TextSend_Android/releases"))
        row.addView(link("Gitee", "https://gitee.com/rmshadows/TextSend_Android/releases"))
        val hint = TextView(this)
        hint.text = Lang.s(R.string.L_hover_qr_hold)
        hint.setTextColor(muted)
        hint.setPadding(0, (4 * density).toInt(), 0, (8 * density).toInt())
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(pad, pad, pad, (4 * density).toInt())
        box.addView(info)
        box.addView(title)
        box.addView(row)
        box.addView(hint)
        box.addView(qr, LinearLayout.LayoutParams(qrSize, qrSize).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
        box.addView(cap)
        val scroll = ScrollView(this)
        scroll.addView(box)
        AlertDialog.Builder(this)
            .setIcon(R.mipmap.ic_textsend)
            .setTitle(R.string.action_about)
            .setView(scroll)
            .setNegativeButton(R.string.L_close, null)
            .show()
    }

    private fun themeAttr(attr: Int): Int {
        val tv = TypedValue()
        if (!theme.resolveAttribute(attr, tv, true)) {
            return 0xFF3D7EFF.toInt()
        }
        return if (tv.resourceId != 0) getColor(tv.resourceId) else tv.data
    }

    private fun showHelp() {
        val body = layoutInflater.inflate(R.layout.dialog_help, null)
        body.findViewById<android.widget.TextView>(R.id.helpBody).text =
            HtmlCompat.fromHtml(getString(R.string.about_help), HtmlCompat.FROM_HTML_MODE_LEGACY)
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_help)
            .setView(body)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** 设置页没有 Client→Server 这条边，硬跳会闪退。先回到主页再切。 */
    private fun switchClientServer() {
        val nav = navController()
        when (nav.currentDestination?.id) {
            R.id.ClientFragment -> nav.navigate(R.id.action_ClientFragment_to_ServerFragment)
            R.id.ServerFragment -> nav.navigate(R.id.action_ServerFragment_to_ClientFragment)
            R.id.settingsFragment, R.id.qrScannerFragment -> {
                if (nav.popBackStack()) {
                    switchClientServer()
                }
            }
        }
    }

    private fun navController(): NavController {
        val host = supportFragmentManager.findFragmentById(R.id.nav_host_fragment_content_main)
        return (host as NavHostFragment).navController
    }

    override fun onSupportNavigateUp(): Boolean {
        val navController = navController()
        if (navController.currentDestination?.id == R.id.messengerFragment) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return navController.navigateUp(appBarConfiguration)
                || super.onSupportNavigateUp()
    }
}