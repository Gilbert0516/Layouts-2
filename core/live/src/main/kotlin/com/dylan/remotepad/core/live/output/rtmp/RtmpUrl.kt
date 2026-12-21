package com.dylan.remotepad.core.live.output.rtmp

/**
 * 解析過的 ingest 位址（docs/28 §7.6）。`StreamEndpoint.url` 不含金鑰，所以斜線後面整段都是 app。
 *
 * 各家寫法差很多，這裡全部接受：
 * - Twitch `rtmp://live.twitch.tv/app`、YouTube `rtmp://a.rtmp.youtube.com/live2`
 * - Facebook `rtmps://live-api-s.facebook.com:443/rtmp/`（尾端斜線）
 * - 多層 app `rtmp://host/app/instance`、query 掛在 app 後面 `rtmp://host/app?token=x`
 *
 * 尾端斜線拿掉，跟 ffmpeg 拆 `rtmp://host/app/KEY` 的結果一致（app=`app`、tcUrl 不含斜線）；
 * Facebook、Kick 給的位址都帶尾端斜線，這兩家用 ffmpeg 推都是這樣拆的。
 *
 * [toString] 只印 host：app 的 query 可能帶 token。
 *
 * @param host 不含 IPv6 的方括號
 * @param tcUrl connect 指令的 tcUrl，也就是不含金鑰的那一段
 */
class RtmpUrl(
    val secure: Boolean,
    val host: String,
    val port: Int,
    val app: String,
    val tcUrl: String,
) {
    override fun toString(): String = "RtmpUrl(host=$host, port=$port, secure=$secure)"

    override fun equals(other: Any?): Boolean =
        other is RtmpUrl && secure == other.secure && host == other.host && port == other.port &&
            app == other.app && tcUrl == other.tcUrl

    override fun hashCode(): Int = tcUrl.hashCode()

    companion object {
        const val DEFAULT_PORT = 1935
        const val DEFAULT_TLS_PORT = 443

        /** 格式不對回 null（引擎回報 `PublishError.BAD_URL`）。 */
        fun parse(raw: String): RtmpUrl? {
            val s = raw.trim()
            val sep = s.indexOf("://")
            if (sep <= 0) return null
            val scheme = s.substring(0, sep).lowercase()
            val secure = when (scheme) {
                "rtmp" -> false
                "rtmps" -> true
                else -> return null
            }
            val rest = s.substring(sep + 3)
            val slash = rest.indexOf('/')
            // 沒有 app 的位址 RTMP 連不上（connect 一定要帶 app）
            if (slash <= 0) return null
            // user:pass@ 幾乎沒有平台用，但貼進來時不該把 host 解錯
            val authority = rest.substring(0, slash).substringAfterLast('@')
            if (authority.isEmpty()) return null

            val host: String
            val portText: String?
            if (authority.startsWith("[")) {
                val end = authority.indexOf(']')
                if (end < 0) return null
                host = authority.substring(1, end)
                val after = authority.substring(end + 1)
                portText = when {
                    after.isEmpty() -> null
                    after.startsWith(":") -> after.substring(1)
                    else -> return null
                }
            } else {
                // 沒括號的 IPv6 分不出哪段是埠，直接當格式錯
                if (authority.count { it == ':' } > 1) return null
                val colon = authority.indexOf(':')
                if (colon >= 0) {
                    host = authority.substring(0, colon)
                    portText = authority.substring(colon + 1)
                } else {
                    host = authority
                    portText = null
                }
            }
            if (host.isEmpty() || host.any { it.isWhitespace() || it == '?' || it == '#' }) return null
            val port = if (portText == null) {
                if (secure) DEFAULT_TLS_PORT else DEFAULT_PORT
            } else {
                portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            }

            val app = rest.substring(slash + 1).trim('/')
            if (app.isEmpty() || app.any { it.isWhitespace() }) return null
            return RtmpUrl(secure, host, port, app, "$scheme://$authority/$app")
        }
    }
}
