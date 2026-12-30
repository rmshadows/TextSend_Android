package cn.rmshadows.textsend

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate

/**
 * 界面短句。中文和英文在 res/values/strings.xml 与 values-en，键以 L_ 开头。
 * 协议层仍用中文做判断，给用户看之前再换。
 */
object Lang {
    private var app: Context? = null

    fun bind(context: Context) {
        app = context.applicationContext
    }

    @JvmStatic
    fun s(id: Int, vararg args: Any?): String {
        val ctx = localized() ?: return ""
        return if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
    }

    /** 布局用的是界面上下文，能跟上语言。这里补上同一套语言，否则端口这类短句会停在中文。 */
    private fun localized(): Context? {
        val base = app ?: return null
        val tags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        if (tags.isEmpty()) return base
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList.forLanguageTags(tags))
        return base.createConfigurationContext(config)
    }

    /** 动态句子。对不上就原样返回。中文界面直接显示协议原文。 */
    @JvmStatic
    fun user(raw: String?): String {
        if (raw.isNullOrEmpty() || !LocaleSettings.isEnglish()) {
            return raw ?: ""
        }
        EXACT[raw]?.let { return s(it) }
        return phrase(raw)
    }

    private fun phrase(raw: String): String {
        if (raw.startsWith("冷却中，") && raw.endsWith("秒内不再接收")) {
            val n = raw.removePrefix("冷却中，").removeSuffix("秒内不再接收")
            return s(R.string.L_fmt_cooldown, n)
        }
        if (raw.startsWith("对方暂时拒绝，约 ") && raw.contains(" 秒后可以再请求")) {
            val n = raw.removePrefix("对方暂时拒绝，约 ").substringBefore(" 秒")
            return s(R.string.L_fmt_deny_wait, n)
        }
        if (raw.startsWith("端口 ") && raw.endsWith(" 无效")) {
            return s(R.string.L_fmt_port_bad, raw.removePrefix("端口 ").removeSuffix(" 无效"))
        }
        if (raw.startsWith("没有权限监听端口 ")) {
            return s(R.string.L_fmt_port_perm, raw.removePrefix("没有权限监听端口 "))
        }
        if (raw.startsWith("端口 ") && raw.endsWith(" 已被占用")) {
            return s(R.string.L_fmt_port_busy, raw.removePrefix("端口 ").removeSuffix(" 已被占用"))
        }
        if (raw.startsWith("探测端口 ") && raw.endsWith(" 已被占用")) {
            return s(R.string.L_fmt_disco_busy, raw.removePrefix("探测端口 ").removeSuffix(" 已被占用"))
        }
        if (raw.startsWith("探测端口 ") && raw.endsWith(" 打不开")) {
            return s(R.string.L_fmt_disco_open, raw.removePrefix("探测端口 ").removeSuffix(" 打不开"))
        }
        if (raw.startsWith("接收失败 ")) {
            val rest = raw.removePrefix("接收失败 ")
            val i = rest.indexOf(": ")
            if (i > 0) {
                return s(R.string.L_fmt_recv_fail, rest.substring(0, i), user(rest.substring(i + 2)))
            }
        }
        if (raw.startsWith("发送失败: ")) {
            return s(R.string.L_fmt_send_fail, user(raw.removePrefix("发送失败: ")))
        }
        if (raw.startsWith("连接失败: ")) {
            return s(R.string.L_fmt_conn_fail, user(raw.removePrefix("连接失败: ")))
        }
        if (raw.startsWith("对端拒绝: ")) {
            return s(R.string.L_fmt_peer_refuse, raw.removePrefix("对端拒绝: "))
        }
        if (raw.startsWith("对端校验失败: ")) {
            return s(R.string.L_fmt_peer_check, raw.removePrefix("对端校验失败: "))
        }
        if (raw.startsWith("未接受文件: ")) {
            return s(R.string.L_fmt_file_reject, raw.removePrefix("未接受文件: "))
        }
        if (raw.startsWith("已保存 ")) {
            return s(R.string.L_fmt_saved, raw.removePrefix("已保存 "))
        }
        if (raw.startsWith("已拉黑并踢下线 ")) {
            return s(R.string.L_fmt_blocked, raw.removePrefix("已拉黑并踢下线 "))
        }
        if (raw.startsWith("已发给 ") && raw.contains(" 端：")) {
            val n = raw.removePrefix("已发给 ").substringBefore(" 端：")
            val name = raw.substringAfter(" 端：")
            return s(R.string.L_fmt_sent_n, n, name)
        }
        if (raw.startsWith("已加入待发（+")) {
            val name = raw.removePrefix("已加入待发（+").substringBefore("）")
            return s(R.string.L_fmt_queue_add, name)
        }
        if (raw.startsWith("已加入文件夹 ") && raw.contains("（") && raw.endsWith("个文件），点发送才传")) {
            val body = raw.removePrefix("已加入文件夹 ").removeSuffix("，点发送才传")
            return s(R.string.L_fmt_folder_send, body.substringBefore("（"), body.substringAfter("（").substringBefore(" 个文件"))
        }
        if (raw.startsWith("已加入文件夹 ") && raw.contains("连上后到消息页点发送")) {
            val name = raw.removePrefix("已加入文件夹 ").substringBefore("（")
            val count = raw.substringAfter("（").substringBefore(" 个文件")
            return s(R.string.L_fmt_folder_later, name, count)
        }
        if (raw.startsWith("待发最多 ") && raw.endsWith(" 个")) {
            return s(R.string.L_fmt_queue_max, raw.removePrefix("待发最多 ").removeSuffix(" 个"))
        }
        if (raw.startsWith("最多选 ") && raw.endsWith(" 个")) {
            return s(R.string.L_fmt_pick_max, raw.removePrefix("最多选 ").removeSuffix(" 个"))
        }
        if (raw.startsWith("正在请求授权 ")) {
            return s(R.string.L_fmt_asking, raw.removePrefix("正在请求授权 ").removeSuffix("…"))
        }
        if (raw.startsWith("已获授权，正在连接 ")) {
            return s(R.string.L_fmt_allowed, raw.removePrefix("已获授权，正在连接 "))
        }
        if (raw.startsWith("网页发来图片 ")) {
            return s(R.string.L_fmt_web_pic, raw.removePrefix("网页发来图片 ").removeSuffix("，已存到下载/TextSend"))
        }
        if (raw.startsWith("网页发来文件 ")) {
            return s(R.string.L_fmt_web_file, raw.removePrefix("网页发来文件 ").removeSuffix("，已存到下载/TextSend"))
        }
        return raw
    }

    private val EXACT = mapOf(
        "端口无效（1–65535）" to R.string.L_port_must_be_1_65535,
        "端口不对" to R.string.L_bad_port,
        "端口需在 1–65535" to R.string.L_port_must_be_1_65535_2,
        "这一档还没接上" to R.string.L_this_mode_is_not_ready,
        "启动失败" to R.string.L_could_not_start,
        "服务启动失败" to R.string.L_could_not_start_the_service,
        "监听中断" to R.string.L_listening_stopped,
        "已取消" to R.string.L_cancelled,
        "对面已取消" to R.string.L_the_other_side_cancelled,
        "对端取消" to R.string.L_the_other_side_cancelled_2,
        "连接断开" to R.string.L_connection_dropped,
        "分片异常" to R.string.L_bad_chunk,
        "超出声明大小" to R.string.L_larger_than_declared,
        "失败" to R.string.L_failed,
        "传输中断，可续传" to R.string.L_transfer_stopped_it_can_resume,
        "电脑未确认接收，请重试；反复失败请重启手机后再连" to R.string.L_the_computer_did_not_accept_try_agai,
        "电脑未确认接收" to R.string.L_the_computer_did_not_accept,
        "续传偏移无效" to R.string.L_bad_resume_offset,
        "续传跳过失败" to R.string.L_could_not_skip_to_the_resume_point,
        "不是文件" to R.string.L_not_a_file,
        "对端不支持文件传输" to R.string.L_the_other_side_cannot_receive_files,
        "对端还不支持文件传输" to R.string.L_the_other_side_cannot_receive_files_,
        "文件过大" to R.string.L_file_is_too_large,
        "文件超过 20GB" to R.string.L_file_is_over_20gb,
        "非法路径" to R.string.L_bad_path,
        "大小不符" to R.string.L_size_does_not_match,
        "网页待收已满" to R.string.L_the_web_inbox_is_full,
        "无法读取文件" to R.string.L_cannot_read_the_file,
        "兼容模式会话已过期" to R.string.L_web_session_expired,
        "兼容模式未开" to R.string.L_web_mode_is_off,
        "服务未运行" to R.string.L_service_is_not_running,
        "没有已连接的客户端" to R.string.L_no_connected_client,
        "尚未握手或已断开" to R.string.L_not_connected,
        "文字超过 64KB" to R.string.L_text_is_over_64kb,
        "对面无法保存这个文件（路径无效或已取消）" to R.string.L_the_other_side_cannot_save_this_file,
        "跳转页地址无效" to R.string.L_bounce_page_address_is_invalid,
        "请填写跳转页地址" to R.string.L_enter_a_bounce_page_address,
        "基址不要自带参数或 #" to R.string.L_the_address_cannot_include_or,
        "间隔最低 1 分钟，不足 1 分钟请改用秒" to R.string.L_minimum_is_1_minute_use_seconds_for_,
        "间隔最高 30 分钟" to R.string.L_maximum_is_30_minutes,
        "间隔最低 10 秒" to R.string.L_minimum_is_10_seconds,
        "间隔最高 30 分钟（1800 秒）" to R.string.L_maximum_is_30_minutes_1800_seconds,
        "间隔须为 10–1800 秒" to R.string.L_interval_must_be_10_1800_seconds,
        "请先填写整数" to R.string.L_enter_a_whole_number_first,
        "请填写更换间隔" to R.string.L_enter_the_interval,
        "请填写短码更换间隔" to R.string.L_enter_the_short_code_interval,
        "换成分钟须是整分，或先改成 1–30" to R.string.L_minutes_must_be_a_whole_number_of_mi,
        "请先改成 1–30 再换成分钟" to R.string.L_change_it_to_1_30_before_switching_t,
        "分钟须为 1–30 的整数" to R.string.L_minutes_must_be_a_whole_number_from_,
        "对方拒绝了这次授权。冷却结束后可以再请求，没有拉黑" to R.string.L_access_was_denied_you_can_ask_again_,
        "对方拒绝了授权" to R.string.L_access_was_denied,
        "对方拒绝了这次授权，可以再请求" to R.string.L_access_was_denied_you_can_ask_again,
        "已取消授权申请" to R.string.L_access_request_cancelled,
        "请先打开局域网探测" to R.string.L_turn_on_lan_discovery_in_settings_fi,
        "授权失败" to R.string.L_access_request_failed,
        "等待服务端允许超时" to R.string.L_timed_out_waiting_for_allow,
        "未知设备" to R.string.L_unknown_device,
        "剪贴板不是 ts:// 连接串" to R.string.L_clipboard_is_not_a_ts_link,
        "请扫描新版 ts:// 二维码" to R.string.L_scan_a_current_ts_code,
        "请填 PIN 或长密钥，或粘贴 / 扫描 ts://" to R.string.L_enter_a_pin_or_long_key_or_paste_sca,
        "连接串无效" to R.string.L_bad_link,
        "握手超时：请开飞行模式后再开 Wi‑Fi，或关掉「网络加速 / 智能双通道」" to R.string.L_handshake_timed_out_toggle_airplane_,
        "握手失败，请确认 PIN 或密钥" to R.string.L_handshake_failed_check_the_pin_or_ke,
        "连接被断开，请重试" to R.string.L_connection_dropped_try_again,
        "连不上（超时），请确认 IP 和端口" to R.string.L_timed_out_check_the_ip_and_port,
        "连不上，请确认电脑已启动且同一网段" to R.string.L_cannot_connect_check_that_the_comput,
        "IP 无效" to R.string.L_bad_ip,
        "剪贴板是空的" to R.string.L_clipboard_is_empty,
        "已填入 IP / 端口 / 密钥，请确认 IP 后点连接" to R.string.L_filled_in_check_the_ip_then_tap_conn,
        "已从连接串填入，请确认 IP 后点连接" to R.string.L_filled_from_the_link_check_the_ip_th,
        "正在探测…" to R.string.L_looking,
        "正在请求授权…再点正在等的那一台可取消" to R.string.L_asking_for_access_tap_that_device_ag,
        "已连接或正在连接" to R.string.L_already_connected_or_connecting,
        "请先选择局域网 IP" to R.string.L_choose_a_lan_ip_first,
        "已复制 PIN 连接串" to R.string.L_pin_link_copied,
        "已复制 PIN" to R.string.L_pin_copied,
        "已复制密钥连接串" to R.string.L_key_link_copied,
        "已复制链接" to R.string.L_link_copied,
        "已复制根证书路径" to R.string.L_root_certificate_path_copied,
        "先启动，再复制链接" to R.string.L_start_first_then_copy_the_link,
        "先启动，再打开链接" to R.string.L_start_first_then_open_the_link,
        "先用 C 档启动" to R.string.L_start_mode_c_first,
        "还没有根证书" to R.string.L_no_root_certificate_yet,
        "打不开浏览器" to R.string.L_cannot_open_a_browser,
        "没有通知权限，保活通知出不来" to R.string.L_no_notification_permission_so_the_ke,
        "打不开系统通知设置" to R.string.L_cannot_open_notification_settings,
        "发送中不能清除缓存" to R.string.L_cannot_clear_the_cache_while_sending,
        "没有读取音频的权限，分享的录音加不进来" to R.string.L_no_audio_permission_so_the_shared_re,
        "正在加入待发…" to R.string.L_adding_to_the_queue,
        "无法读取分享的文件夹" to R.string.L_cannot_read_the_shared_folder,
        "无法读取分享的文件" to R.string.L_cannot_read_the_shared_file,
        "需要相册权限才能多选图片" to R.string.L_photo_permission_is_needed_to_pick_s,
        "发送中不能清空" to R.string.L_cannot_clear_while_sending,
        "已清空待发列表" to R.string.L_queue_cleared,
        "正在发送文件" to R.string.L_sending_a_file,
        "正在扫描文件夹…" to R.string.L_scanning_the_folder,
        "文件夹是空的或无法读取" to R.string.L_the_folder_is_empty_or_cannot_be_rea,
        "无法读取所选文件" to R.string.L_cannot_read_the_selected_file,
        "发送中不能移除" to R.string.L_cannot_remove_while_sending,
        "取消中" to R.string.L_cancelling,
        "正在停止…" to R.string.L_stopping,
        "相册是空的或没有读取权限" to R.string.L_the_album_is_empty_or_cannot_be_read,
        "存不到下载/TextSend" to R.string.L_cannot_save_to_downloads_textsend,
        "网页发来文字，已放进剪贴板" to R.string.L_text_from_the_web_page_is_on_the_cli,
        "请输入有效的IPv4或者IPv6地址(需要中括号)" to R.string.L_enter_a_valid_ipv4_address_or_an_ipv,
        "已放进输入框" to R.string.L_share_text_in_box,
        "已放进输入框，连上后到消息页发送" to R.string.L_share_text_in_box_later,
        "电池优化" to R.string.L_battery_opt_title,
        "把 TextSend 设为不限制，后台更不容易被系统掐掉。厂商系统仍可能杀后台。" to R.string.L_battery_opt_message,
        "去设置" to R.string.L_go_settings,
        "稍后" to R.string.L_later,
        "连接断开，正在重连" to R.string.L_link_dropped_reconnecting,
        "已重新连上" to R.string.L_reconnected,
    )
}
