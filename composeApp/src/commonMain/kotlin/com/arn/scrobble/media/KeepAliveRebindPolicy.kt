package com.arn.scrobble.media

/**
 * 手机端“无障碍保活”重绑决策与系统设置解析器（纯 Kotlin 逻辑，无 Android Framework 依赖）。
 *
 * 职责：
 * 1. 当 `NLService`（通知监听服务）被国产 ROM 后台限制或系统策略断开时，结合总开关、通知监听权限状态
 *    与当前连接标志，按指数退避冷却阶梯判断是否应触发 `NotificationListenerService.requestRebind()`；
 * 2. 兼容不同 Android 版本 / OEM 在 `Settings.Secure` 中保存的完整类名或简写类名格式，准确识别
 *    无障碍服务与通知监听服务是否已授权开启。
 */
class KeepAliveRebindPolicy(
    private val cooldownStepsMs: List<Long> = DEFAULT_COOLDOWN_STEPS_MS,
) {
    private var lastAttemptMs: Long = Long.MIN_VALUE
    private var consecutiveAttempts: Int = 0

    init {
        require(cooldownStepsMs.isNotEmpty()) { "cooldownStepsMs must not be empty" }
    }

    /**
     * 在确认 `NLService` 已连接时调用，清零连续重试计数并重置冷却基准时间，
     * 保证后续若再次发生掉线能够立即触发首次拉起。
     */
    @Synchronized
    fun onNlsConnected() {
        consecutiveAttempts = 0
        lastAttemptMs = Long.MIN_VALUE
    }

    /**
     * 供无障碍事件热路径做的纯内存快速冷却检查（只读判断，不修改退避计数）。
     */
    @Synchronized
    fun canAttemptNow(nowMs: Long): Boolean {
        if (consecutiveAttempts <= 0 || lastAttemptMs == Long.MIN_VALUE) {
            return true
        }
        val elapsedMs = nowMs - lastAttemptMs
        return elapsedMs >= currentCooldownMs()
    }

    /**
     * 综合当前总开关、通知监听权限、在线状态与退避冷却，决定本次是否允许执行 `requestRebind`。
     *
     * 规则：
     * - `NLService` 在线时重置状态并返回 `false`；
     * - 用户关闭了记录总开关或未授出通知使用权时返回 `false`（不推进退避计数）；
     * - 冷却期未满时返回 `false`；
     * - 允许触发时记录时间戳并递增连续重试计数。
     */
    @Synchronized
    fun shouldTriggerRebind(
        scrobblerEnabled: Boolean,
        nlsPermissionGranted: Boolean,
        isNlsConnected: Boolean,
        nowMs: Long,
    ): Boolean {
        if (isNlsConnected) {
            onNlsConnected()
            return false
        }
        if (!scrobblerEnabled || !nlsPermissionGranted) {
            return false
        }
        if (!canAttemptNow(nowMs)) {
            return false
        }
        lastAttemptMs = nowMs
        consecutiveAttempts++
        return true
    }

    /** 重置内部状态（用于服务销毁清理或测试初始化）。 */
    @Synchronized
    fun reset() {
        consecutiveAttempts = 0
        lastAttemptMs = Long.MIN_VALUE
    }

    private fun currentCooldownMs(): Long {
        if (consecutiveAttempts <= 0) return 0L
        val idx = (consecutiveAttempts - 1).coerceAtMost(cooldownStepsMs.lastIndex)
        return cooldownStepsMs[idx]
    }

    companion object {
        /** 默认退避冷却阶梯：首次立即触发，未恢复时依次冷却 60s -> 120s -> 300s 封顶，控制唤醒功耗。 */
        val DEFAULT_COOLDOWN_STEPS_MS: List<Long> = listOf(60_000L, 120_000L, 300_000L)

        /**
         * 判断系统 `enabled_accessibility_services` 设置串中是否包含目标无障碍服务。
         * 同时兼容 `pkg/pkg.Cls` 完整形式与 `pkg/.Cls` 简写形式。
         */
        fun isAccessibilityServiceEnabled(
            enabledServicesRaw: String?,
            packageName: String,
            serviceClassName: String,
        ): Boolean = isComponentEnabledInSetting(enabledServicesRaw, packageName, serviceClassName)

        /**
         * 判断系统 `enabled_notification_listeners` 设置串中是否包含目标通知监听服务。
         * 同时兼容 `pkg/pkg.Cls` 完整形式与 `pkg/.Cls` 简写形式。
         */
        fun isNotificationListenerEnabled(
            enabledListenersRaw: String?,
            packageName: String,
            serviceClassName: String,
        ): Boolean = isComponentEnabledInSetting(enabledListenersRaw, packageName, serviceClassName)

        private fun isComponentEnabledInSetting(
            rawSettingValue: String?,
            packageName: String,
            serviceClassName: String,
        ): Boolean {
            val pkg = packageName.trim()
            val cls = serviceClassName.trim()
            if (rawSettingValue.isNullOrBlank() || pkg.isEmpty() || cls.isEmpty()) {
                return false
            }

            val fullName = "$pkg/$cls"
            val shortName = if (cls.startsWith("$pkg.")) {
                "$pkg/.${cls.removePrefix("$pkg.")}"
            } else {
                null
            }

            return rawSettingValue
                .split(':')
                .any { entry ->
                    val trimmed = entry.trim()
                    trimmed == fullName || (shortName != null && trimmed == shortName)
                }
        }
    }
}
