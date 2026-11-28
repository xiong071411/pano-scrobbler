package com.arn.scrobble.api.musicmark

import co.touchlab.kermit.Logger
import com.arn.scrobble.api.AccountType
import com.arn.scrobble.api.DrawerData
import com.arn.scrobble.api.Requesters
import com.arn.scrobble.api.Scrobblable
import com.arn.scrobble.api.Scrobblables
import com.arn.scrobble.api.ScrobbleResult
import com.arn.scrobble.api.UserAccountSerializable
import com.arn.scrobble.api.UserCached
import com.arn.scrobble.api.cache.CacheStrategy
import com.arn.scrobble.api.lastfm.Album
import com.arn.scrobble.api.lastfm.ApiException
import com.arn.scrobble.api.lastfm.Artist
import com.arn.scrobble.api.lastfm.MusicEntry
import com.arn.scrobble.api.lastfm.PageAttr
import com.arn.scrobble.api.lastfm.PageResult
import com.arn.scrobble.api.lastfm.ScrobbleData
import com.arn.scrobble.api.lastfm.Track
import com.arn.scrobble.api.lastfm.User
import com.arn.scrobble.charts.ListeningActivity
import com.arn.scrobble.charts.TimePeriod
import com.arn.scrobble.utils.Stuff
import com.arn.scrobble.utils.determineLocalNetworkPermissionException
import com.arn.scrobble.utils.wrapLocalNetworkHandshakeException
import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 轻量复用 Requesters 基础 OkHttp 引擎的 MusicMark HTTP 客户端缓存。
 *
 * 与 TealTransport 一致，不关闭底层公共 engine，仅在代理或配置导致 Requesters
 * 重建实例时替换并释放薄包装 HttpClient，控制 Android 后台与桌面 Native Image 内存开销。
 */
internal object MusicMarkTransport {
    private class CachedSlot(
        val baseClient: HttpClient,
        val wrapperClient: HttpClient,
    )

    private val lock = Mutex()
    private var normalSlot: CachedSlot? = null
    private var trustAllSlot: CachedSlot? = null

    suspend fun withClient(tlsTrustAll: Boolean): HttpClient = lock.withLock {
        val base = if (tlsTrustAll) {
            Requesters.baseKtorTrustAllClient
        } else {
            Requesters.baseKtorClient
        }
        val currentSlot = if (tlsTrustAll) trustAllSlot else normalSlot
        if (currentSlot != null && currentSlot.baseClient === base) {
            return@withLock currentSlot.wrapperClient
        }

        val wrapper = base.config {
            install(ContentNegotiation) {
                json(Stuff.myJson)
            }
        }
        try {
            currentSlot?.wrapperClient?.close()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Logger.w(t) { "Failed to close stale MusicMark wrapper HttpClient" }
        }

        val nextSlot = CachedSlot(base, wrapper)
        if (tlsTrustAll) {
            trustAllSlot = nextSlot
        } else {
            normalSlot = nextSlot
        }
        wrapper
    }
}

/**
 * 自建 MusicMark 服务适配器（单账户模式）。
 *
 * 当前支持的远程能力：
 * - 单条听歌记录上报（POST /api/listens）
 * - 批量离线队列上报（POST /api/listens/batch，自动 50 条分片并在 404/405 时降级）
 * - 最近听歌记录分页浏览与抽屉总计数（GET /api/listens）
 *
 * 线上 MusicMark 暂未提供正在播放状态、红心、删除、榜单统计等接口，因此相关方法按安全 no-op 处理。
 */
