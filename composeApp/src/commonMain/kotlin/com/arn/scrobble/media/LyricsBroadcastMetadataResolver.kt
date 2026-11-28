package com.arn.scrobble.media

import kotlin.math.abs

/**
 * 传入歌词广播还原器的原始媒体元数据快照（纯值对象，不依赖 Android Framework）。
 */
data class RawTrackMetadata(
    val appId: String,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
)

/**
 * 与媒体会话关联的 MediaStyle 通知快照。
 *
 * 在开启灵动岛/流体云/蓝牙歌词时，播放器的 `MediaSession` 会被实时歌词覆盖，
 * 但同一播放器自己发布的 `MediaStyle` 通知仍保留未污染的 `android.title` 与 `android.text`。
 */
data class MediaNotificationHint(
    val title: String,
    val text: String = "",
)

/**
 * 歌词广播还原结果。
 */
data class ResolvedTrackMetadata(
    val title: String,
    val artist: String,
    val isLyricBroadcast: Boolean,
)

/**
 * Android 端“外发歌词广播”元数据还原与会话状态解析器（每个媒体会话独立持有一个实例）。
 *
 * 解决的问题：
 * 部分国内播放器（例如 QQ 音乐在真我/OPPO ColorOS 等系统上向灵动岛/流体云或蓝牙广播歌词时）
 * 会在播放过程中不断把 `MediaMetadata.METADATA_KEY_TITLE` 改写为当前句歌词，
 * 同时将原始曲目以 `"<真实歌名>-<真实歌手>"` 拼接后写入 `METADATA_KEY_ARTIST`。
 * 如果不先还原，直接进入 `MediaListener.metadataChanged` 会导致：
 * 1. 歌词本身被当成歌名记录；
 * 2. 歌手本身带 `'-'` 时（如 `铁痕电台-MSR/Miaa`）无法靠简单字符串拆分还原；
 * 3. 每切换一句歌词都会改变 `PlayingTrackInfo.hash`，不断取消并重置 Scrobble 计时器。
 *
 * 注意：桌面端（Windows / Linux）不存在该问题，本解析器仅在 Android `SessListener` 调用。
 */
class LyricsBroadcastMetadataResolver {

    private data class LockedLyricTrack(
        val rawArtist: String,
        val album: String,
        val duration: Long,
        val resolvedTitle: String,
        val resolvedArtist: String,
    ) {
        fun matches(artist: String, album: String, duration: Long): Boolean {
            return rawArtist == artist &&
                albumsCompatible(this.album, album) &&
                durationsCompatible(this.duration, duration)
        }
    }

    private data class CleanAnchor(
        val title: String,
        val artist: String,
        val album: String,
        val duration: Long,
    ) {
        fun isCompatibleWith(album: String, duration: Long): Boolean {
            return albumsCompatible(this.album, album) &&
                durationsCompatible(this.duration, duration)
        }
    }

    private data class OscillationCandidate(
        val rawArtist: String,
        val album: String,
        val duration: Long,
        val lastSeenTitle: String,
        val distinctTitleCount: Int,
    )

    private var lockedTrack: LockedLyricTrack? = null
    private var cleanAnchor: CleanAnchor? = null
    private var oscillationCandidate: OscillationCandidate? = null

