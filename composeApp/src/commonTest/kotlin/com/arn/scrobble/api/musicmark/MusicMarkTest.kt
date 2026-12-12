package com.arn.scrobble.api.musicmark

import com.arn.scrobble.api.AccountType
import com.arn.scrobble.api.UserAccountSerializable
import com.arn.scrobble.api.UserCached
import com.arn.scrobble.api.lastfm.ApiException
import com.arn.scrobble.api.lastfm.ScrobbleData
import com.arn.scrobble.api.lastfm.Track
import com.arn.scrobble.api.lastfm.Artist
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MusicMark API 客户端与 Scrobblable 适配器单元测试（基于 Ktor MockEngine）。
 */
class MusicMarkTest {

    /**
     * 刻意不安装 Ktor ContentNegotiation，验证 MusicMarkApiClient 仅依赖编译期静态序列化即可完成请求体编码与响应体解码，
     * 防止桌面端 GraalVM Native Image 因缺失运行时反射元数据报 Serializer not found。
     */
    private fun jsonClient(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): HttpClient = HttpClient(MockEngine { req -> handler(req) })

    private fun jsonHeaders() = headersOf(
        HttpHeaders.ContentType,
        ContentType.Application.Json.toString(),
    )

    private fun testAccount(
        apiRoot: String = "https://music.example.com/",
        username: String = "alice",
        password: String = "secret",
        source: String = "pano-test",
    ) = UserAccountSerializable(
        type = AccountType.MUSICMARK,
        user = UserCached(username, apiRoot, username, "", -1),
        authKey = MusicMarkAuthConfig.encode(MusicMarkAuthConfig(username, password, source)),
        apiRoot = apiRoot,
    )

    @Test
    fun normalizeBaseUrlStripsTrailingSlashAndApiSuffix() {
        assertEquals(
            "https://music.example.com",
            MusicMarkApiClient.normalizeBaseUrl("https://music.example.com/"),
        )
        assertEquals(
            "https://music.example.com",
            MusicMarkApiClient.normalizeBaseUrl("https://music.example.com/api/"),
        )
        assertEquals(
            "https://music.example.com/subpath",
            MusicMarkApiClient.normalizeBaseUrl("  https://music.example.com/subpath/api  "),
        )
        assertFailsWith<IllegalArgumentException> {
            MusicMarkApiClient.normalizeBaseUrl("ftp://music.example.com")
        }
        assertFailsWith<IllegalArgumentException> {
            MusicMarkApiClient.normalizeBaseUrl("not a url")
        }
    }

    @Test
    fun authConfigRedactsPasswordAndEncodesUtf8BasicAuth() {
        val cfg = MusicMarkAuthConfig(username = "主人", password = "密码:123", source = "pano-test")
        assertFalse(cfg.toString().contains("密码:123"))
        assertTrue(cfg.toString().contains("***"))

        val encoded = MusicMarkAuthConfig.encode(cfg)
        val decoded = MusicMarkAuthConfig.decode(encoded)
        assertEquals(cfg, decoded)

        val fallbackDecoded = MusicMarkAuthConfig.decode("alice:pass:with:colon")
        assertEquals(
            MusicMarkAuthConfig(
                username = "alice",
                password = "pass:with:colon",
                source = MusicMarkAuthConfig.DEFAULT_SOURCE,
            ),
            fallbackDecoded,
        )

        val expectedHeader = "Basic " + Base64.encode("主人:密码:123".encodeToByteArray())
        assertEquals(expectedHeader, MusicMarkApiClient.basicAuthHeader("主人", "密码:123"))
    }

