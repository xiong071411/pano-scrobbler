package com.arn.scrobble.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 验证 QQ 音乐等外发歌词广播导致 MediaMetadata 被歌词覆盖时的还原与防抖逻辑。 */
class LyricsBroadcastMetadataResolverTest {

    @Test
    fun qqMusicRestoresRealTitleAndHyphenatedArtistWithNotificationHint() {
        val resolver = LyricsBroadcastMetadataResolver()
        val hint = MediaNotificationHint(
            title = "一诺为家",
            text = "铁痕电台-MSR/Miaa - 一诺为家",
        )

        val lyrics = listOf(
            "夜再长哟 一点火也照万家",
            "这一寨子 都算我的家",
            "哈伊呀 风起山崖",
        )

        lyrics.forEach { lyricLine ->
            val resolved = resolver.resolve(
                raw = RawTrackMetadata(
                    appId = "com.tencent.qqmusic",
                    title = lyricLine,
                    artist = "一诺为家-铁痕电台-MSR/Miaa",
                    album = "一诺为家",
                    duration = 233822L,
                ),
                notificationHint = hint,
            )

            assertTrue(resolved.isLyricBroadcast)
            assertEquals("一诺为家", resolved.title)
            assertEquals("铁痕电台-MSR/Miaa", resolved.artist)
        }
    }