    /**
     * 对单次收到的媒体元数据进行外发歌词识别与还原。
     *
     * @param raw 经过基础平台字段整理后的原始曲目信息
     * @param notificationHint 同会话关联的 MediaStyle 通知（若尚未收到或已清除则为 `null`）
     */
    fun resolve(
        raw: RawTrackMetadata,
        notificationHint: MediaNotificationHint?,
    ): ResolvedTrackMetadata {
        val title = raw.title.trim()
        val artist = raw.artist.trim()
        val album = raw.album.trim()

        if (title.isEmpty() || artist.isEmpty()) {
            resetTransientState()
            return ResolvedTrackMetadata(title = title, artist = artist, isLyricBroadcast = false)
        }

        // 1. 命中同一曲目的歌词锁：即使副歌某句歌词恰好与歌名相同，也保持输出绝对稳定，防止 hash 抖动
        lockedTrack?.let { locked ->
            if (locked.matches(artist, album, raw.duration)) {
                return ResolvedTrackMetadata(
                    title = locked.resolvedTitle,
                    artist = locked.resolvedArtist,
                    isLyricBroadcast = true,
                )
            }
        }

        val knownLyricApp = isKnownLyricBroadcastApp(raw.appId)
        val notiTitle = notificationHint?.title?.trim().orEmpty()
        val notiText = notificationHint?.text?.trim().orEmpty()

        // 2. 最高优先级：使用 MediaStyle 通知中的真实歌名作为精确前缀锚点
        if (notiTitle.isNotEmpty()) {
            val extractedArtist = extractArtistAfterPrefix(artist, notiTitle)
            if (!extractedArtist.isNullOrEmpty()) {
                val confirmedLyricMode = when {
                    title != notiTitle && (knownLyricApp || matchesNotificationArtist(notiText, extractedArtist)) -> true
                    title == notiTitle && knownLyricApp && matchesNotificationArtist(notiText, extractedArtist) -> true
                    else -> false
                }

                if (confirmedLyricMode) {
                    lockTrack(artist, album, raw.duration, notiTitle, extractedArtist)
                    return ResolvedTrackMetadata(
                        title = notiTitle,
                        artist = extractedArtist,
                        isLyricBroadcast = true,
                    )
                }
            }
        }

        // 3. 次优先级：如果刚切歌/前奏曾收到过正常帧，用已记住的干净 (歌名, 歌手) 验证当前拼接格式
        cleanAnchor?.let { anchor ->
            if (anchor.isCompatibleWith(album, raw.duration)) {
                val expectedCombinedArtist = "${anchor.title}-${anchor.artist}"
                if (artist == expectedCombinedArtist) {
                    lockTrack(artist, album, raw.duration, anchor.title, anchor.artist)
                    return ResolvedTrackMetadata(
                        title = anchor.title,
                        artist = anchor.artist,
                        isLyricBroadcast = true,
                    )
                }
            }
        }

        // 4. 无通知且无前奏锚点时的降级方案（严格限定在已知外发歌词的国内播放器范围内，防止误伤欧美歌手名）
        if (knownLyricApp) {
            // 4a. 单曲或同名专辑场景（例如 Mine (Illenium Remix) / 一诺为家），album 即等于真实歌名
            if (album.isNotEmpty() && title != album) {
                val extractedFromAlbum = extractArtistAfterPrefix(artist, album)
                if (!extractedFromAlbum.isNullOrEmpty()) {
                    lockTrack(artist, album, raw.duration, album, extractedFromAlbum)
                    return ResolvedTrackMetadata(
                        title = album,
                        artist = extractedFromAlbum,
                        isLyricBroadcast = true,
                    )
                }
            }

            // 4b. 歌词振荡检测：同一 (rawArtist, album, duration) 下 title 连续发生至少 2 次跳变
            val prevCandidate = oscillationCandidate
            if (prevCandidate != null &&
                prevCandidate.rawArtist == artist &&
                albumsCompatible(prevCandidate.album, album) &&
                durationsCompatible(prevCandidate.duration, raw.duration)
            ) {
                if (prevCandidate.lastSeenTitle != title) {
                    val nextCount = prevCandidate.distinctTitleCount + 1
                    oscillationCandidate = prevCandidate.copy(
                        album = album.ifEmpty { prevCandidate.album },
                        duration = if (raw.duration > 0) raw.duration else prevCandidate.duration,
                        lastSeenTitle = title,
                        distinctTitleCount = nextCount,
                    )

                    if (nextCount >= 2) {
                        val fallbackSplit = splitArtistTitleFallback(artist)
                        if (fallbackSplit != null) {
                            val (parsedTitle, parsedArtist) = fallbackSplit
                            lockTrack(artist, album, raw.duration, parsedTitle, parsedArtist)
                            return ResolvedTrackMetadata(
                                title = parsedTitle,
                                artist = parsedArtist,
                                isLyricBroadcast = true,
                            )
                        }
                    }
                }
            } else {
                oscillationCandidate = OscillationCandidate(
                    rawArtist = artist,
                    album = album,
                    duration = raw.duration,
                    lastSeenTitle = title,
                    distinctTitleCount = 1,
                )
            }
        } else {
            oscillationCandidate = null
        }

        // 5. 未命中外发歌词态，作为普通曲目透传，并记录为潜在干净锚点（同时清除旧歌锁定）
        lockedTrack = null
        cleanAnchor = CleanAnchor(
            title = title,
            artist = artist,
            album = album,
            duration = raw.duration,
        )

        return ResolvedTrackMetadata(
            title = title,
            artist = artist,
            isLyricBroadcast = false,
        )
    }

