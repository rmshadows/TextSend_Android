package cn.rmshadows.textsend

/** 系统分享进来的文字，等消息页输入框接住。 */
object ShareInbox {
    @Volatile
    private var pending: String? = null

    @Volatile
    var onOffer: (() -> Unit)? = null

    fun offer(text: String) {
        val t = text.trim()
        if (t.isEmpty()) {
            return
        }
        pending = t
        onOffer?.invoke()
    }

    fun take(): String? {
        val t = pending
        pending = null
        return t
    }
}
