package com.arn.scrobble.api.musicmark

import com.arn.scrobble.utils.PlatformStuff
import java.security.MessageDigest

/**
 * 为上传至 MusicMark 的听歌记录构造曲目级稳定 `external_id`。
 *
 * 格式固定为：
 * `pano:<os>:<player>:<trackHash16>`
 *
 * 设计约束：
 * 1. **曲目级稳定、不含时间戳**：同一首曲目在同一平台与同一播放器下始终生成完全一致的 ID；
 *    MusicMark 服务端的去重键仅使用 `[title, artist, album, Math.floor(started_at)]`，
 *    因此同一曲目在不同时间重复播放不会因 `external_id` 相同而被误去重。
 * 2. **可区分平台与播放器**：通过 `<os>`（如 `windows`、`android`）与规范化后的 `<player>` 短名
 *    （如 `qqmusic`、`musiver`、`zunemusic`）在统计侧识别播放来源。
 * 3. **主机单测隔离**：不触碰 `Stuff` 全局对象，避免无 Android Context 的宿主单元测试触发初始化异常。
 */
internal object MusicMarkExternalId {
    const val PREFIX = "pano"

    const val PLATFORM_ANDROID = "android"
    const val PLATFORM_ANDROID_TV = "android_tv"
    const val PLATFORM_WINDOWS = "windows"
    const val PLATFORM_LINUX = "linux"
    const val PLATFORM_MACOS = "macos"
    const val PLATFORM_DESKTOP = "desktop"

    const val PLAYER_UNKNOWN = "unknown"

    private const val MAX_PLAYER_LENGTH = 48
    private const val HASH_HEX_LENGTH = 16
    private const val HEX_CHARS = "0123456789abcdef"

    /** 将 `:`、空白、路径符等不适合出现在冒号分段 ID 中的字符替换为下划线。 */
    private val INVALID_PLAYER_CHAR_REGEX = Regex("[^a-z0-9._-]+")
    private val MULTI_UNDERSCORE_REGEX = Regex("_+")

    /**
     * 常见播放器的原始 `appId`（Android 包名 / Windows EXE 名 / UWP AUMID / Linux 桌面标识）
     * 到统一短英文名的轻量映射表（key 全小写）。
     */
    private val PLAYER_ALIASES: Map<String, String> = mapOf(
        // QQ 音乐
        "com.tencent.qqmusic" to "qqmusic",
        "qqmusic.exe" to "qqmusic",
        // 网易云音乐
        "com.netease.cloudmusic" to "netease",
        "cloudmusic.exe" to "netease",
        // 酷狗音乐
        "com.kugou.android" to "kugou",
        "kugou.exe" to "kugou",
        // 酷我音乐
        "cn.kuwo.player" to "kuwo",
        "kwmusic.exe" to "kuwo",
        // 汽水音乐
        "com.luna.music" to "soda",
        // 华为音乐
        "com.android.mediacenter" to "huaweimusic",
        // 椒盐音乐 (Salt Player)
        "com.salt.music" to "salt",
        // 音流 (Musiver)
        "zhengbo.2255273edb8a_9sbccy0fnkf5r!musiver" to "musiver",
        // Windows 媒体播放器 (ZuneMusic / Media Player)
        "microsoft.zunemusic_8wekyb3d8bbwe!microsoft.zunemusic" to "zunemusic",
        // Spotify
        "com.spotify.music" to "spotify",
        "spotify.exe" to "spotify",
        "spotifyab.spotifymusic_zpdnekdrzrea0!spotify" to "spotify",
        // Apple Music
        "com.apple.android.music" to "applemusic",
        "com.apple.android.music.classical" to "applemusic",
        "applemusic.exe" to "applemusic",
        "appleinc.applemusicwin_nzyj5cx40ttqa!app" to "applemusic",
        // YouTube Music
        "com.google.android.apps.youtube.music" to "ytmusic",
        // Deezer
        "deezer.android.app" to "deezer",
        "deezer.android.tv" to "deezer",
        "com.deezer.deezer-desktop" to "deezer",
        "deezer.exe" to "deezer",
        "deezer.62021768415af_q7m17pa7q8kj0!deezer.music" to "deezer",
        // Tidal
        "com.aspiro.tidal" to "tidal",
        "tidal.exe" to "tidal",
        "com.squirrel.tidal.tidal" to "tidal",
        "wimpmusic.27241e05630ea_kn85bz84x7te4!tidal" to "tidal",
        // 其他常见本地与媒体库播放器
        "app.symfonik.music.player" to "symfonium",
        "tv.plex.labs.plexamp" to "plexamp",
        "com.soundcloud.android" to "soundcloud",
        "com.maxmpz.audioplayer" to "poweramp",
        "foobar2000.exe" to "foobar2000",
        "musicbee.exe" to "musicbee",
        "aimp.exe" to "aimp",
        "vlc.exe" to "vlc",
        "lx-music-desktop.exe" to "lxmusic",
        "cn.toside.music.mobile" to "lxmusic",
    )

