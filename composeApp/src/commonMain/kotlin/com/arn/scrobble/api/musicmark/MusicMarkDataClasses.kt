package com.arn.scrobble.api.musicmark

import androidx.annotation.Keep
import com.arn.scrobble.utils.PlatformStuff
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 专用于 MusicMark 协议序列化的 JSON 配置。
 * 与 Stuff.myJson 字段规则保持一致（explicitNulls = false 以省略可选空字段），
 * 同时避免在无 Android Context 的宿主单元测试中触发 Stuff 全局初始化。
 */
internal val musicMarkJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

/**
 * 存储在 UserAccountSerializable.authKey 中的 MusicMark 认证与设备来源配置。
 *
 * MusicMark 服务端目前仅使用 HTTP Basic Auth 与可选 source 字段，将其整体序列化存入
 * authKey 可随多进程 MainPrefs 同步给后台 :bgScrobbler 进程，无需额外持久化文件。
 */
@Keep
@Serializable
data class MusicMarkAuthConfig(
    val username: String,
    val password: String,
    val source: String = DEFAULT_SOURCE,
) {
    /** 脱敏输出，避免日志意外打印明文密码。 */
    override fun toString(): String {
        return "MusicMarkAuthConfig(username='$username', password='***', source='$source')"
    }

    companion object {
        const val DEFAULT_SOURCE = "pano"
        const val DEFAULT_SOURCE_ANDROID = "pano-android"
        const val DEFAULT_SOURCE_TV = "pano-tv"
        const val DEFAULT_SOURCE_DESKTOP = "pano-desktop"

        /** 根据当前运行平台返回默认 source 标识；在无 Android Context 的宿主单测环境安全降级。 */
        fun defaultSource(): String {
            val isDesktop = PlatformStuff.isDesktop
            val isTv = runCatching { PlatformStuff.isTv }.getOrDefault(false)
            return when {
                isTv -> DEFAULT_SOURCE_TV
                isDesktop -> DEFAULT_SOURCE_DESKTOP
                else -> DEFAULT_SOURCE_ANDROID
            }
        }

        /** 规范化用户填写的 source；若为空白则回退至指定默认值。 */
        fun normalizedSourceOrDefault(
            rawSource: String?,
            fallback: String = DEFAULT_SOURCE,
        ): String = rawSource?.trim()?.takeIf { it.isNotEmpty() } ?: fallback

        /**
         * 将认证配置序列化为 JSON 字符串写入 UserAccountSerializable.authKey。
         * 显式传入编译期生成的序列化器，避免桌面端 GraalVM Native Image 反射查找失败。
         */
        fun encode(config: MusicMarkAuthConfig): String =
            musicMarkJson.encodeToString(serializer(), config)

        /**
         * 从 UserAccountSerializable.authKey 解码配置。
         * 同时兼容标准 JSON 格式与简写 "username:password" 测试凭据格式。
         */
        fun decode(rawAuthKey: String, fallbackUsername: String = ""): MusicMarkAuthConfig? {
            val trimmed = rawAuthKey.trim()
            if (trimmed.isEmpty()) return null

            val parsed = if (trimmed.startsWith("{")) {
                runCatching {
                    musicMarkJson.decodeFromString(serializer(), trimmed)
                }.getOrNull()
            } else {
                val sepIndex = trimmed.indexOf(':')
                if (sepIndex >= 0) {
                    MusicMarkAuthConfig(
                        username = trimmed.substring(0, sepIndex),
                        password = trimmed.substring(sepIndex + 1),
                        source = DEFAULT_SOURCE,
                    )
                } else {
                    null
                }
            } ?: return null

            val resolvedUser = parsed.username.trim().ifEmpty { fallbackUsername.trim() }
            if (resolvedUser.isEmpty() || parsed.password.isEmpty()) return null

            return MusicMarkAuthConfig(
                username = resolvedUser,
                password = parsed.password,
                source = normalizedSourceOrDefault(parsed.source),
            )
        }
    }
}

/** GET /api/ping 返回中的用户信息。 */
@Keep
@Serializable
data class MusicMarkUser(
    val id: Long? = null,
    val username: String,
)

/** GET /api/ping 响应体。 */
@Keep
@Serializable
data class MusicMarkPingResponse(
    val ok: Boolean = false,
    val user: MusicMarkUser? = null,
    val error: String? = null,
)

/**
 * POST /api/listens 与 POST /api/listens/batch 单条上报负载。
 *
 * 注意：部署版服务端 Zod 规则对 duration_sec 为 positive().optional()（不允许显式 null），
 * 因此 duration_sec 为 null 时依赖 Stuff.myJson(explicitNulls = false) 在 JSON 中省略该字段。
 */
@Keep
@Serializable
data class MusicMarkListenRequest(
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val source: String? = null,
    val started_at: Long,
    val duration_sec: Int? = null,
    val external_id: String? = null,
)

/** POST /api/listens/batch 请求体（服务端单批限制 1..50 条）。 */
@Keep
@Serializable
data class MusicMarkBatchRequest(
    val items: List<MusicMarkListenRequest>,
)

/** POST /api/listens 响应体。 */
@Keep
@Serializable
data class MusicMarkSingleListenResponse(
    val ok: Boolean = false,
    val id: Long? = null,
    val duplicate: Boolean? = null,
    val deleted: Boolean? = null,
    val error: String? = null,
)

/** POST /api/listens/batch 结果列表项（status: inserted / duplicate / deleted / invalid）。 */
@Keep
@Serializable
data class MusicMarkBatchResultItem(
    val index: Int = -1,
    val status: String,
    val id: Long? = null,
    val error: String? = null,
)

/** POST /api/listens/batch 响应体。 */
@Keep
@Serializable
data class MusicMarkBatchResponse(
    val ok: Boolean = false,
    val results: List<MusicMarkBatchResultItem> = emptyList(),
    val error: String? = null,
)

/** GET /api/listens 列表项。 */
@Keep
@Serializable
data class MusicMarkListenItem(
    val id: Long? = null,
    val user_id: Long? = null,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val source: String? = null,
    val started_at: Long,
    val duration_sec: Int? = null,
    val external_id: String? = null,
    val created_at: Long? = null,
)

/** GET /api/listens 分页响应体。 */
@Keep
@Serializable
data class MusicMarkListensResponse(
    val ok: Boolean = false,
    val page: Int = 1,
    val limit: Int = 50,
    val total: Int = 0,
    val items: List<MusicMarkListenItem> = emptyList(),
    val error: String? = null,
)

/** 通用错误响应体。 */
@Keep
@Serializable
data class MusicMarkErrorResponse(
    val ok: Boolean? = null,
    val error: String? = null,
    val message: String? = null,
)
