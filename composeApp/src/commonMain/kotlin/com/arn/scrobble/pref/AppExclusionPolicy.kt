package com.arn.scrobble.pref

import com.arn.scrobble.utils.Stuff

/**
 * 跨平台应用排除判定策略。
 *
 * 排除规则的优先级高于白名单（allowedPackages）与自动检测（autoDetectApps），
 * 用于防止已内置听歌上报的自有播放器（如 LiMusic）被 Pano Scrobbler 重复记录。
 */
object AppExclusionPolicy {

    /**
     * 规范化用户手动输入的包名或桌面端 AppId。
     */
    fun normalizePackageIdInput(raw: String): String? =
        raw.trim().takeIf { it.isNotEmpty() }

    /**
     * 判断指定应用是否命中强制排除规则。
     *
     * @param rawAppId 平台原始包名或进程/会话 AppId
     * @param excludeLiMusic 是否开启默认排除 LiMusic（com.watch.limusic）
     * @param excludedPackages 用户自定义排除的应用包名或 AppId 集合
     * @param normalizedAppId 经平台规范化后的 AppId（桌面端用于 MPRIS/Chromium 实例归一化）
     */
    fun isAppExcluded(
        rawAppId: String,
        excludeLiMusic: Boolean,
        excludedPackages: Set<String>,
        normalizedAppId: String = rawAppId,
    ): Boolean {
        if (excludeLiMusic &&
            (rawAppId.trim().equals(Stuff.PACKAGE_LIMUSIC, ignoreCase = true) ||
                    normalizedAppId.trim().equals(Stuff.PACKAGE_LIMUSIC, ignoreCase = true))
        ) {
            return true
        }

        return rawAppId in excludedPackages || normalizedAppId in excludedPackages
    }

    /**
     * 统一计算某应用是否允许被监听并上报听歌记录。
     */
    fun shouldScrobbleApp(
        scrobblerEnabled: Boolean,
        rawAppId: String,
        normalizedAppId: String = rawAppId,
        excludeLiMusic: Boolean,
        excludedPackages: Set<String>,
        allowedPackages: Set<String>,
        autoDetectAllowed: Boolean,
    ): Boolean {
        if (!scrobblerEnabled) return false

        // 排除列表与自有播放器开关具有最高拦截优先级，优先于白名单与自动检测
        if (isAppExcluded(rawAppId, excludeLiMusic, excludedPackages, normalizedAppId)) {
            return false
        }

        return normalizedAppId in allowedPackages || rawAppId in allowedPackages || autoDetectAllowed
    }
}
