package cn.rmshadows.textsend.viewmodels

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import cn.rmshadows.textsend.ClientConnectionSettings
import cn.rmshadows.textsend.ClientLink
import cn.rmshadows.textsend.FileTransfer
import cn.rmshadows.textsend.KeepAlive
import cn.rmshadows.textsend.Lang
import cn.rmshadows.textsend.LanDiscover
import cn.rmshadows.textsend.LanSocket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import protocol.TsClient
import protocol.TsPeer
import protocol.TsUri
import utils.Constant.Companion.TAG
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException


data class ClientState(
    val serverIp: String = "192.168.",
    val serverPort: Int = 54300,
    /** 8 位 PIN 或扫码/粘贴得到的长密钥 */
    val keyMaterial: String = "",
    /** 扫码 / 粘贴 / 重置时 +1，界面只在这时回填，避免盖住用户改 IP */
    val fillSeq: Int = 0,
    /** 连接失败时 +1，界面弹短提示 */
    val errorSeq: Int = 0,
    val lastError: String? = null
)


class ClientFragmentViewModel(application: Application) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(ClientState())
    val uiState: StateFlow<ClientState> = _uiState.asStateFlow()

    init {
        ClientConnectionSettings.getLast()?.let { (ip, port, pin) ->
            _uiState.value = ClientState(
                serverIp = ip,
                serverPort = port,
                keyMaterial = pin,
                fillSeq = 1
            )
        }
    }

    fun applyFields(ip: String, port: Int, secret: String) {
        val uri = parseTs(ip) ?: parseTs(secret)
        if (uri != null) {
            applyUri(uri)
            return
        }
        if (port in 1..65535) {
            LanDiscover.setConnectPort(port)
        }
        _uiState.update {
            it.copy(
                serverIp = ip.trim(),
                serverPort = port,
                keyMaterial = secret.trim()
            )
        }
    }

    fun applyUri(uri: TsUri) {
        if (uri.port in 1..65535) {
            LanDiscover.setConnectPort(uri.port)
        }
        _uiState.update {
            it.copy(
                serverIp = uri.host,
                serverPort = uri.port,
                keyMaterial = uri.k,
                fillSeq = it.fillSeq + 1
            )
        }
    }

    /** @return 错误信息；成功为 null */
    fun applyRaw(raw: String): String? {
        val uri = parseTs(raw) ?: return "剪贴板不是 ts:// 连接串"
        applyUri(uri)
        return null
    }

    fun qrScanResult(result: String): String? {
        val uri = parseTs(result) ?: return "请扫描新版 ts:// 二维码"
        applyUri(uri)
        return null
    }

    fun resetInput() {
        _uiState.update {
            ClientState(fillSeq = it.fillSeq + 1)
        }
    }

    /** @return 立即失败时的错误信息；成功启动后台连接则 null */
    fun startClient(tsviewModel: TextsendViewModel): String? {
        val st = uiState.value
        val k = st.keyMaterial.trim()
        if (k.isEmpty()) {
            return "请填 PIN 或长密钥，或粘贴 / 扫描 ts://"
        }
        val uri: TsUri
        try {
            uri = TsUri.parse(TsUri.format(st.serverIp.trim(), st.serverPort, k))
        } catch (e: Exception) {
            return e.message ?: "连接串无效"
        }
        tsviewModel.update(null, null, false, null, null, null, -2)
        KeepAlive.sessionPort = uri.port
        KeepAlive.sessionActive = true
        ClientLink.stop()
        TsClient.close()
        val gen = ClientLink.begin()
        TsClient.abort = false
        LanDiscover.setConnectPort(uri.port)
        val app = getApplication<Application>()
        Thread({
            runSession(app, uri, tsviewModel, gen)
        }, "ts-client").start()
        return null
    }

    fun stopClient(tsviewModel: TextsendViewModel) {
        ClientLink.stop()
        TsClient.close()
        tsviewModel.update(null, null, false, null, null, null, -1)
        KeepAlive.sessionActive = false
        KeepAlive.sessionPort = 0
    }

    private fun runSession(app: Application, uri: TsUri, tsviewModel: TextsendViewModel, gen: Int) {
        var reachedOnce = false
        var delayMs = 0L
        var earlyRetries = 0
        while (ClientLink.want && ClientLink.current() == gen) {
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    return
                }
            }
            if (!ClientLink.want || ClientLink.current() != gen) {
                return
            }
            TsClient.abort = false
            val outcome = connectOnce(app, uri, tsviewModel, gen, reachedOnce)
            if (!ClientLink.want || ClientLink.current() != gen) {
                return
            }
            if (outcome == Outcome.AUTH) {
                ClientLink.stop()
                tsviewModel.update(null, null, false, null, null, null, -1)
                KeepAlive.sessionActive = false
                KeepAlive.sessionPort = 0
                return
            }
            if (outcome == Outcome.RETRY && !reachedOnce && earlyRetries < 4) {
                earlyRetries++
                try {
                    Thread.sleep(400)
                } catch (_: InterruptedException) {
                    return
                }
                continue
            }
            if (outcome == Outcome.UP) {
                reachedOnce = true
                delayMs = 0L
            }
            if (!reachedOnce) {
                if (outcome == Outcome.RETRY) {
                    reportFail("连不上，请确认电脑已启动且同一网段")
                }
                ClientLink.stop()
                tsviewModel.update(null, null, false, null, null, null, -1)
                KeepAlive.sessionActive = false
                KeepAlive.sessionPort = 0
                return
            }
            ClientLink.reconnecting = true
            KeepAlive.sessionActive = true
            tsviewModel.update(null, null, false, null, null, null, -2)
            delayMs = if (delayMs <= 0L) 2000L else (delayMs * 2).coerceAtMost(15000L)
        }
    }

    private enum class Outcome { UP, FAIL, AUTH, RETRY }

    private fun connectOnce(
        app: Application,
        uri: TsUri,
        tsviewModel: TextsendViewModel,
        gen: Int,
        again: Boolean
    ): Outcome {
        val reached = booleanArrayOf(false)
        try {
            Log.i(TAG, "startClient: ${uri.host}:${uri.port} mode=" + if (uri.pinMode) "PIN" else "PSK")
            val sock = LanSocket.connect(app, uri.host, uri.port, 8000)
            TsClient.socket = sock
            if (TsClient.abort || !ClientLink.want || ClientLink.current() != gen) {
                sock.close()
                return Outcome.FAIL
            }
            val holder = arrayOfNulls<TsPeer>(1)
            val peer = TsPeer(sock, uri, { msg -> Log.i(TAG, msg) }, {
                if (ClientConnectionSettings.isRememberEnabled() && uri.pinMode) {
                    ClientConnectionSettings.saveLast(uri.host, uri.port, uri.k)
                }
                reached[0] = true
                ClientLink.reconnecting = false
                tsviewModel.update(null, null, true, null, null, null, 2)
                if (again) {
                    toast(app, "已重新连上")
                }
            }, {
                TsClient.peer = null
                if (ClientLink.want && ClientLink.current() == gen && reached[0]) {
                    ClientLink.reconnecting = true
                    tsviewModel.update(null, null, false, null, null, null, -2)
                    toast(app, "连接断开，正在重连")
                } else if (!ClientLink.want || ClientLink.current() != gen) {
                    tsviewModel.update(null, null, false, null, null, null, -1)
                }
            }, { text ->
                tsviewModel.update(null, null, null, null, null, text, null)
            })
            holder[0] = peer
            TsClient.peer = peer
            peer.setFileIo(FileTransfer.callback)
            if (TsClient.abort || !ClientLink.want || ClientLink.current() != gen) {
                peer.close()
                return Outcome.FAIL
            }
            peer.run()
            if (reached[0]) {
                return Outcome.UP
            }
            if (peer.authRejected()) {
                reportFail(handshakeFailText(peer))
                return Outcome.AUTH
            }
            if (!again && !TsClient.abort) {
                reportFail(handshakeFailText(peer))
            }
            return Outcome.FAIL
        } catch (e: Exception) {
            e.printStackTrace()
            Log.i(TAG, "客户端连接失败: ${e.message}")
            TsClient.close()
            TsClient.abort = false
            if (networkUnreachable(e) && ClientLink.want && ClientLink.current() == gen) {
                return Outcome.RETRY
            }
            if (!again && ClientLink.want && ClientLink.current() == gen) {
                reportFail(connectFailText(e))
            }
            return Outcome.FAIL
        }
    }

    private fun toast(app: Application, msg: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(app, Lang.user(msg), Toast.LENGTH_SHORT).show()
        }
    }

    private fun reportFail(msg: String) {
        _uiState.update {
            it.copy(errorSeq = it.errorSeq + 1, lastError = msg)
        }
    }

    private fun handshakeFailText(peer: TsPeer?): String {
        return when {
            peer?.handshakeTimedOut() == true ->
                "握手超时：请开飞行模式后再开 Wi‑Fi，或关掉「网络加速 / 智能双通道」"
            peer?.authRejected() == true ->
                "握手失败，请确认 PIN 或密钥"
            peer?.handshakeError()?.contains("EPIPE") == true ->
                "连接被断开，请重试"
            else ->
                "握手失败，请确认 PIN 或密钥"
        }
    }

    private fun networkUnreachable(e: Exception): Boolean {
        val msg = e.message ?: return false
        return msg.contains("ENETUNREACH") || msg.contains("Network is unreachable")
    }

    private fun connectFailText(e: Exception): String {
        return when (e) {
            is SocketTimeoutException -> "连不上（超时），请确认 IP 和端口"
            is ConnectException -> "连不上，请确认电脑已启动且同一网段"
            is UnknownHostException -> "IP 无效"
            else -> "连接失败: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun parseTs(raw: String?): TsUri? {
        if (raw.isNullOrBlank()) {
            return null
        }
        val line = raw.trim().lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        return try {
            TsUri.parse(line)
        } catch (_: Exception) {
            null
        }
    }
}
