package com.arn.scrobble.media

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.accessibility.AccessibilityEvent
import co.touchlab.kermit.Logger
import com.arn.scrobble.utils.PlatformStuff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 可选的无障碍后台保活服务（运行在 `:bgScrobbler` 后台进程）。
 *
 * 作用机制与低功耗约束：
 * 1. 不申请读取窗口内容权限（`canRetrieveWindowContent=false`），仅订阅带 5 秒节流的窗口切换事件；
 * 2. 当系统绑定的无障碍服务提升 `:bgScrobbler` 进程优先级后，可防止国产 ROM 墓碑机制直接冻结后台进程；
 * 3. 在服务连上及窗口切换时检查同进程的 [NLService.isListenerConnected]，若通知监听服务意外断开且用户未关闭
 *    听歌记录总开关，则按 [KeepAliveRebindPolicy] 的冷却退避策略调用 `NotificationListenerService.requestRebind()` 拉起恢复。
 */
class KeepAliveAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rebindPolicy = KeepAliveRebindPolicy()
    private val rebindCheckInFlight = AtomicBoolean(false)

    override fun onServiceConnected() {
        super.onServiceConnected()
        Logger.i { "KeepAliveAccessibilityService connected" }
        if (rebindCheckInFlight.compareAndSet(false, true)) {
            serviceScope.launch {
                try {
                    // 延后短暂窗口再核验，避开开机阶段系统自动绑定 NLService 的正常时序
                    delay(INITIAL_CHECK_DELAY_MS)
                    checkAndRebindNlsIfNeeded("service_connected")
                } finally {
                    rebindCheckInFlight.set(false)
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 热路径：仅读取同进程 @Volatile 状态，在线时不做任何 I/O 或协程调度
        if (NLService.isListenerConnected) {
            rebindPolicy.onNlsConnected()
            return
        }

        val nowMs = SystemClock.elapsedRealtime()
        if (!rebindPolicy.canAttemptNow(nowMs)) {
            return
        }

        if (!rebindCheckInFlight.compareAndSet(false, true)) {
            return
        }

        serviceScope.launch {
            try {
                checkAndRebindNlsIfNeeded("window_state_changed")
            } finally {
                rebindCheckInFlight.set(false)
            }
        }
    }

    private suspend fun checkAndRebindNlsIfNeeded(trigger: String) {
        if (NLService.isListenerConnected) {
            rebindPolicy.onNlsConnected()
            return
        }

        val scrobblerEnabled = try {
            PlatformStuff.mainPrefs.data.map { it.scrobblerEnabled }.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "KeepAliveAccessibilityService failed to read scrobblerEnabled" }
            return
        }

        val enabledListenersRaw = try {
            Settings.Secure.getString(contentResolver, ENABLED_NOTIFICATION_LISTENERS_KEY)
        } catch (e: SecurityException) {
            Logger.w(e) { "KeepAliveAccessibilityService cannot read enabled_notification_listeners" }
            return
        }

        val nlsPermissionGranted = KeepAliveRebindPolicy.isNotificationListenerEnabled(
            enabledListenersRaw = enabledListenersRaw,
            packageName = packageName,
            serviceClassName = NLService::class.java.name,
        )

        val shouldRebind = rebindPolicy.shouldTriggerRebind(
            scrobblerEnabled = scrobblerEnabled,
            nlsPermissionGranted = nlsPermissionGranted,
            isNlsConnected = NLService.isListenerConnected,
            nowMs = SystemClock.elapsedRealtime(),
        )
        if (!shouldRebind) return

        try {
            NotificationListenerService.requestRebind(
                ComponentName(this, NLService::class.java)
            )
            Logger.i { "KeepAliveAccessibilityService requested NLService rebind (trigger=$trigger)" }
        } catch (e: SecurityException) {
            Logger.w(e) { "KeepAliveAccessibilityService requestRebind denied" }
        } catch (e: IllegalStateException) {
            Logger.w(e) { "KeepAliveAccessibilityService requestRebind illegal state" }
        } catch (e: Exception) {
            Logger.w(e) { "KeepAliveAccessibilityService requestRebind failed" }
        }
    }

    override fun onInterrupt() {
        Logger.d { "KeepAliveAccessibilityService interrupted" }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Logger.i { "KeepAliveAccessibilityService unbound" }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        Logger.i { "KeepAliveAccessibilityService destroyed" }
        serviceScope.cancel()
        rebindPolicy.reset()
        super.onDestroy()
    }

    private companion object {
        private const val INITIAL_CHECK_DELAY_MS = 1_500L
        private const val ENABLED_NOTIFICATION_LISTENERS_KEY = "enabled_notification_listeners"
    }
}