    /**
     * 判断新到达的 MediaStyle 通知是否应当触发对当前曲目元数据的重评估。
     *
     * 用于处理切歌瞬间 `MediaMetadata` 先于通知到达几十毫秒的竞态。
     */
    fun shouldReevaluateWithNotification(
        raw: RawTrackMetadata,
        notificationHint: MediaNotificationHint,
    ): Boolean {
        val rawTitle = raw.title.trim()
        val rawArtist = raw.artist.trim()
        val notiTitle = notificationHint.title.trim()
        if (rawTitle.isEmpty() || rawArtist.isEmpty() || notiTitle.isEmpty()) return false

        val locked = lockedTrack
        if (locked != null && locked.matches(rawArtist, raw.album.trim(), raw.duration)) {
            return false
        }

        val extractedArtist = extractArtistAfterPrefix(rawArtist, notiTitle) ?: return false
        if (extractedArtist.isEmpty()) return false

        return rawTitle != notiTitle ||
            (isKnownLyricBroadcastApp(raw.appId) &&
                matchesNotificationArtist(notificationHint.text.trim(), extractedArtist))
    }

    fun reset() {
        resetTransientState()
    }

    private fun lockTrack(
        rawArtist: String,
        album: String,
        duration: Long,
        resolvedTitle: String,
        resolvedArtist: String,
    ) {
        lockedTrack = LockedLyricTrack(
            rawArtist = rawArtist,
            album = album,
            duration = duration,
            resolvedTitle = resolvedTitle,
            resolvedArtist = resolvedArtist,
        )
        oscillationCandidate = null
    }

    private fun resetTransientState() {
        lockedTrack = null
        cleanAnchor = null
        oscillationCandidate = null
    }

    companion object {
        private val KNOWN_LYRIC_BROADCAST_PREFIXES = arrayOf(
            "com.tencent.qqmusic",
            "com.netease.cloudmusic",
            "com.kugou.android",
            "cn.kuwo.player",
            "com.luna.music",
        )

        fun isKnownLyricBroadcastApp(appId: String): Boolean {
            val normalized = appId.trim().lowercase()
            return KNOWN_LYRIC_BROADCAST_PREFIXES.any { prefix ->
                normalized == prefix || normalized.startsWith("$prefix.")
            }
        }

        private fun extractArtistAfterPrefix(rawArtist: String, cleanTitle: String): String? {
            if (cleanTitle.isEmpty()) return null
            val prefix = "$cleanTitle-"
            if (!rawArtist.startsWith(prefix)) return null
            return rawArtist.substring(prefix.length).trim().takeIf { it.isNotEmpty() }
        }

        private fun matchesNotificationArtist(notiText: String, extractedArtist: String): Boolean {
            if (notiText.isEmpty() || extractedArtist.isEmpty()) return false
            return notiText == extractedArtist || notiText.startsWith("$extractedArtist - ")
        }

        /**
         * 无通知时的保守拆分策略：
         * 优先按第一个两侧均无空白字符的 `'-'` 拆分（匹配 `"歌名-歌手"`，可兼容歌名里自带 `" - "` 与歌手里自带 `'-'`），
         * 若不存在无空格连接符再退回到 `" - "`。
         */
        internal fun splitArtistTitleFallback(rawArtist: String): Pair<String, String>? {
            for (i in 1 until rawArtist.lastIndex) {
                if (rawArtist[i] == '-' &&
                    !rawArtist[i - 1].isWhitespace() &&
                    !rawArtist[i + 1].isWhitespace()
                ) {
                    val left = rawArtist.substring(0, i).trim()
                    val right = rawArtist.substring(i + 1).trim()
                    if (left.isNotEmpty() && right.isNotEmpty()) {
                        return left to right
                    }
                }
            }

            val spacedIdx = rawArtist.indexOf(" - ")
            if (spacedIdx > 0 && spacedIdx + 3 < rawArtist.length) {
                val left = rawArtist.substring(0, spacedIdx).trim()
                val right = rawArtist.substring(spacedIdx + 3).trim()
                if (left.isNotEmpty() && right.isNotEmpty()) {
                    return left to right
                }
            }

            return null
        }

        private fun albumsCompatible(a: String, b: String): Boolean {
            return a.isEmpty() || b.isEmpty() || a == b
        }

        private fun durationsCompatible(a: Long, b: Long): Boolean {
            return a <= 0L || b <= 0L || abs(a - b) <= 1000L
        }
    }
}
