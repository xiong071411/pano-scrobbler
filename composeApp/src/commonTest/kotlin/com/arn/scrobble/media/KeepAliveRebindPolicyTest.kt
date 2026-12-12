package com.arn.scrobble.media

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [KeepAliveRebindPolicy] 单元测试，覆盖设置串解析兼容性及指数退避重绑决策。
 */
class KeepAliveRebindPolicyTest {

    private val pkg = "com.arn.scrobble"
    private val accessibilityCls = "com.arn.scrobble.media.KeepAliveAccessibilityService"
    private val nlsCls = "com.arn.scrobble.media.NLService"

    @Test
    fun parsesAccessibilityAndNotificationListenerFormats() {
        // 完整类名与冒号分隔的多组件列表
        val fullList = "com.example.other/.Service:$pkg/$accessibilityCls:com.third/com.third.Svc"
        assertTrue(
            KeepAliveRebindPolicy.isAccessibilityServiceEnabled(fullList, pkg, accessibilityCls),
        )

        // Android 系统常见的 pkg/.RelativeClass 简写格式
        val shortFormat = "$pkg/.media.KeepAliveAccessibilityService"
        assertTrue(
            KeepAliveRebindPolicy.isAccessibilityServiceEnabled(shortFormat, pkg, accessibilityCls),
        )
        assertTrue(
            KeepAliveRebindPolicy.isNotificationListenerEnabled(
                "com.oplus.deepthinker/com.oplus.deepthinker.Svc:$pkg/.media.NLService",
                pkg,
                nlsCls,
            ),
        )

        // 空值、空白及近似包名/类名不能误匹配
        assertFalse(KeepAliveRebindPolicy.isAccessibilityServiceEnabled(null, pkg, accessibilityCls))
        assertFalse(KeepAliveRebindPolicy.isAccessibilityServiceEnabled("   ", pkg, accessibilityCls))
        assertFalse(
            KeepAliveRebindPolicy.isAccessibilityServiceEnabled(
                "$pkg.clone/$accessibilityCls:$pkg/$accessibilityCls" + "Extra",
                pkg,
                accessibilityCls,
            ),
        )
        assertFalse(
            KeepAliveRebindPolicy.isNotificationListenerEnabled(
                "$pkg/$accessibilityCls",
                pkg,
                nlsCls,
            ),
        )
    }

    @Test
    fun respectsDisabledFlagsAndNlsConnectionState() {
        val policy = KeepAliveRebindPolicy()

        // NLService 已在线：不触发重绑
        assertFalse(
            policy.shouldTriggerRebind(
                scrobblerEnabled = true,
                nlsPermissionGranted = true,
                isNlsConnected = true,
                nowMs = 1_000L,
            ),
        )

        // 用户关闭了总开关：不触发重绑，且不推进冷却计数
        assertFalse(
            policy.shouldTriggerRebind(
                scrobblerEnabled = false,
                nlsPermissionGranted = true,
                isNlsConnected = false,
                nowMs = 2_000L,
            ),
        )

        // 缺少通知监听权限：不触发重绑，且不推进冷却计数
        assertFalse(
            policy.shouldTriggerRebind(
                scrobblerEnabled = true,
                nlsPermissionGranted = false,
                isNlsConnected = false,
                nowMs = 3_000L,
            ),
        )

        // 条件同时满足后：前两次未推进计数，本次仍可立即触发
        assertTrue(policy.canAttemptNow(4_000L))
        assertTrue(
            policy.shouldTriggerRebind(
                scrobblerEnabled = true,
                nlsPermissionGranted = true,
                isNlsConnected = false,
                nowMs = 4_000L,
            ),
        )
    }

    @Test
    fun appliesExponentialCooldownAndResetsAfterReconnect() {
        val policy = KeepAliveRebindPolicy()
        var now = 10_000L

        // 第 1 次掉线：立即触发，之后进入 60s 冷却
        assertTrue(policy.shouldTriggerRebind(true, true, false, now))
        assertFalse(policy.canAttemptNow(now + 59_999L))
        assertFalse(policy.shouldTriggerRebind(true, true, false, now + 59_999L))

        // 满 60s 后允许第 2 次触发，之后进入 120s 冷却
        now += 60_000L
        assertTrue(policy.canAttemptNow(now))
        assertTrue(policy.shouldTriggerRebind(true, true, false, now))
        assertFalse(policy.shouldTriggerRebind(true, true, false, now + 119_999L))

        // 满 120s 后允许第 3 次触发，之后进入 300s 冷却并保持封顶
        now += 120_000L
        assertTrue(policy.shouldTriggerRebind(true, true, false, now))
        assertFalse(policy.shouldTriggerRebind(true, true, false, now + 299_999L))

        // 满 300s 后允许第 4 次触发，后续冷却仍为 300s 封顶
        now += 300_000L
        assertTrue(policy.shouldTriggerRebind(true, true, false, now))
        assertFalse(policy.shouldTriggerRebind(true, true, false, now + 299_999L))
        assertTrue(policy.canAttemptNow(now + 300_000L))

        // 中途 NLService 恢复连接：应清零退避并在下一次意外断开时立即重绑
        assertFalse(policy.shouldTriggerRebind(true, true, true, now + 1_000L))
        assertTrue(policy.canAttemptNow(now + 2_000L))
        assertTrue(policy.shouldTriggerRebind(true, true, false, now + 2_000L))

        // reset() 后恢复初始可立即触发状态
        policy.reset()
        assertTrue(policy.canAttemptNow(now + 3_000L))
    }
}
