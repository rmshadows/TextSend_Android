package cn.rmshadows.textsend

import java.util.concurrent.atomic.AtomicInteger

/** 客户端是否还想保持这条连接。掉线重连看这个，用户主动离开就清掉。 */
object ClientLink {
    private val gen = AtomicInteger()

    @Volatile
    var want: Boolean = false

    @Volatile
    var reconnecting: Boolean = false
        set(value) {
            if (field == value) {
                return
            }
            field = value
            KeepAlive.sync()
        }

    fun begin(): Int {
        want = true
        reconnecting = false
        return gen.incrementAndGet()
    }

    fun stop() {
        want = false
        reconnecting = false
        gen.incrementAndGet()
    }

    fun current(): Int = gen.get()
}