    @Test
    fun pingReturnsUserAndMaps401Error() = runBlocking<Unit> {
        val auth = MusicMarkAuthConfig("alice", "bad-pass", "pano-test")
        var rejectAuth = false
        val http = jsonClient { req ->
            assertEquals("/api/ping", req.url.encodedPath)
            assertEquals(
                MusicMarkApiClient.basicAuthHeader("alice", "bad-pass"),
                req.headers[HttpHeaders.Authorization],
            )
            if (rejectAuth) {
                respond(
                    content = """{"ok":false,"error":"Unauthorized"}""",
                    status = HttpStatusCode.Unauthorized,
                    headers = jsonHeaders(),
                )
            } else {
                respond(
                    content = """{"ok":true,"user":{"id":1,"username":"alice"}}""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders(),
                )
            }
        }

        http.use { client ->
            val api = MusicMarkApiClient("https://music.example.com/api/", auth) { client }
            val user = api.ping()
            assertEquals("alice", user.username)

            rejectAuth = true
            val ex = assertFailsWith<ApiException> { api.ping() }
            assertEquals(401, ex.code)
            assertEquals("Unauthorized", ex.description)
        }
    }

    @Test
    fun singleScrobbleConvertsUnitsAndOmitsNullDurationSec() = runBlocking<Unit> {
        val capturedBodies = mutableListOf<String>()
        val http = jsonClient { req ->
            assertEquals("/api/listens", req.url.encodedPath)
            val bodyContent = req.body as TextContent
            assertTrue(bodyContent.contentType.match(ContentType.Application.Json))
            capturedBodies += bodyContent.text
            respond(
                content = """{"ok":true,"id":42,"duplicate":false,"deleted":false}""",
                status = HttpStatusCode.OK,
                headers = jsonHeaders(),
            )
        }

        http.use { client ->
            val adapter = MusicMark(testAccount(), client)
            val withDuration = adapter.scrobble(
                ScrobbleData(
                    artist = "Artist A",
                    track = "Song A",
                    album = "Album A",
                    timestamp = 1_700_000_000_123L,
                    albumArtist = null,
                    duration = 215_000L,
                    appId = null,
                )
            )
            assertTrue(withDuration.isSuccess)
            assertEquals("42", withDuration.getOrThrow().msid)

            // duration 为 null 或不足 1 秒时，JSON 中不能出现 duration_sec（避免服务端 Zod positive().optional() 拒收 null）
            val withoutDuration = adapter.scrobble(
                ScrobbleData(
                    artist = "Artist B",
                    track = "Song B",
                    album = null,
                    timestamp = 1_700_000_100_000L,
                    albumArtist = null,
                    duration = null,
                    appId = null,
                )
            )
            assertTrue(withoutDuration.isSuccess)

            val firstJson = Json.parseToJsonElement(capturedBodies[0]).jsonObject
            assertEquals("Song A", firstJson["title"]!!.jsonPrimitive.content)
            assertEquals("Artist A", firstJson["artist"]!!.jsonPrimitive.content)
            assertEquals("Album A", firstJson["album"]!!.jsonPrimitive.content)
            assertEquals("pano-test", firstJson["source"]!!.jsonPrimitive.content)
            assertEquals("1700000000", firstJson["started_at"]!!.jsonPrimitive.content)
            assertEquals("215", firstJson["duration_sec"]!!.jsonPrimitive.content)

            val secondJson = Json.parseToJsonElement(capturedBodies[1]).jsonObject
            assertFalse("duration_sec" in secondJson)
            assertNull(secondJson["album"])
        }
    }

    @Test
    fun batchScrobbleChunksAt50AndHandlesStatuses() = runBlocking<Unit> {
        val batchSizes = mutableListOf<Int>()
        val http = jsonClient { req ->
            assertEquals("/api/listens/batch", req.url.encodedPath)
            val bodyContent = req.body as TextContent
            assertTrue(bodyContent.contentType.match(ContentType.Application.Json))
            val payload = Json.parseToJsonElement(bodyContent.text).jsonObject
            val items = payload["items"]!!.jsonArray
            batchSizes += items.size
            val resultsJson = items.indices.joinToString(",") { idx ->
                val status = when {
                    items.size == 50 && idx == 0 -> "duplicate"
                    items.size == 50 && idx == 1 -> "deleted"
                    else -> "inserted"
                }
                """{"index":$idx,"status":"$status","id":${idx + 1}}"""
            }
            respond(
                content = """{"ok":true,"results":[$resultsJson]}""",
                status = HttpStatusCode.OK,
                headers = jsonHeaders(),
            )
        }

        http.use { client ->
            val adapter = MusicMark(testAccount(), client)
            val batch = (1..75).map { idx ->
                ScrobbleData(
                    artist = "Artist $idx",
                    track = "Track $idx",
                    album = null,
                    timestamp = 1_700_000_000_000L + idx * 1000L,
                    albumArtist = null,
                    duration = 120_000L,
                    appId = null,
                )
            }
            val res = adapter.scrobble(batch)
            assertTrue(res.isSuccess)
            assertFalse(res.getOrThrow().ignored)
            assertEquals(listOf(50, 25), batchSizes)
        }
    }

    @Test
    fun batchScrobbleFallsBackToSingleListenOn404() = runBlocking<Unit> {
        val paths = mutableListOf<String>()
        val http = jsonClient { req ->
            val path = req.url.encodedPath
            paths += path
            when (path) {
                "/api/listens/batch" -> respond(
                    content = """{"ok":false,"error":"Not found"}""",
                    status = HttpStatusCode.NotFound,
                    headers = jsonHeaders(),
                )
                "/api/listens" -> respond(
                    content = """{"ok":true,"id":99,"duplicate":false}""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders(),
                )
                else -> error("Unexpected path: $path")
            }
        }

        http.use { client ->
            val adapter = MusicMark(testAccount(), client)
            val items = listOf(
                ScrobbleData(
                    artist = "A1",
                    track = "T1",
                    album = null,
                    timestamp = 1_700_000_001_000L,
                    albumArtist = null,
                    duration = null,
                    appId = null,
                ),
                ScrobbleData(
                    artist = "A2",
                    track = "T2",
                    album = null,
                    timestamp = 1_700_000_002_000L,
                    albumArtist = null,
                    duration = null,
                    appId = null,
                ),
            )
            val res = adapter.scrobble(items)
            assertTrue(res.isSuccess)
            assertEquals(listOf("/api/listens/batch", "/api/listens", "/api/listens"), paths)
        }
    }