    @Test
    fun qqMusicChorusLineEqualToTitleStaysLockedWithoutFlicker() {
        val resolver = LyricsBroadcastMetadataResolver()
        val hint = MediaNotificationHint(
            title = "一诺为家",
            text = "铁痕电台-MSR/Miaa - 一诺为家",
        )

        val first = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "夜再长哟 一点火也照万家",
                artist = "一诺为家-铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = 233822L,
            ),
            notificationHint = hint,
        )
        assertEquals("一诺为家", first.title)
        assertEquals("铁痕电台-MSR/Miaa", first.artist)

        // 副歌歌词刚好唱到歌名本身“一诺为家”时，也必须维持已锁定的真实歌手，不能退回拼接串
        val chorus = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "一诺为家",
                artist = "一诺为家-铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = 233822L,
            ),
            notificationHint = hint,
        )
        assertTrue(chorus.isLyricBroadcast)
        assertEquals("一诺为家", chorus.title)
        assertEquals("铁痕电台-MSR/Miaa", chorus.artist)
    }

    @Test
    fun qqMusicFirstFrameMatchingTitleStillResolvesWhenNotificationTextConfirmsArtist() {
        val resolver = LyricsBroadcastMetadataResolver()
        val resolved = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "一诺为家",
                artist = "一诺为家-铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = 233822L,
            ),
            notificationHint = MediaNotificationHint(
                title = "一诺为家",
                text = "铁痕电台-MSR/Miaa - 一诺为家",
            ),
        )

        assertTrue(resolved.isLyricBroadcast)
        assertEquals("一诺为家", resolved.title)
        assertEquals("铁痕电台-MSR/Miaa", resolved.artist)
    }

    @Test
    fun qqMusicRestoresScreenshotCaseMineIlleniumRemix() {
        val resolverWithHint = LyricsBroadcastMetadataResolver()
        val withHint = resolverWithHint.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "I wear it like a message so I don't forget it",
                artist = "Mine (Illenium Remix)-ILLENIUM/Phoebe Ryan",
                album = "Mine (Illenium Remix)",
                duration = 249000L,
            ),
            notificationHint = MediaNotificationHint(
                title = "Mine (Illenium Remix)",
                text = "ILLENIUM/Phoebe Ryan - Mine (Illenium Remix)",
            ),
        )
        assertTrue(withHint.isLyricBroadcast)
        assertEquals("Mine (Illenium Remix)", withHint.title)
        assertEquals("ILLENIUM/Phoebe Ryan", withHint.artist)

        // 即使没有通知，单曲同名专辑也可直接从 album 前缀兜底还原
        val resolverWithoutHint = LyricsBroadcastMetadataResolver()
        val withoutHint = resolverWithoutHint.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "I wear it like a message so I don't forget it",
                artist = "Mine (Illenium Remix)-ILLENIUM/Phoebe Ryan",
                album = "Mine (Illenium Remix)",
                duration = 249000L,
            ),
            notificationHint = null,
        )
        assertTrue(withoutHint.isLyricBroadcast)
        assertEquals("Mine (Illenium Remix)", withoutHint.title)
        assertEquals("ILLENIUM/Phoebe Ryan", withoutHint.artist)
    }

    @Test
    fun qqMusicTitleWithHyphenAndArtistWithHyphenUsesNotificationHint() {
        val resolver = LyricsBroadcastMetadataResolver()
        val resolved = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "第一句歌词",
                artist = "Intro - Acoustic-Artist-X",
                album = "Live EP",
                duration = 195000L,
            ),
            notificationHint = MediaNotificationHint(
                title = "Intro - Acoustic",
                text = "Artist-X - Live EP",
            ),
        )

        assertTrue(resolved.isLyricBroadcast)
        assertEquals("Intro - Acoustic", resolved.title)
        assertEquals("Artist-X", resolved.artist)
    }

    @Test
    fun trackSwitchWithStaleNotificationDoesNotMismatchAndConvergesWhenNotificationUpdates() {
        val resolver = LyricsBroadcastMetadataResolver()
        val songAHint = MediaNotificationHint(
            title = "一诺为家",
            text = "铁痕电台-MSR/Miaa - 一诺为家",
        )
        val songA = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "夜再长哟 一点火也照万家",
                artist = "一诺为家-铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = 233822L,
            ),
            notificationHint = songAHint,
        )
        assertTrue(songA.isLyricBroadcast)
        assertEquals("一诺为家", songA.title)
        assertEquals("铁痕电台-MSR/Miaa", songA.artist)

        // 切歌瞬间新 MediaMetadata 先于通知到达：通知仍残留上一首“一诺为家”，绝不能误匹配
        val songBRaw = RawTrackMetadata(
            appId = "com.tencent.qqmusic",
            title = "第一句新歌歌词",
            artist = "Afterlife-ILLENIUM",
            album = "Ashes",
            duration = 240000L,
        )
        val beforeNotiUpdate = resolver.resolve(songBRaw, songAHint)
        assertFalse(beforeNotiUpdate.isLyricBroadcast)
        assertEquals("第一句新歌歌词", beforeNotiUpdate.title)
        assertEquals("Afterlife-ILLENIUM", beforeNotiUpdate.artist)

        // 50ms 后新歌 MediaStyle 通知到达，立即触发重评估并收敛到真实歌名与歌手
        val songBHint = MediaNotificationHint(
            title = "Afterlife",
            text = "ILLENIUM - Ashes",
        )
        assertTrue(resolver.shouldReevaluateWithNotification(songBRaw, songBHint))

        val afterNotiUpdate = resolver.resolve(songBRaw, songBHint)
        assertTrue(afterNotiUpdate.isLyricBroadcast)
        assertEquals("Afterlife", afterNotiUpdate.title)
        assertEquals("ILLENIUM", afterNotiUpdate.artist)
    }

    @Test
    fun introCleanFrameAnchorsSubsequentLyricFramesWithoutNotification() {
        val resolver = LyricsBroadcastMetadataResolver()

        val intro = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "一诺为家",
                artist = "铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = 233822L,
            ),
            notificationHint = null,
        )
        assertFalse(intro.isLyricBroadcast)
        assertEquals("一诺为家", intro.title)
        assertEquals("铁痕电台-MSR/Miaa", intro.artist)

        val lyricFrame = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "夜再长哟 一点火也照万家",
                artist = "一诺为家-铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = 233822L,
            ),
            notificationHint = null,
        )
        assertTrue(lyricFrame.isLyricBroadcast)
        assertEquals("一诺为家", lyricFrame.title)
        assertEquals("铁痕电台-MSR/Miaa", lyricFrame.artist)
    }

    @Test
    fun oscillationWithoutNotificationSplitsUnspacedHyphenForKnownApp() {
        val resolver = LyricsBroadcastMetadataResolver()
        val firstLyric = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "第一句歌词",
                artist = "Intro - Acoustic-铁痕电台-MSR/Miaa",
                album = "非同名专辑",
                duration = 210000L,
            ),
            notificationHint = null,
        )
        assertFalse(firstLyric.isLyricBroadcast)

        // 第二句不同歌词到达，确认处于外发歌词振荡，跳过带空格的 " - " 从无空格 '-' 处准确切分
        val secondLyric = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "第二句歌词",
                artist = "Intro - Acoustic-铁痕电台-MSR/Miaa",
                album = "非同名专辑",
                duration = 210000L,
            ),
            notificationHint = null,
        )
        assertTrue(secondLyric.isLyricBroadcast)
        assertEquals("Intro - Acoustic", secondLyric.title)
        assertEquals("铁痕电台-MSR/Miaa", secondLyric.artist)
    }

    @Test
    fun normalTracksWithHyphenatedArtistsOrTitlesAreNeverBroken() {
        val resolver = LyricsBroadcastMetadataResolver()

        val netease = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.netease.cloudmusic",
                title = "何日重到苏澜桥",
                artist = "泠鸢yousa",
                album = "",
                duration = 220000L,
            ),
            notificationHint = MediaNotificationHint(
                title = "何日重到苏澜桥",
                text = "泠鸢yousa - 何日重到苏澜桥",
            ),
        )
        assertFalse(netease.isLyricBroadcast)
        assertEquals("何日重到苏澜桥", netease.title)
        assertEquals("泠鸢yousa", netease.artist)

        val hyphenArtist = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "Song - Remix",
                artist = "Jay-Z",
                album = "Album",
                duration = 200000L,
            ),
            notificationHint = MediaNotificationHint(
                title = "Song - Remix",
                text = "Jay-Z - Album",
            ),
        )
        assertFalse(hyphenArtist.isLyricBroadcast)
        assertEquals("Song - Remix", hyphenArtist.title)
        assertEquals("Jay-Z", hyphenArtist.artist)
    }

    @Test
    fun thirdPartyAppRequiresNotificationArtistMatchAndSkipsOscillationHeuristic() {
        val resolver = LyricsBroadcastMetadataResolver()

        val first = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.spotify.music",
                title = "Episode Part 1",
                artist = "Show-Host",
                album = "Podcast",
                duration = 300000L,
            ),
            notificationHint = null,
        )
        val second = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.spotify.music",
                title = "Episode Part 2",
                artist = "Show-Host",
                album = "Podcast",
                duration = 300000L,
            ),
            notificationHint = null,
        )

        assertFalse(first.isLyricBroadcast)
        assertFalse(second.isLyricBroadcast)
        assertEquals("Episode Part 2", second.title)
        assertEquals("Show-Host", second.artist)
    }

    @Test
    fun durationUpdateDoesNotBreakActiveLyricLock() {
        val resolver = LyricsBroadcastMetadataResolver()
        val hint = MediaNotificationHint(
            title = "一诺为家",
            text = "铁痕电台-MSR/Miaa - 一诺为家",
        )

        val initial = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "夜再长哟 一点火也照万家",
                artist = "一诺为家-铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = -1L,
            ),
            notificationHint = hint,
        )
        assertTrue(initial.isLyricBroadcast)

        // 即使后续通知已被划掉，且 duration 从 -1 更新为 233822，仍应持续保持同一把锁
        val updatedDuration = resolver.resolve(
            raw = RawTrackMetadata(
                appId = "com.tencent.qqmusic",
                title = "一诺为家",
                artist = "一诺为家-铁痕电台-MSR/Miaa",
                album = "一诺为家",
                duration = 233822L,
            ),
            notificationHint = null,
        )
        assertTrue(updatedDuration.isLyricBroadcast)
        assertEquals("一诺为家", updatedDuration.title)
        assertEquals("铁痕电台-MSR/Miaa", updatedDuration.artist)
    }
}
