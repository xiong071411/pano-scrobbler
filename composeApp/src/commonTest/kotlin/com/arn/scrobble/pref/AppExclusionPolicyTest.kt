package com.arn.scrobble.pref

import com.arn.scrobble.utils.Stuff
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 验证 LiMusic 默认排除及通用应用排除策略在多端的一致性。 */
class AppExclusionPolicyTest {

    @Test
    fun normalizePackageIdInputTrimsAndRejectsBlank() {
        assertNull(AppExclusionPolicy.normalizePackageIdInput(""))
        assertNull(AppExclusionPolicy.normalizePackageIdInput("   "))
        assertEquals("com.watch.limusic", AppExclusionPolicy.normalizePackageIdInput("  com.watch.limusic "))
        assertEquals("QningMusic.exe", AppExclusionPolicy.normalizePackageIdInput(" QningMusic.exe "))
    }

    @Test
    fun excludeLiMusicDefaultOverridesAllowedAndAutoDetect() {
        // 默认开启 excludeLiMusic，即使已加入白名单或开启自动识别也必须拒绝记录
        assertFalse(
            AppExclusionPolicy.shouldScrobbleApp(
                scrobblerEnabled = true,
                rawAppId = Stuff.PACKAGE_LIMUSIC,
                normalizedAppId = Stuff.PACKAGE_LIMUSIC,
                excludeLiMusic = true,
                excludedPackages = emptySet(),
                allowedPackages = setOf(Stuff.PACKAGE_LIMUSIC),
                autoDetectAllowed = true,
            )
        )

        // 大小写或前后空白差异同样应命中内置排除规则
        assertTrue(
            AppExclusionPolicy.isAppExcluded(
                rawAppId = " com.watch.LiMusic ",
                excludeLiMusic = true,
                excludedPackages = emptySet(),
            )
        )
    }

    @Test
    fun disablingExcludeLiMusicRestoresNormalAllowRules() {
        assertTrue(
            AppExclusionPolicy.shouldScrobbleApp(
                scrobblerEnabled = true,
                rawAppId = Stuff.PACKAGE_LIMUSIC,
                normalizedAppId = Stuff.PACKAGE_LIMUSIC,
                excludeLiMusic = false,
                excludedPackages = emptySet(),
                allowedPackages = setOf(Stuff.PACKAGE_LIMUSIC),
                autoDetectAllowed = false,
            )
        )

        // 若手动加入了自定义排除列表，即便关掉 LiMusic 专有开关也应继续排除
        assertFalse(
            AppExclusionPolicy.shouldScrobbleApp(
                scrobblerEnabled = true,
                rawAppId = Stuff.PACKAGE_LIMUSIC,
                normalizedAppId = Stuff.PACKAGE_LIMUSIC,
                excludeLiMusic = false,
                excludedPackages = setOf(Stuff.PACKAGE_LIMUSIC),
                allowedPackages = setOf(Stuff.PACKAGE_LIMUSIC),
                autoDetectAllowed = true,
            )
        )
    }

    @Test
    fun customExcludedPackagesMatchNormalizedDesktopAppId() {
        val excluded = setOf("QningMusic.exe", "com.example.player")

        assertFalse(
            AppExclusionPolicy.shouldScrobbleApp(
                scrobblerEnabled = true,
                rawAppId = "qningmusic.exe",
                normalizedAppId = "QningMusic.exe",
                excludeLiMusic = false,
                excludedPackages = excluded,
                allowedPackages = setOf("QningMusic.exe"),
                autoDetectAllowed = true,
            )
        )

        // 未被排除的应用仍遵循 allowedPackages 与 autoDetectAllowed 规则
        assertTrue(
            AppExclusionPolicy.shouldScrobbleApp(
                scrobblerEnabled = true,
                rawAppId = "com.spotify.music",
                normalizedAppId = "com.spotify.music",
                excludeLiMusic = true,
                excludedPackages = excluded,
                allowedPackages = emptySet(),
                autoDetectAllowed = true,
            )
        )
        assertFalse(
            AppExclusionPolicy.shouldScrobbleApp(
                scrobblerEnabled = true,
                rawAppId = "com.spotify.music",
                normalizedAppId = "com.spotify.music",
                excludeLiMusic = true,
                excludedPackages = excluded,
                allowedPackages = emptySet(),
                autoDetectAllowed = false,
            )
        )
        assertFalse(
            AppExclusionPolicy.shouldScrobbleApp(
                scrobblerEnabled = false,
                rawAppId = "com.spotify.music",
                normalizedAppId = "com.spotify.music",
                excludeLiMusic = false,
                excludedPackages = emptySet(),
                allowedPackages = setOf("com.spotify.music"),
                autoDetectAllowed = true,
            )
        )
    }
}
