package cn.rmshadows.textsend

import java.net.URI
import java.net.URLEncoder

/**
 * 可选：兼容模式二维码先打开自建 https 跳转页，再进局域网。
 * 默认关。只包私网地址；基址无效时返回 null，让界面去提示。
 */
object WebBounce {
    fun forQr(lanPageUrl: String?): String? {
        if (lanPageUrl.isNullOrBlank()) {
            return lanPageUrl
        }
        if (!SendPrefs.isWebBounceEnabled()) {
            return lanPageUrl
        }
        val base = expandBase(SendPrefs.getWebBounceBase())
        if (base.isNullOrEmpty()) {
            return null
        }
        if (!isPrivateUrl(lanPageUrl)) {
            return lanPageUrl
        }
        return wrap(base, lanPageUrl)
    }

    /**
     * 补全跳转基址。空串返回 ""；写不出来返回 null。
     * 没写协议默认 https，写了 http:// 才用 http。没写路径默认 /r.html，写了路径就保持。
     */
    fun expandBase(raw: String?): String? {
        if (raw == null) {
            return ""
        }
        var s = raw.trim()
        while (s.endsWith("?") || s.endsWith("&") || s.endsWith("#")) {
            s = s.substring(0, s.length - 1).trim()
        }
        if (s.isEmpty()) {
            return ""
        }
        if (s.contains('?') || s.contains('#')) {
            return null
        }
        val withScheme = if (hasHttpScheme(s)) s else "https://$s"
        val uri = try {
            URI(withScheme)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") {
            return null
        }
        val host = uri.host
        if (host.isNullOrBlank()) {
            return null
        }
        val path = uri.rawPath
        val page = if (path.isNullOrEmpty() || path == "/") "/r.html" else path
        val shown = if (host.contains(':')) "[$host]" else host
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "$scheme://$shown$port$page"
    }

    /** 基址不合法时返回原因；合法返回 null。 */
    fun validateBase(base: String?): String? {
        if (base.isNullOrBlank()) {
            return "请填写跳转页地址"
        }
        val expanded = expandBase(base)
        if (expanded.isNullOrEmpty()) {
            if (base.contains('?') || base.contains('#')) {
                return "基址不要自带参数或 #"
            }
            return "跳转页地址无效"
        }
        return null
    }

    private fun hasHttpScheme(s: String): Boolean {
        val i = s.indexOf("://")
        if (i <= 0 || i > 8) {
            return false
        }
        val scheme = s.substring(0, i)
        return scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)
    }

    fun wrap(base: String, target: String): String {
        var b = base.trim()
        while (b.endsWith("?") || b.endsWith("&") || b.endsWith("#")) {
            b = b.substring(0, b.length - 1).trim()
        }
        return b + "?u=" + URLEncoder.encode(target, "UTF-8")
    }

    /** 只允许把私网链接包进跳转页。公网地址保持原链接。 */
    private fun isPrivateUrl(url: String): Boolean {
        val host = try {
            URI(url).host
        } catch (_: Exception) {
            return false
        } ?: return false
        val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) {
            return true
        }
        val parts = h.split(".")
        if (parts.size != 4) {
            return false
        }
        val n = parts.map { it.toIntOrNull() ?: return false }
        if (n.any { it !in 0..255 }) {
            return false
        }
        if (n[0] == 10 || n[0] == 127) {
            return true
        }
        if (n[0] == 192 && n[1] == 168) {
            return true
        }
        if (n[0] == 172 && n[1] in 16..31) {
            return true
        }
        return n[0] == 169 && n[1] == 254
    }
}