    @Test
    fun getRecentsAndDrawerDataAndUnsupportedOperations() = runBlocking<Unit> {
        val http = jsonClient { req ->
            assertEquals("/api/listens", req.url.encodedPath)
            val page = req.url.parameters["page"]
            val limit = req.url.parameters["limit"]
            if (limit == "1") {
                respond(
                    content = """{"ok":true,"page":1,"limit":1,"total":123,"items":[]}""",
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders(),
                )
            } else {
                assertEquals("2", page)
                assertEquals("50", limit)
                respond(
                    content = """
                        {
                          "ok": true,
                          "page": 2,
                          "limit": 50,
                          "total": 101,
                          "items": [
                            {
                              "id": 10,
                              "user_id": 1,
                              "title": "Night Song",
                              "artist": "Moon",
                              "album": "Sky",
                              "source": "watch",
                              "started_at": 1700000500,
                              "duration_sec": 240
                            }
                          ]
                        }
                    """.trimIndent(),
                    status = HttpStatusCode.OK,
                    headers = jsonHeaders(),
                )
            }
        }

        http.use { client ->
            val adapter = MusicMark(testAccount(), client)

            val drawer = adapter.loadDrawerData("alice")
            assertEquals(123, drawer.getOrThrow().scrobblesTotal)

            val recents = adapter.getRecents(page = 2, limit = 50).getOrThrow()
            assertEquals(2, recents.attr.page)
            assertEquals(3, recents.attr.totalPages)
            assertEquals(101, recents.attr.total)
            assertEquals(1, recents.entries.size)
            val track = recents.entries.single()
            assertEquals("Night Song", track.name)
            assertEquals("Moon", track.artist.name)
            assertEquals("Sky", track.album?.name)
            assertEquals(1_700_000_500_000L, track.date)
            assertEquals(240_000L, track.duration)

            assertTrue(
                adapter.updateNowPlaying(
                    ScrobbleData(
                        artist = "A",
                        track = "T",
                        album = null,
                        timestamp = 1_700_000_000_000L,
                        albumArtist = null,
                        duration = null,
                        appId = null,
                    )
                ).isSuccess
            )
            assertTrue(adapter.loveOrUnlove(Track("T", null, Artist("A")), true).getOrThrow().ignored)
            assertTrue(adapter.delete(Track("T", null, Artist("A"))).isFailure)
        }
    }
}