    /**
     * 检测当前运行环境对应的平台分段名称。
     * 通过 `runCatching` 隔离 `PlatformStuff` 访问，确保主机端单元测试缺少 Context 时安全降级。
     */
    fun defaultPlatform(): String {
        val isDesktop = runCatching { PlatformStuff.isDesktop }.getOrDefault(false)
        val isTv = runCatching { PlatformStuff.isTv }.getOrDefault(false)
        return when {
            isTv -> PLATFORM_ANDROID_TV
            isDesktop -> {
                val osName = System.getProperty("os.name").orEmpty().lowercase()
                when {
                    osName.contains("win") -> PLATFORM_WINDOWS
                    osName.contains("mac") || osName.contains("darwin") -> PLATFORM_MACOS
                    osName.contains("nux") || osName.contains("nix") -> PLATFORM_LINUX
                    else -> PLATFORM_DESKTOP
                }
            }
            else -> PLATFORM_ANDROID
        }
    }

    /**
     * 将播放器原始 `appId` 归类为统一短英文名；未命中映射表时清洗原值作为回退。
     */
    fun normalizePlayerId(rawAppId: String?): String {
        val trimmed = rawAppId?.trim().orEmpty()
        if (trimmed.isEmpty()) return PLAYER_UNKNOWN

        val lower = trimmed.lowercase()
        PLAYER_ALIASES[lower]?.let { return it }

        val sanitized = lower
            .replace(INVALID_PLAYER_CHAR_REGEX, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('_', '.', '-')
            .take(MAX_PLAYER_LENGTH)
            .trimEnd('_', '.', '-')

        return sanitized.ifEmpty { PLAYER_UNKNOWN }
    }

    /**
     * 规范化并清洗外部传入的平台分段名，避免出现冒号或空白破坏分段结构。
     */
    fun normalizePlatform(rawPlatform: String?): String {
        val cleaned = rawPlatform
            ?.trim()
            ?.lowercase()
            ?.replace(INVALID_PLAYER_CHAR_REGEX, "_")
            ?.replace(MULTI_UNDERSCORE_REGEX, "_")
            ?.trim('_', '.', '-')
            ?.take(24)
            ?.trimEnd('_', '.', '-')
            .orEmpty()
        return cleaned.ifEmpty { defaultPlatform() }
    }

    /**
     * 基于曲目标题、艺人、专辑（全小写去首尾空白，使用长度前缀 `len:text|` 严格分隔防任何字符导致的字段边界碰撞）
     * 计算 16 位小写十六进制 SHA-256 摘要前缀。
     */
    fun trackHash16(
        title: String,
        artist: String?,
        album: String?,
    ): String {
        val cleanTitle = title.trim().lowercase()
        val cleanArtist = artist?.trim()?.lowercase().orEmpty()
        val cleanAlbum = album?.trim()?.lowercase().orEmpty()
        val canonical = "${cleanTitle.length}:$cleanTitle|${cleanArtist.length}:$cleanArtist|${cleanAlbum.length}:$cleanAlbum"

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))

        // 取前 8 字节转 16 位小写 hex，兼顾可读性、碰撞抗性与 ID 紧凑度
        return buildString(HASH_HEX_LENGTH) {
            for (i in 0 until HASH_HEX_LENGTH / 2) {
                val byte = digest[i].toInt() and 0xff
                append(HEX_CHARS[byte ushr 4])
                append(HEX_CHARS[byte and 0x0f])
            }
        }
    }

    /**
     * 构造曲目级稳定 `external_id`；若曲目标题为空白则返回 `null`。
     */
    fun build(
        title: String,
        artist: String? = null,
        album: String? = null,
        appId: String? = null,
        platform: String = defaultPlatform(),
    ): String? {
        if (title.isBlank()) return null
        val normalizedPlatform = normalizePlatform(platform)
        val normalizedPlayer = normalizePlayerId(appId)
        val hash16 = trackHash16(title = title, artist = artist, album = album)
        return "$PREFIX:$normalizedPlatform:$normalizedPlayer:$hash16"
    }
}
