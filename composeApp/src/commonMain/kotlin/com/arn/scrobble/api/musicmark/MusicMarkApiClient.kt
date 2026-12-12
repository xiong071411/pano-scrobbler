package com.arn.scrobble.api.musicmark

import co.touchlab.kermit.Logger
import com.arn.scrobble.api.ScrobbleResult
import com.arn.scrobble.api.lastfm.ApiException
import com.arn.scrobble.api.lastfm.ScrobbleData
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlin.io.encoding.Base64

/**
 * MusicMark HTTP 协议客户端。
 *
 * 对齐线上 MusicMark 接口规范：
 * - 认证方式：UTF-8 HTTP Basic Auth
 * - 健康校验：GET /api/ping
 * - 单条上报：POST /api/listens
 * - 批量补报：POST /api/listens/batch（每批上限 50 条，若服务端返回 404/405 自动降级为单条上报）
 * - 历史查询：GET /api/listens?page=...&limit=...
 *
 * 注意：为兼容桌面端 GraalVM Native Image（`--exact-reachability-metadata`），
 * 所有请求体与响应体均使用显式静态 `KSerializer`，不依赖 Ktor `ContentNegotiation` 反射序列化。
 */
class MusicMarkApiClient(
    baseUrl: String,
    private val authConfig: MusicMarkAuthConfig,
    private val clientProvider: suspend () -> HttpClient,
) {
    val normalizedBaseUrl: String = normalizeBaseUrl(baseUrl)
    private val authHeaderValue: String = basicAuthHeader(authConfig.username, authConfig.password)

    /** 校验服务器地址、端口连通性与账号密码有效性。 */
    suspend fun ping(): MusicMarkUser {
        val client = clientProvider()
        val response = client.get("$normalizedBaseUrl/api/ping") {
            header(HttpHeaders.Authorization, authHeaderValue)
        }
        val rawBody = response.safeBodyText()
        if (!response.status.isSuccess()) {
            throw buildApiException(response.status, rawBody)
        }
        val parsed = decodeBody(rawBody, response.status.value, MusicMarkPingResponse.serializer())
        if (!parsed.ok || parsed.user == null) {
            throw ApiException(
                response.status.value,
                parsed.error ?: "MusicMark authentication failed",
            )
        }
        return parsed.user
    }

    /** 提交单条听歌记录。 */
    suspend fun submitListen(scrobbleData: ScrobbleData): ScrobbleResult {
        val request = scrobbleData.toListenRequest(authConfig.source)
            ?: throw ApiException(HttpStatusCode.BadRequest.value, "Track title cannot be blank")

        val response = postSingleListen(request)
        return ScrobbleResult(
            ignored = false,
            msid = response.id?.toString(),
        )
    }

    /**
     * 批量提交离线缓存队列中的听歌记录。
     *
     * 自动按 50 条切分，兼容服务端 max(50) 限制；
     * 若遇到未开放 /batch 接口的服务端版本（HTTP 404/405），自动降级为顺序调用单条上报。
     */
    suspend fun submitBatch(scrobbleDatas: List<ScrobbleData>): ScrobbleResult {
        if (scrobbleDatas.isEmpty()) return ScrobbleResult(ignored = false)

        val validItems = ArrayList<MusicMarkListenRequest>(scrobbleDatas.size)
        var skippedBlankCount = 0
        for (item in scrobbleDatas) {
            val req = item.toListenRequest(authConfig.source)
            if (req != null) {
                validItems.add(req)
            } else {
                skippedBlankCount++
            }
        }
        if (skippedBlankCount > 0) {
            Logger.w { "MusicMark skipped $skippedBlankCount scrobble(s) with blank track title" }
        }
        if (validItems.isEmpty()) {
            throw ApiException(HttpStatusCode.BadRequest.value, "Track title cannot be blank")
        }

        val client = clientProvider()
        var batchUnsupported = false
        var anyRejectedItem = skippedBlankCount > 0

        for (chunk in validItems.chunked(MAX_BATCH_SIZE)) {
            if (!batchUnsupported) {
                val response = client.post("$normalizedBaseUrl/api/listens/batch") {
                    header(HttpHeaders.Authorization, authHeaderValue)
                    setStaticJsonBody(
                        MusicMarkBatchRequest.serializer(),
                        MusicMarkBatchRequest(chunk),
                    )
                }
                val rawBody = response.safeBodyText()
                if (response.status == HttpStatusCode.NotFound ||
                    response.status == HttpStatusCode.MethodNotAllowed
                ) {
                    Logger.i { "MusicMark /api/listens/batch unavailable (${response.status.value}), falling back to single submits" }
                    batchUnsupported = true
                } else if (!response.status.isSuccess()) {
                    throw buildApiException(response.status, rawBody)
                } else {
                    val parsed = decodeBody(rawBody, response.status.value, MusicMarkBatchResponse.serializer())
                    if (!parsed.ok) {
                        throw ApiException(
                            response.status.value,
                            parsed.error ?: "MusicMark batch upload failed",
                        )
                    }
                    val invalidResults = parsed.results.filter { it.status == STATUS_INVALID }
                    if (invalidResults.isNotEmpty()) {
                        anyRejectedItem = true
                        val firstErr = invalidResults.firstOrNull()?.error
                            ?: "Item rejected by MusicMark"
                        Logger.w {
                            "MusicMark batch had ${invalidResults.size}/${chunk.size} invalid item(s), first error=$firstErr"
                        }
                        if (invalidResults.size >= chunk.size) {
                            throw ApiException(HttpStatusCode.BadRequest.value, firstErr)
                        }
                    }
                    continue
                }
            }

            // 降级路径：逐条写入，保证旧版本服务仍可完成补报
            for (singleReq in chunk) {
                val singleResp = postSingleListen(singleReq)
                if (singleResp.deleted == true) {
                    Logger.d { "MusicMark skipped tombstoned listen: ${singleReq.title}" }
                }
            }
        }

        return ScrobbleResult(ignored = anyRejectedItem)
    }

    /** 分页读取 MusicMark 最近听歌记录。 */
    suspend fun getListens(page: Int, limit: Int): MusicMarkListensResponse {
        val coercedPage = page.coerceAtLeast(1)
        val coercedLimit = limit.coerceIn(1, MAX_LISTENS_LIMIT)
        val client = clientProvider()
        val response = client.get("$normalizedBaseUrl/api/listens") {
            header(HttpHeaders.Authorization, authHeaderValue)
            parameter("page", coercedPage)
            parameter("limit", coercedLimit)
        }
        val rawBody = response.safeBodyText()
        if (!response.status.isSuccess()) {
            throw buildApiException(response.status, rawBody)
        }
        val parsed = decodeBody(rawBody, response.status.value, MusicMarkListensResponse.serializer())
        if (!parsed.ok) {
            throw ApiException(
                response.status.value,
                parsed.error ?: "Failed to load MusicMark listens",
            )
        }
        return parsed
    }

    private suspend fun postSingleListen(request: MusicMarkListenRequest): MusicMarkSingleListenResponse {
        val client = clientProvider()
        val response = client.post("$normalizedBaseUrl/api/listens") {
            header(HttpHeaders.Authorization, authHeaderValue)
            setStaticJsonBody(MusicMarkListenRequest.serializer(), request)
        }
        val rawBody = response.safeBodyText()
        if (!response.status.isSuccess()) {
            throw buildApiException(response.status, rawBody)
        }
        val parsed = decodeBody(rawBody, response.status.value, MusicMarkSingleListenResponse.serializer())
        if (!parsed.ok) {
            throw ApiException(
                response.status.value,
                parsed.error ?: "MusicMark listen upload failed",
            )
        }
        return parsed
    }

    /**
     * 静态编译期序列化请求体并设置 `application/json`。
     * 直接传递 JSON 字符串而非对象实例，确保不走 Ktor ContentNegotiation 反射序列化。
     */
    private fun <T> HttpRequestBuilder.setStaticJsonBody(
        serializer: KSerializer<T>,
        payload: T,
    ) {
        contentType(ContentType.Application.Json)
        setBody(musicMarkJson.encodeToString(serializer, payload))
    }

    private suspend fun HttpResponse.safeBodyText(): String =
        runCatching { bodyAsText() }.getOrElse { "" }

    private fun <T> decodeBody(
        rawBody: String,
        statusCode: Int,
        deserializer: DeserializationStrategy<T>,
    ): T {
        return try {
            musicMarkJson.decodeFromString(deserializer, rawBody)
        } catch (e: SerializationException) {
            throw ApiException(
                statusCode,
                "Invalid JSON response from MusicMark server: ${e.message ?: "parse error"}",
            )
        }
    }

    private fun buildApiException(status: HttpStatusCode, rawBody: String): ApiException {
        val errObj = runCatching {
            musicMarkJson.decodeFromString(MusicMarkErrorResponse.serializer(), rawBody)
        }.getOrNull()
        val message = errObj?.error?.takeIf { it.isNotBlank() }
            ?: errObj?.message?.takeIf { it.isNotBlank() }
            ?: rawBody.trim().take(200).takeIf { it.isNotEmpty() }
            ?: status.description
        return ApiException(status.value, message)
    }

    companion object {
        const val MAX_BATCH_SIZE = 50
        const val MAX_LISTENS_LIMIT = 200
        private const val STATUS_INVALID = "invalid"
        private const val MILLIS_THRESHOLD = 10_000_000_000L

        /**
         * 规范化 MusicMark 服务器根地址：
         * - 校验 scheme（仅允许 http / https）与非空 host
         * - 去除末尾斜杠以及用户误附带的 /api 后缀，避免拼接成 /api/api/...
         */
        fun normalizeBaseUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty() || !trimmed.contains("://")) {
                throw IllegalArgumentException("Invalid MusicMark server URL")
            }

            val parsed = runCatching { URLBuilder(trimmed) }.getOrNull()
                ?: throw IllegalArgumentException("Invalid MusicMark server URL")

            val scheme = parsed.protocol.name.lowercase()
            if ((scheme != "http" && scheme != "https") || parsed.host.isBlank()) {
                throw IllegalArgumentException("Invalid MusicMark server URL")
            }

            var normalized = trimmed.trimEnd('/')
            if (normalized.endsWith("/api", ignoreCase = true)) {
                normalized = normalized.dropLast(4).trimEnd('/')
            }
            if (normalized.isEmpty()) {
                throw IllegalArgumentException("Invalid MusicMark server URL")
            }
            return normalized
        }

        /** 按 RFC 7617 UTF-8 格式生成 Basic 认证请求头。 */
        fun basicAuthHeader(username: String, password: String): String {
            val tokenBytes = "$username:$password".encodeToByteArray()
            return "Basic ${Base64.encode(tokenBytes)}"
        }

        /** 将 Pano 的 ScrobbleData 转换为 MusicMark /api/listens 负载，并附带曲目级稳定 external_id。 */
        internal fun ScrobbleData.toListenRequest(
            source: String,
            platform: String = MusicMarkExternalId.defaultPlatform(),
        ): MusicMarkListenRequest? {
            val cleanTitle = track.trim()
            if (cleanTitle.isEmpty()) return null

            val cleanArtist = artist.trim().takeIf { it.isNotEmpty() }
            val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }

            val startedAtSeconds = when {
                timestamp <= 0L -> System.currentTimeMillis() / 1000L
                timestamp > MILLIS_THRESHOLD -> timestamp / 1000L
                else -> timestamp
            }

            val durationSec = duration
                ?.let { (it / 1000L).toInt() }
                ?.takeIf { it > 0 }

            return MusicMarkListenRequest(
                title = cleanTitle,
                artist = cleanArtist,
                album = cleanAlbum,
                source = MusicMarkAuthConfig.normalizedSourceOrDefault(source),
                started_at = startedAtSeconds,
                duration_sec = durationSec,
                external_id = MusicMarkExternalId.build(
                    title = cleanTitle,
                    artist = cleanArtist,
                    album = cleanAlbum,
                    appId = appId,
                    platform = platform,
                ),
            )
        }
    }
}
