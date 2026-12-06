package cn.rmshadows.textsend

import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * 兼容模式网页短码：8 位数字，和 App PIN / ts:// 无关。
 * 错码过多写入网页黑名单。
 */
object WebShortCode {
    const val LENGTH = 8
    private const val FAIL_MAX = 8
    private const val FAIL_WINDOW_MS = 60_000L
    private val fails = ConcurrentHashMap<String, FailBucket>()

    fun newCode(rng: SecureRandom): String {
        val c = CharArray(LENGTH)
        for (i in 0 until LENGTH) {
            c[i] = ('0'.code + rng.nextInt(10)).toChar()
        }
        return String(c)
    }

    fun looksCode(raw: String?): Boolean {
        if (raw == null || raw.length != LENGTH) {
            return false
        }
        return raw.all { it in '0'..'9' }
    }

    fun clearFails(host: String?) {
        val h = SendPrefs.normalizeHost(host)
        if (h.isNotEmpty()) {
            fails.remove(h)
        }
    }

    /** 记一次错码。达到上限则拉黑并返回 true（调用方回 403）。 */
    fun noteFailAndMaybeBlacklist(host: String?): Boolean {
        val h = SendPrefs.normalizeHost(host)
        if (h.isEmpty()) {
            return false
        }
        val now = System.currentTimeMillis()
        sweep(now)
        val bucket = fails.compute(h) { _, old ->
            if (old == null || now - old.windowStart >= FAIL_WINDOW_MS) {
                FailBucket(now, 1)
            } else {
                old.count++
                old
            }
        } ?: return false
        if (bucket.count < FAIL_MAX) {
            return false
        }
        fails.remove(h)
        SendPrefs.addWebBlacklist(h)
        return true
    }

    private fun sweep(now: Long) {
        if (fails.size < 64) {
            return
        }
        val it = fails.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.windowStart >= FAIL_WINDOW_MS) {
                it.remove()
            }
        }
    }

    private class FailBucket(val windowStart: Long, var count: Int)
}
