package com.arn.scrobble.media

import android.annotation.SuppressLint
import android.app.Notification
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager.OnActiveSessionsChangedListener
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import co.touchlab.kermit.Logger
import com.arn.scrobble.BuildKonfig
import com.arn.scrobble.media.PlayerActions.love
import com.arn.scrobble.media.PlayerActions.unlove
import com.arn.scrobble.pref.AppExclusionPolicy
import com.arn.scrobble.utils.AndroidStuff
import com.arn.scrobble.utils.AndroidStuff.dump
import com.arn.scrobble.utils.AndroidStuff.toast
import com.arn.scrobble.utils.PanoNotifications
import com.arn.scrobble.utils.PlatformStuff
import com.arn.scrobble.utils.Stuff
import com.arn.scrobble.utils.Stuff.stateInWithCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import pano_scrobbler.composeapp.generated.resources.Res
import pano_scrobbler.composeapp.generated.resources.mute
import pano_scrobbler.composeapp.generated.resources.skip
import java.util.Objects

class SessListener(
    scope: CoroutineScope,
    scrobbleQueue: ScrobbleQueue,
) : MediaListener(scope, scrobbleQueue), OnActiveSessionsChangedListener {

    private val audioManager by lazy {
        AndroidStuff.applicationContext.getSystemService(AudioManager::class.java)!!
    }

    override val notifyTimelineUpdates = true
    private val mainPrefs = PlatformStuff.mainPrefs
    private var platformControllers = emptyList<MediaController>()

    private val autoDetectApps =
        mainPrefs.data.stateInWithCache(scope) { it.autoDetectApps }

    private val autoDetectAppsNotiEnbled by lazy {
        PanoNotifications.isNotiChannelEnabled(Stuff.CHANNEL_NOTI_NEW_APP)
    }

    private val blockedPackages =
        mainPrefs.data.stateInWithCache(scope) { it.blockedPackages }

    private val excludeLiMusic =
        mainPrefs.data.stateInWithCache(scope) { it.excludeLiMusic }

    private val excludedPackages =
        mainPrefs.data.stateInWithCache(scope) { it.excludedPackages }

    private data class CachedMediaNotification(
        val sbnKey: String,
        val packageName: String,
        val sessionToken: MediaSession.Token?,
        val hint: MediaNotificationHint,
    )

    private val mediaNotiLock = Any()
    private val mediaNotiBySbnKey = LinkedHashMap<String, CachedMediaNotification>()

    init {
        scope.launch {
            combine(
                combine(
                    scrobblerEnabled, // also done in NLService
                    allowedPackages,
                    blockedPackages,
                    autoDetectApps,
                ) { scrobblerEnabled, allowed, blocked, autoDetect ->
                    Objects.hash(scrobblerEnabled, allowed, blocked, autoDetect)
                },
                combine(
                    excludeLiMusic,
                    excludedPackages,
                ) { excludeLi, excluded ->
                    Objects.hash(excludeLi, excluded)
                }
            ) { baseHash, exclusionHash ->
                Objects.hash(baseHash, exclusionHash)
            }
                .distinctUntilChanged()
                .collect {
                    onActiveSessionsChanged(platformControllers)
                    val tokensToKeep = sessionTrackers
                        .filter { (k, v) ->
                            shouldScrobble(v.trackInfo.appId)
                        }
                        .keys
                    removeSessions(tokensToKeep)
                }
        }
    }

    override fun shouldScrobble(rawAppId: String): Boolean {
        return AppExclusionPolicy.shouldScrobbleApp(
            scrobblerEnabled = scrobblerEnabled.value,
            rawAppId = rawAppId,
            excludeLiMusic = excludeLiMusic.value,
            excludedPackages = excludedPackages.value,
            allowedPackages = allowedPackages.value,
            autoDetectAllowed = autoDetectApps.value &&
                    rawAppId !in blockedPackages.value &&
                    autoDetectAppsNotiEnbled,
        )
    }

    fun isAppAllowListed(appId: String): Boolean {
        return appId in allowedPackages.value
    }

    /**
     * 在监听启动时从当前活跃通知预热 MediaStyle 通知缓存，
     * 避免先于本次监听起播的曲目（例如 QQ 音乐已在广播歌词）首轮缺少真实歌名锚点。
     */
    fun seedActiveMediaNotifications(notifications: Array<StatusBarNotification>?) {
        notifications ?: return
        synchronized(mediaNotiLock) {
            mediaNotiBySbnKey.clear()
            notifications.forEach { sbn ->
                val cached = extractMediaNotification(sbn)
                if (cached != null) {
                    mediaNotiBySbnKey[cached.sbnKey] = cached
                }
            }
        }
    }

    fun onMediaStyleNotificationPosted(sbn: StatusBarNotification) {
        val cached = extractMediaNotification(sbn)
        if (cached == null) {
            synchronized(mediaNotiLock) {
                mediaNotiBySbnKey.remove(sbn.key)
            }
            return
        }

        synchronized(mediaNotiLock) {
            // 移除再写入以维持最近更新顺序，便于同包名无 Token 回退时命中最新通知
            mediaNotiBySbnKey.remove(cached.sbnKey)
            mediaNotiBySbnKey[cached.sbnKey] = cached
        }

        val cachedToken = cached.sessionToken
        val trackersToCheck = synchronized(this) {
            sessionTrackers.values
                .filterIsInstance<AndroidSessionTracker>()
                .filter { tracker ->
                    (cachedToken != null && tracker.matchesSessionToken(cachedToken)) ||
                        tracker.trackInfo.appId == cached.packageName
                }
        }

        if (trackersToCheck.isEmpty()) return

        scope.launch {
            trackersToCheck.forEach { tracker ->
                tracker.reevaluateMetadataIfNeeded(cached.hint)
            }
        }
    }

    fun onMediaStyleNotificationRemoved(sbn: StatusBarNotification) {
        synchronized(mediaNotiLock) {
            mediaNotiBySbnKey.remove(sbn.key)
        }
    }

    private fun findNotificationHint(
        packageName: String,
        token: MediaSession.Token,
    ): MediaNotificationHint? {
        synchronized(mediaNotiLock) {
            val entries = mediaNotiBySbnKey.values.toList()
            for (i in entries.indices.reversed()) {
                if (entries[i].sessionToken == token) {
                    return entries[i].hint
                }
            }
            for (i in entries.indices.reversed()) {
                if (entries[i].packageName == packageName) {
                    return entries[i].hint
                }
            }
            return null
        }
    }

    private fun extractMediaNotification(sbn: StatusBarNotification): CachedMediaNotification? {
        val extras = sbn.notification?.extras ?: return null
        val token = extras.getMediaSessionTokenCompat()
        val isMediaStyle = token != null ||
            extras.getString(Notification.EXTRA_TEMPLATE) == Notification.MediaStyle::class.java.name
        if (!isMediaStyle) return null

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isEmpty()) return null

        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        return CachedMediaNotification(
            sbnKey = sbn.key,
            packageName = sbn.packageName,
            sessionToken = token,
            hint = MediaNotificationHint(title = title, text = text),
        )
    }

    private fun Bundle.getMediaSessionTokenCompat(): MediaSession.Token? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelable(Notification.EXTRA_MEDIA_SESSION)
        }
    }

    @Synchronized
    override fun onActiveSessionsChanged(controllers: List<MediaController>?) {

        Logger.i {
            "controllers: " + controllers?.joinToString {
                "${it.packageName}|${it.tagCompat}@" + it.sessionToken.hashCode().toHexString()
            }
        }

        if (controllers == null)
            return

        this.platformControllers = controllers

        if (!scrobblerEnabled.value)
            return

        val controllersFiltered = controllers.mapNotNull {
            if (shouldScrobble(it.packageName) &&
                it.sessionToken !in sessionTrackers
            )
                MediaController(AndroidStuff.applicationContext, it.sessionToken)
            else null
        }

//        val tokens = mutableSetOf<MediaSession.Token>()
        for (controller in controllersFiltered) {
//            if (shouldScrobble(controller.packageName)) {
//                tokens.add(controller.sessionToken) // Only add tokens that we don't already have.
//                if (controller.sessionToken !in controllersMap) {

            val appId = controller.packageName
            val sessionId = controller.tagCompat

            val notiKey = "$appId|$sessionId"

            val playingTrackInfo = createTrackInfo(controller.packageName, notiKey)

            val sessionTracker = AndroidSessionTracker(controller, playingTrackInfo)

            sessionTrackers[controller.sessionToken] = sessionTracker
        }

        // Now remove old sessions that are no longer active.
//        removeSessions(tokens)
    }

    override fun isMediaPlaying() = platformControllers.any { it.isMediaPlaying() }

    private val MediaController.tagCompat
        @SuppressLint("NewApi")
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> tag
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1 -> tag
            else -> "greylist-max-o"
        }

    override fun mute(hash: Int) {
        // if pano didnt mute this, dont unmute later
        if (mutedHash == null && audioManager.isStreamMute(AudioManager.STREAM_MUSIC))
            return

        val tracker = findTrackerByHash(hash)
        if (tracker != null) {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_MUTE,
                0
            )
            Logger.i { "mute: done" }

            mutedHash = hash
            tracker.isMuted = true

            scope.launch(Dispatchers.Main) {
                AndroidStuff.applicationContext.toast(getString(Res.string.mute))
            }
        }
    }

    override fun unmute(clearMutedHash: Boolean) {
        if (mutedHash != null) {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_UNMUTE,
                0
            )
            Logger.i { "unmute: done" }

            val tracker = findTrackerByHash(mutedHash!!)
            tracker?.isMuted = false

            if (clearMutedHash)
                mutedHash = null
        }
    }


    //        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
    // MediaController.getTag() exists on Android 10 and lower but is marked as @hide

    private fun MediaController.isMediaPlaying() =
        playbackState?.state in arrayOf(
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING
        ) && !metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrEmpty()

    inner class AndroidSessionTracker(
        private val controller: MediaController,
        trackInfo: PlayingTrackInfo,
    ) : SessionTracker(controller.sessionToken, trackInfo) {

        // 必须在 callback.init 触发首帧 onMetadataChanged 前完成初始化
        private val lyricMetadataResolver = LyricsBroadcastMetadataResolver()
        private var lastRawTrackMetadata: RawTrackMetadata? = null

        fun matchesSessionToken(token: MediaSession.Token): Boolean =
            controller.sessionToken == token

        fun reevaluateMetadataIfNeeded(hint: MediaNotificationHint) {
            val currentMetadata = synchronized(callback) {
                val raw = lastRawTrackMetadata
                if (raw != null && lyricMetadataResolver.shouldReevaluateWithNotification(raw, hint)) {
                    controller.metadata
                } else {
                    null
                }
            }
            if (currentMetadata != null) {
                callback.onMetadataChanged(currentMetadata)
            }
        }

        override fun skip() {
            controller.transportControls.skipToNext()

            scope.launch(Dispatchers.Main) {
                AndroidStuff.applicationContext.toast(getString(Res.string.skip))
            }
        }

        override fun love() {
            controller.love()
        }

        override fun unlove() {
            controller.unlove()
        }

        override fun stop() {
            pause()
            synchronized(callback) {
                lyricMetadataResolver.reset()
                lastRawTrackMetadata = null
            }
            controller.unregisterCallback(callback)
        }

        override fun onBeforeScrobble() {
            if (trackInfo.appId !in allowedPackages.value) {
                scope.launch {
                    PanoNotifications.notifyAppDetected(
                        trackInfo.appId,
                        PlatformStuff.loadApplicationLabel(trackInfo.appId)
                    )
                }
            }
        }

        val callback = object : MediaController.Callback() {

            init {
                controller.registerCallback(this)
                onPlaybackStateChanged(controller.playbackState)
                onMetadataChanged(controller.metadata)

                if (BuildKonfig.DEBUG) {
                    onExtrasChanged(controller.extras)
                    onAudioInfoChanged(controller.playbackInfo)
                }
            }

            @Synchronized
            override fun onMetadataChanged(metadata: MediaMetadata?) {
                metadata ?: return

//            if (BuildKonfig.DEBUG)
//                metadata.dump()

                val (rawMetadataInfo, ignoreScrobble) = transformMediaMetadata(trackInfo, metadata)
                val rawTrackMeta = RawTrackMetadata(
                    appId = trackInfo.appId,
                    title = rawMetadataInfo.title,
                    artist = rawMetadataInfo.artist,
                    album = rawMetadataInfo.album,
                    duration = rawMetadataInfo.duration,
                )
                lastRawTrackMetadata = rawTrackMeta

                val notificationHint = findNotificationHint(trackInfo.appId, controller.sessionToken)
                val resolved = lyricMetadataResolver.resolve(rawTrackMeta, notificationHint)

                val resolvedMetadataInfo = if (resolved.isLyricBroadcast) {
                    if (resolved.title != trackInfo.origTitle || resolved.artist != trackInfo.origArtist) {
                        Logger.i {
                            "resolved lyric broadcast (${trackInfo.appId}): " +
                                "${resolved.artist} - ${resolved.title} [rawTitle=${rawMetadataInfo.title}]"
                        }
                    }
                    rawMetadataInfo.copy(
                        title = resolved.title,
                        artist = resolved.artist,
                    )
                } else {
                    rawMetadataInfo
                }

                metadataChanged(resolvedMetadataInfo, ignoreScrobble)
            }

            @Synchronized
            override fun onPlaybackStateChanged(state: PlaybackState?) {
                state ?: return

                val (playbackInfo, ignoreScrobble) = transformPlaybackState(
                    trackInfo,
                    state,
                    scrobbleSpotifyRemote.value
                )

                playbackStateChanged(playbackInfo, ignoreScrobble)
            }

            override fun onSessionDestroyed() {
                Logger.d { "onSessionDestroyed ${trackInfo.appId}" }
                stop()
                sessionTrackers.remove(controller.sessionToken)
            }

            override fun onExtrasChanged(extras: Bundle?) {
                Logger.d { "extras updated ${trackInfo.appId}: ${extras.dump()}" }
            }

            override fun onSessionEvent(event: String, extras: Bundle?) {
                Logger.d { "onSessionEvent ${trackInfo.appId}: $event ${extras.dump()}" }
            }

            override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) {
                Logger.d { "audioinfo updated ${trackInfo.appId}: $info" }
            }
        }
    }
}