class MusicMark internal constructor(
    userAccount: UserAccountSerializable,
    private val clientOverride: HttpClient? = null,
) : Scrobblable(userAccount) {

    constructor(userAccount: UserAccountSerializable) : this(userAccount, null)

    private val authConfig: MusicMarkAuthConfig? by lazy {
        MusicMarkAuthConfig.decode(userAccount.authKey, userAccount.user.name)
    }

    private fun createApiClient(): MusicMarkApiClient {
        val apiRoot = userAccount.apiRoot?.takeIf { it.isNotBlank() }
            ?: throw ApiException(400, "MusicMark server URL is missing")
        val creds = authConfig
            ?: throw ApiException(401, "MusicMark credentials are missing or invalid")

        return MusicMarkApiClient(
            baseUrl = apiRoot,
            authConfig = creds,
            clientProvider = {
                clientOverride ?: MusicMarkTransport.withClient(userAccount.tlsTrustAll)
            },
        )
    }

    override suspend fun updateNowPlaying(scrobbleData: ScrobbleData): Result<ScrobbleResult> {
        // MusicMark 服务端当前未提供 Now Playing 接口，返回成功 no-op 避免阻塞队列或弹出无意义错误通知
        return Result.success(ScrobbleResult(ignored = false))
    }

    override suspend fun scrobble(scrobbleData: ScrobbleData): Result<ScrobbleResult> {
        return runCatchingCancellable {
            createApiClient().submitListen(scrobbleData)
        }
    }

    override suspend fun scrobble(scrobbleDatas: List<ScrobbleData>): Result<ScrobbleResult> {
        return runCatchingCancellable {
            createApiClient().submitBatch(scrobbleDatas)
        }
    }

    override suspend fun loveOrUnlove(track: Track, love: Boolean): Result<ScrobbleResult> {
        return Result.success(ScrobbleResult(ignored = true))
    }

    override suspend fun delete(track: Track): Result<Unit> {
        return Result.failure(UnsupportedOperationException("MusicMark does not support remote delete yet"))
    }

    override suspend fun getRecents(
        page: Int,
        username: String,
        cached: Boolean,
        from: Long,
        to: Long,
        includeNowPlaying: Boolean,
        limit: Int,
    ): Result<PageResult<Track>> {
        if (cached) return Result.success(createEmptyPageResult())

        return runCatchingCancellable {
            val response = createApiClient().getListens(page = page, limit = limit)
            val allTracks = response.items.map { it.toTrack() }
            val filteredTracks = if (from > 0L || to > 0L) {
                allTracks.filter { track ->
                    val ts = track.date ?: 0L
                    (from <= 0L || ts >= from) && (to <= 0L || ts <= to)
                }
            } else {
                allTracks
            }
            val effectiveLimit = response.limit.coerceAtLeast(1)
            val totalPages = if (response.total <= 0) {
                1
            } else {
                ((response.total + effectiveLimit - 1) / effectiveLimit).coerceAtLeast(1)
            }
            PageResult(
                attr = PageAttr(
                    page = response.page,
                    totalPages = totalPages,
                    total = response.total,
                ),
                entries = filteredTracks,
            )
        }
    }

    override suspend fun getLoves(
        page: Int,
        username: String,
        cacheStrategy: CacheStrategy,
        limit: Int,
    ): Result<PageResult<Track>> {
        return Result.success(createEmptyPageResult())
    }

    override suspend fun getFriends(
        page: Int,
        username: String,
        cached: Boolean,
        limit: Int,
    ): Result<PageResult<User>> {
        return Result.success(createEmptyPageResult())
    }

    override suspend fun loadDrawerData(username: String): Result<DrawerData> {
        return runCatchingCancellable {
            val response = createApiClient().getListens(page = 1, limit = 1)
            DrawerData(scrobblesTotal = response.total)
        }
    }

    override suspend fun getCharts(
        type: Int,
        timePeriod: TimePeriod,
        page: Int,
        username: String,
        cacheStrategy: CacheStrategy,
        limit: Int,
    ): Result<PageResult<out MusicEntry>> {
        return Result.success(createEmptyPageResult<Track>())
    }

    override suspend fun getListeningActivity(
        timePeriod: TimePeriod,
        user: UserCached?,
        cacheStrategy: CacheStrategy,
    ): ListeningActivity {
        return ListeningActivity()
    }

    companion object {
        private const val MILLIS_THRESHOLD = 10_000_000_000L

        internal fun MusicMarkListenItem.toTrack(): Track {
            val startedAtMs = if (started_at > MILLIS_THRESHOLD) started_at else started_at * 1000L
            val durationMs = duration_sec?.takeIf { it > 0 }?.let { it.toLong() * 1000L }
            return Track(
                name = title,
                album = album?.takeIf { it.isNotBlank() }?.let { Album(name = it) },
                artist = Artist(name = artist?.takeIf { it.isNotBlank() } ?: ""),
                duration = durationMs,
                date = startedAtMs,
            )
        }

        private inline fun <T> runCatchingCancellable(block: () -> T): Result<T> {
            return try {
                Result.success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

        /**
         * 校验并添加（或覆盖更新）唯一的 MusicMark 账户。
         * 在真实请求前会检查局域网权限异常，并对局域网自签名证书握手异常进行包装以便 UI 弹窗提供信任入口。
         */
        suspend fun login(
            apiRoot: String,
            username: String,
            password: String,
            source: String = MusicMarkAuthConfig.defaultSource(),
            tlsTrustAll: Boolean = false,
            clientOverride: HttpClient? = null,
        ): Result<UserAccountSerializable> {
            val trimmedUser = username.trim()
            if (apiRoot.isBlank() || trimmedUser.isEmpty() || password.isEmpty()) {
                return Result.failure(IllegalArgumentException("Required fields cannot be empty"))
            }

            val normalizedUrl = try {
                MusicMarkApiClient.normalizeBaseUrl(apiRoot)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                return Result.failure(t)
            }

            if (clientOverride == null) {
                val localPermErr = determineLocalNetworkPermissionException(normalizedUrl)
                if (localPermErr != null) {
                    return Result.failure(localPermErr)
                }
            }

            val authConfig = MusicMarkAuthConfig(
                username = trimmedUser,
                password = password,
                source = MusicMarkAuthConfig.normalizedSourceOrDefault(
                    rawSource = source,
                    fallback = MusicMarkAuthConfig.defaultSource(),
                ),
            )

            val apiClient = MusicMarkApiClient(
                baseUrl = normalizedUrl,
                authConfig = authConfig,
                clientProvider = {
                    clientOverride ?: MusicMarkTransport.withClient(tlsTrustAll)
                },
            )

            val verifiedUser = try {
                apiClient.ping()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val wrapped = if (clientOverride == null) {
                    wrapLocalNetworkHandshakeException(t, normalizedUrl)
                } else {
                    null
                }
                return Result.failure(wrapped ?: t)
            }

            val resolvedName = verifiedUser.username.trim().ifEmpty { trimmedUser }
            val userAccount = UserAccountSerializable(
                type = AccountType.MUSICMARK,
                user = UserCached(
                    name = resolvedName,
                    url = normalizedUrl,
                    realname = resolvedName,
                    country = "",
                    registeredTime = -1,
                ),
                authKey = MusicMarkAuthConfig.encode(authConfig.copy(username = resolvedName)),
                apiRoot = normalizedUrl,
                tlsTrustAll = tlsTrustAll,
            )

            return try {
                Scrobblables.add(userAccount)
                Result.success(userAccount)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }
}
