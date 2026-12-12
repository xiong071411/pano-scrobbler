package com.arn.scrobble.api.musicmark

import com.arn.scrobble.api.AccountType
import com.arn.scrobble.api.UserAccountSerializable
import com.arn.scrobble.api.UserCached
import com.arn.scrobble.api.lastfm.ScrobbleData
import com.arn.scrobble.api.musicmark.MusicMarkApiClient.Companion.toListenRequest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MusicMarkExternalIdTest {

    private fun testAccount() = UserAccountSerializable(
        type = AccountType.MUSICMARK,
        user = UserCached("alice", "https://music.example.com/", "alice", "", -1),
        authKey = MusicMarkAuthConfig.encode(
            MusicMarkAuthConfig(
                username = "alice",
                password = "secret",
                source = "pano-windows",
            )
        ),
        apiRoot = "https://music.example.com/",
    )

    private fun jsonHeaders() = headersOf(
        HttpHeaders.ContentType,
        ContentType.Application.Json.toString(),
    )

    @Test
    fun normalizePlayerIdMapsCommonDesktopAndMobilePlayers() {
        // 截图与常见 Windows 桌面/商店播放器
        assertEquals("qqmusic", MusicMarkExternalId.normalizePlayerId("QQMusic.exe"))
        assertEquals(
            "musiver",
            MusicMarkExternalId.normalizePlayerId("Zhengbo.2255273EDB8A_9sbccy0fnkf5r!musiver"),
        )
        assertEquals(
            "zunemusic",
            MusicMarkExternalId.normalizePlayerId("Microsoft.ZuneMusic_8wekyb3d8bbwe!Microsoft.ZuneMusic"),
        )
        assertEquals("spotify", MusicMarkExternalId.normalizePlayerId("Spotify.exe"))
        assertEquals(
            "spotify",
            MusicMarkExternalId.normalizePlayerId("SpotifyAB.SpotifyMusic_zpdnekdrzrea0!Spotify"),
        )
        assertEquals("applemusic", MusicMarkExternalId.normalizePlayerId("AppleMusic.exe"))
        assertEquals(
            "applemusic",
            MusicMarkExternalId.normalizePlayerId("AppleInc.AppleMusicWin_nzyj5cx40ttqa!App"),
        )
        assertEquals("netease", MusicMarkExternalId.normalizePlayerId("cloudmusic.exe"))
        assertEquals("kugou", MusicMarkExternalId.normalizePlayerId("kugou.exe"))
        assertEquals("kuwo", MusicMarkExternalId.normalizePlayerId("kwmusic.exe"))

        // Android 包名映射与跨端同名归并
        assertEquals("qqmusic", MusicMarkExternalId.normalizePlayerId("com.tencent.qqmusic"))
        assertEquals("netease", MusicMarkExternalId.normalizePlayerId("com.netease.cloudmusic"))
        assertEquals("kugou", MusicMarkExternalId.normalizePlayerId("com.kugou.android"))
        assertEquals("kuwo", MusicMarkExternalId.normalizePlayerId("cn.kuwo.player"))
        assertEquals("soda", MusicMarkExternalId.normalizePlayerId("com.luna.music"))
        assertEquals("huaweimusic", MusicMarkExternalId.normalizePlayerId("com.android.mediacenter"))
        assertEquals("salt", MusicMarkExternalId.normalizePlayerId("com.salt.music"))
        assertEquals("spotify", MusicMarkExternalId.normalizePlayerId("com.spotify.music"))
        assertEquals("applemusic", MusicMarkExternalId.normalizePlayerId("com.apple.android.music"))
        assertEquals(
            "applemusic",
            MusicMarkExternalId.normalizePlayerId("com.apple.android.music.classical"),
        )
        assertEquals(
            "ytmusic",
            MusicMarkExternalId.normalizePlayerId("com.google.android.apps.youtube.music"),
        )
    }

    @Test
    fun normalizePlayerIdSanitizesFallbackAndHandlesBlank() {
        assertEquals("unknown", MusicMarkExternalId.normalizePlayerId(null))
        assertEquals("unknown", MusicMarkExternalId.normalizePlayerId("   "))
        assertEquals("unknown", MusicMarkExternalId.normalizePlayerId("!:!!"))

        assertEquals(
            "com.example.custom_player_v2",
            MusicMarkExternalId.normalizePlayerId("  com.example.Custom:Player!v2  "),
        )

        val overlong = "Vendor.VeryLongPlayerIdentifierNameWithMoreThan48Characters_ExtraPart!App"
        val normalized = MusicMarkExternalId.normalizePlayerId(overlong)
        assertTrue(normalized.length <= 48)
        assertEquals(
            "vendor.verylongplayeridentifiernamewithmorethan4",
            normalized,
        )
    }

    @Test
    fun buildProducesTrackLevelStableIdWithoutTimestamp() {
        val idFirstPlay = MusicMarkExternalId.build(
            title = "花梦雪",
            artist = "兰音Reine",
            album = "汀兰欲飞",
            appId = "QQMusic.exe",
            platform = MusicMarkExternalId.PLATFORM_WINDOWS,
        )
        val idLaterPlayNormalized = MusicMarkExternalId.build(
            title = "  花梦雪  ",
            artist = " 兰音reine ",
            album = "汀兰欲飞 ",
            appId = "com.tencent.qqmusic",
            platform = MusicMarkExternalId.PLATFORM_WINDOWS,
        )

        assertNotNull(idFirstPlay)
        assertEquals(idFirstPlay, idLaterPlayNormalized)
        assertTrue(Regex("^pano:windows:qqmusic:[0-9a-f]{16}$").matches(idFirstPlay))

        // 区分同一曲目在不同播放器与不同平台下的来源，但保持曲目哈希段一致
        val musiverId = MusicMarkExternalId.build(
            title = "花梦雪",
            artist = "兰音Reine",
            album = "汀兰欲飞",
            appId = "Zhengbo.2255273EDB8A_9sbccy0fnkf5r!musiver",
            platform = MusicMarkExternalId.PLATFORM_WINDOWS,
        )
        val androidQqId = MusicMarkExternalId.build(
            title = "花梦雪",
            artist = "兰音Reine",
            album = "汀兰欲飞",
            appId = "com.tencent.qqmusic",
            platform = MusicMarkExternalId.PLATFORM_ANDROID,
        )
        assertNotNull(musiverId)
        assertNotNull(androidQqId)
        assertTrue(musiverId.startsWith("pano:windows:musiver:"))
        assertTrue(androidQqId.startsWith("pano:android:qqmusic:"))
        assertEquals(idFirstPlay.substringAfterLast(':'), musiverId.substringAfterLast(':'))
        assertEquals(idFirstPlay.substringAfterLast(':'), androidQqId.substringAfterLast(':'))

        // 曲目字段分隔边界防碰撞
        val collisionA = MusicMarkExternalId.build(
            title = "a\u001Fb",
            artist = "c",
            album = null,
            appId = "QQMusic.exe",
            platform = MusicMarkExternalId.PLATFORM_WINDOWS,
        )
        val collisionB = MusicMarkExternalId.build(
            title = "a",
            artist = "b\u001Fc",
            album = null,
            appId = "QQMusic.exe",
            platform = MusicMarkExternalId.PLATFORM_WINDOWS,
        )
        assertNotEquals(collisionA, collisionB)

        // 空白曲目标题返回 null
        assertNull(MusicMarkExternalId.build(title = "   ", artist = "兰音Reine", appId = "QQMusic.exe"))
    }

    @Test
    fun toListenRequestAndHttpPayloadsIncludeStableExternalId() = runBlocking {
        val earlyData = ScrobbleData(
            artist = "兰音Reine",
            track = "花梦雪",
            album = "汀兰欲飞",
            timestamp = 1_700_000_000_000L,
            albumArtist = null,
            duration = 210_000L,
            appId = "QQMusic.exe",
        )
        val laterSameTrackData = earlyData.copy(timestamp = 1_700_003_600_000L, duration = null)

        val earlyReq = earlyData.toListenRequest(
            source = "pano-windows",
            platform = MusicMarkExternalId.PLATFORM_WINDOWS,
        )
        val laterReq = laterSameTrackData.toListenRequest(
            source = "pano-windows",
            platform = MusicMarkExternalId.PLATFORM_WINDOWS,
        )
        assertNotNull(earlyReq)
        assertNotNull(laterReq)
        assertEquals(earlyReq.external_id, laterReq.external_id)
        assertNotEquals(earlyReq.started_at, laterReq.started_at)
        assertTrue(earlyReq.external_id!!.startsWith("pano:windows:qqmusic:"))

        val capturedPayloads = mutableListOf<String>()
        val client = HttpClient(
            MockEngine { req ->
                capturedPayloads += (req.body as TextContent).text
                when (req.url.encodedPath) {
                    "/api/listens" -> respond(
                        content = """{"ok":true,"id":101}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders(),
                    )
                    "/api/listens/batch" -> respond(
                        content = """{"ok":true,"results":[{"index":0,"status":"inserted","id":201},{"index":1,"status":"inserted","id":202},{"index":2,"status":"inserted","id":203}]}""",
                        status = HttpStatusCode.OK,
                        headers = jsonHeaders(),
                    )
                    else -> error("Unexpected path: ${req.url.encodedPath}")
                }
            }
        )

        val adapter = MusicMark(testAccount(), client)
        val singleResult = adapter.scrobble(earlyData)
        assertTrue(singleResult.isSuccess)

        val batchItems = listOf(
            earlyData.copy(appId = "Zhengbo.2255273EDB8A_9sbccy0fnkf5r!musiver"),
            earlyData.copy(
                timestamp = 1_700_001_000_000L,
                appId = "Microsoft.ZuneMusic_8wekyb3d8bbwe!Microsoft.ZuneMusic",
            ),
            earlyData.copy(timestamp = 1_700_002_000_000L, appId = null),
        )
        val batchResult = adapter.scrobble(batchItems)
        assertTrue(batchResult.isSuccess)

        assertEquals(2, capturedPayloads.size)

        val singleJson = Json.parseToJsonElement(capturedPayloads[0]).jsonObject
        val singleExtId = singleJson["external_id"]?.jsonPrimitive?.content
        assertNotNull(singleExtId)
        assertTrue(Regex("^pano:[a-z_]+:qqmusic:[0-9a-f]{16}$").matches(singleExtId))

        val batchJson = Json.parseToJsonElement(capturedPayloads[1]).jsonObject
        val itemsJson = batchJson["items"]!!.jsonArray
        assertEquals(3, itemsJson.size)

        val expectedHash = singleExtId.substringAfterLast(':')
        val ext0 = itemsJson[0].jsonObject["external_id"]!!.jsonPrimitive.content
        val ext1 = itemsJson[1].jsonObject["external_id"]!!.jsonPrimitive.content
        val ext2 = itemsJson[2].jsonObject["external_id"]!!.jsonPrimitive.content

        assertTrue(ext0.contains(":musiver:$expectedHash"))
        assertTrue(ext1.contains(":zunemusic:$expectedHash"))
        assertTrue(ext2.contains(":unknown:$expectedHash"))
    }
}
