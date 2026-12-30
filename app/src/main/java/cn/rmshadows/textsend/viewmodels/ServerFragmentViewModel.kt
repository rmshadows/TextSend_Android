package cn.rmshadows.textsend.viewmodels

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import cn.rmshadows.textsend.FileTransfer
import cn.rmshadows.textsend.LanAuthGate
import cn.rmshadows.textsend.LanDiscover
import cn.rmshadows.textsend.PinSettings
import cn.rmshadows.textsend.KeepAlive
import cn.rmshadows.textsend.SendPrefs
import cn.rmshadows.textsend.WebHost
import protocol.PairingMaterial
import protocol.TsServer
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.LinkedList


data class ServerState(
    val preferIpAddr: String = "",
    val serverListenPort: String = "54300",
    val netIps: LinkedList<String> = LinkedList<String>(),
    val serverRunning: Boolean = false,
    val maxConnection: Number = 1,
    val clientCount: Number = 0,
    val pin: String = "",
    val pskB64: String = "",
    val listenError: String = "",
    /** PIN 更换剩余秒。未开启时 -1。 */
    val pinRemainSec: Long = -1
)


class ServerFragmentViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(ServerState())
    val uiState: StateFlow<ServerState> = _uiState.asStateFlow()

    val CUSTOM_INPUT_FLAG = "手动指定..."
    private var serverGen = 0
    private var pinRotateAt = 0L
    private val pinHandler = Handler(Looper.getMainLooper())
    private val pinTick = object : Runnable {
        override fun run() {
            if (!uiState.value.serverRunning) {
                return
            }
            tickPinRotate()
            pinHandler.postDelayed(this, 1000)
        }
    }

    fun update(
        preferIpAddrVal: String?,
        serverListenPortVal: String?,
        netIpsVal: LinkedList<String>?,
        serverRunningVal: Boolean?,
        maxConnectionVal: Number?,
        clientCountVal: Number?,
        pinVal: String? = null,
        pskB64Val: String? = null,
        listenErrorVal: String? = null,
        pinRemainVal: Long? = null
    ) {
        _uiState.update { currentState ->
            currentState.copy(
                preferIpAddr = preferIpAddrVal ?: currentState.preferIpAddr,
                serverListenPort = serverListenPortVal ?: currentState.serverListenPort,
                netIps = netIpsVal ?: currentState.netIps,
                serverRunning = serverRunningVal ?: currentState.serverRunning,
                maxConnection = maxConnectionVal ?: currentState.maxConnection,
                clientCount = clientCountVal ?: currentState.clientCount,
                pin = pinVal ?: currentState.pin,
                pskB64 = pskB64Val ?: currentState.pskB64,
                listenError = listenErrorVal ?: currentState.listenError,
                pinRemainSec = when {
                    pinRemainVal != null -> pinRemainVal
                    pinVal == "" -> -1L
                    else -> currentState.pinRemainSec
                }
            )
        }
    }

    fun getDeviceIP() {
        try {
            collectDeviceIps()
        } catch (e: Exception) {
            e.printStackTrace()
            val onlyCustom = LinkedList<String>()
            onlyCustom.add(CUSTOM_INPUT_FLAG)
            update("", null, onlyCustom, null, null, null)
        }
    }

    private fun collectDeviceIps() {
        val enumerated = NetworkInterface.getNetworkInterfaces()
        if (enumerated == null) {
            val onlyCustom = LinkedList<String>()
            onlyCustom.add(CUSTOM_INPUT_FLAG)
            update("", null, onlyCustom, null, null, null)
            return
        }
        val lan = LinkedList<String>()
        val junk = LinkedList<String>()
        val interfaces: List<NetworkInterface> = Collections.list(enumerated)
        for (intf in interfaces) {
            val rawAddrs = intf.inetAddresses ?: continue
            val addrs: List<InetAddress> = Collections.list(rawAddrs)
            for (addr in addrs) {
                if (addr.isAnyLocalAddress || addr.isMulticastAddress) {
                    continue
                }
                val host = addr.hostAddress?.split("%")?.get(0) ?: continue
                val bucket = if (isJunkHost(addr, host)) junk else lan
                if (!bucket.contains(host)) {
                    bucket.add(host)
                }
            }
        }
        var preferIp: String? = null
        var find172 = false
        for (ip in lan) {
            if (ip.startsWith("192.168")) {
                preferIp = ip
                break
            } else if (ip.startsWith("172.")) {
                preferIp = ip
                find172 = true
            } else if (ip.startsWith("10.") && !find172) {
                preferIp = ip
            }
        }
        if (preferIp == null && lan.isNotEmpty()) {
            preferIp = lan.first
        }
        val ipAddr = LinkedList<String>()
        ipAddr.addAll(lan)
        ipAddr.addAll(junk)
        ipAddr.add(CUSTOM_INPUT_FLAG)
        println("请选择与对端同一局域网的 IP。127.0.0.1 / fe80 / 169.254 仍在列表末尾，默认不选。")
        if (preferIp != null) {
            System.out.printf("猜测局域网 IP：%s%n", preferIp)
        }
        update(preferIp ?: "", null, ipAddr, null, null, null)
    }

    /** 回环、链路本地：列表里留着，不当默认 */
    private fun isJunkHost(addr: InetAddress, raw: String): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress) {
            return true
        }
        if (raw.equals("127.0.0.1", ignoreCase = true) || raw == "::1") {
            return true
        }
        return raw.startsWith("fe80", ignoreCase = true) || raw.startsWith("169.254")
    }

    fun startServer(tsviewModel: TextsendViewModel, viewModel: ServerFragmentViewModel): Boolean {
        val portText = uiState.value.serverListenPort.trim()
        val port = portText.toIntOrNull()
        if (port == null || port !in 1..65535) {
            update(null, null, null, false, null, 0, "", "", "端口无效（1–65535）")
            return false
        }
        pinHandler.removeCallbacks(pinTick)
        pinRotateAt = 0L
        val stoppedWeb = SendPrefs.isWebAppExclusive() && WebHost.isRunning()
        if (stoppedWeb) {
            WebHost.stop()
        }
        LanDiscover.setConnectPort(port)
        serverGen++
        val gen = serverGen
        TsServer.stopCurrent()
        val material = PairingMaterial.forSession(PinSettings.isEnabled(), PinSettings.getPin())
        val maxConn = uiState.value.maxConnection.toInt().coerceAtLeast(1)
        // 先别标成运行中。bind 失败时如果已经切到运行界面，回滚过程中的异常会把进程打死。
        update(null, null, null, false, null, 0, "", "", "")
        val server = TsServer(port, maxConn, material, { count ->
            if (gen == serverGen) {
                viewModel.update(null, null, null, null, null, count)
                tsviewModel.update(null, null, count > 0, null, null, null, null)
            }
        }, { text ->
            if (gen == serverGen) {
                tsviewModel.update(null, null, null, null, null, text, null)
            }
        }, { err ->
            if (gen == serverGen) {
                pinHandler.removeCallbacks(pinTick)
                LanAuthGate.clearPending(true)
                viewModel.update(null, null, null, false, null, 0, "", "", err ?: "")
                tsviewModel.update(null, null, false, null, null, null, -1)
                KeepAlive.sessionActive = false
                KeepAlive.sessionPort = 0
            }
        }, {
            if (gen == serverGen) {
                pinRotateAt = 0L
                viewModel.update(null, null, null, true, null, 0, material.pin, material.pskB64, "")
                KeepAlive.sessionPort = port
                KeepAlive.sessionActive = true
                pinHandler.removeCallbacks(pinTick)
                pinHandler.post(pinTick)
            }
        })
        TsServer.setFileIoCurrent(FileTransfer.callback)
        val worker = Thread(server, "ts-server")
        // 监听线程上没接住的异常不能交给系统默认处理，否则整个进程会被杀掉。
        worker.setUncaughtExceptionHandler { _, e ->
            e.printStackTrace()
            if (gen == serverGen) {
                pinHandler.removeCallbacks(pinTick)
                viewModel.update(null, null, null, false, null, 0, "", "", "服务启动失败")
                tsviewModel.update(null, null, false, null, null, null, -1)
                KeepAlive.sessionActive = false
                KeepAlive.sessionPort = 0
            }
        }
        worker.start()
        return stoppedWeb
    }

    fun stopServer(tsviewModel: TextsendViewModel, viewModel: ServerFragmentViewModel) {
        serverGen++
        pinHandler.removeCallbacks(pinTick)
        pinRotateAt = 0L
        LanAuthGate.clearPending(true)
        TsServer.stopCurrent()
        viewModel.update(null, null, null, false, null, 0, "", "", "")
        tsviewModel.update(null, null, false, null, null, null, -1)
        KeepAlive.sessionActive = false
        KeepAlive.sessionPort = 0
    }

    override fun onCleared() {
        pinHandler.removeCallbacks(pinTick)
        super.onCleared()
    }

    /** 只换 PIN。长密钥和扫码链接不动，已连接的客户端不断开。 */
    private fun tickPinRotate() {
        WebHost.maybeRotateShortCode()
        if (!PinSettings.isRotateEnabled()) {
            pinRotateAt = 0L
            if (uiState.value.pinRemainSec != -1L) {
                update(null, null, null, null, null, null, null, null, null, -1L)
            }
            return
        }
        val now = System.currentTimeMillis()
        if (pinRotateAt == 0L) {
            pinRotateAt = now
        }
        val period = PinSettings.getRotateSec() * 1000L
        val current = TsServer.currentMaterial()
        if (current != null && now - pinRotateAt >= period) {
            val next = current.withRotatedPin()
            TsServer.setMaterialCurrent(next)
            pinRotateAt = now
            val left = PinSettings.getRotateSec().toLong()
            update(null, null, null, null, null, null, next.pin, null, null, left)
            return
        }
        val left = ((pinRotateAt + period - now + 999) / 1000L).coerceAtLeast(0)
        if (left != uiState.value.pinRemainSec) {
            update(null, null, null, null, null, null, null, null, null, left)
        }
    }
}
