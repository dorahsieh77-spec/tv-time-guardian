package com.tvguardian.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.tvguardian.app.data.GuardPrefs
import com.tvguardian.app.model.ActiveLockMode
import com.tvguardian.app.model.NowPlayingSnapshot
import com.tvguardian.app.model.ShortsMode
import com.tvguardian.app.model.TimerScope
import com.tvguardian.app.model.WatchEntry
import com.tvguardian.app.telegram.TelegramBotController
import com.tvguardian.app.ui.LockScreenActivity
import com.tvguardian.app.ui.MainActivity
import com.tvguardian.app.ui.TvOverlays
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TvGuardService : Service() {

    companion object {
        private const val CHANNEL_ID = "tv_guardian_service"
        private const val NOTIF_ID = 1001

        @Volatile
        var instance: TvGuardService? = null
            private set

        fun start(context: Context) {
            val intent = Intent(context, TvGuardService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        private val SETTINGS_PACKAGES = setOf(
            "com.android.tv.settings",
            "com.android.settings"
        )

        private val DREAM_KEYWORDS = listOf(
            "backdrop",
            "dreams",
            "screensaver"
        )

        private val HDMI_OR_TV_KEYWORDS = listOf(
            "tvinput",
            "livetv",
            "tvcenter",
            "wwtv",
            "cltv",
            "inputplayer",
            "com.google.android.tv",
            "com.android.tv",
            "mediatek.tv",
            "mtk.tv",
            "hdmi",
            "dtv",
            "playtv",
            "tuner"
        )

        private val LAUNCHER_PACKAGES = setOf(
            "com.google.android.apps.tv.launcherx",
            "com.google.android.tvlauncher",
            "com.google.android.leanbacklauncher"
        )

        private val AD_TITLE_MARKERS = listOf(
            "廣告",
            "sponsored",
            "ad ·",
            "advertisement"
        )
    }

    lateinit var prefs: GuardPrefs
        private set

    lateinit var overlays: TvOverlays
        private set

    lateinit var botController: TelegramBotController
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastSnapshot = NowPlayingSnapshot()

    private var unsavedTvSeconds = 0
    private var unsavedYtSeconds = 0

    private var lastLoggedAppPkg = ""
    private var lastLoggedAppStartMs = 0L

    private var lastHandledShortKey = ""
    private var lastHandledShortMs = 0L

    private var youtubeOverlayDismissedByUser = false
    private var lastLockEnforceActivityMs = 0L
    private var lastCountElapsedMs = 0L

    private var audioMutedByLock = false
    private var savedMusicVolume = -1
    private var audioFocusRequest: AudioFocusRequest? = null

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var activeHdmiLabelFromSystem: String = ""
    private var hdmiLogThread: Thread? = null
    @Volatile
    private var hdmiLogRunning: Boolean = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    botController.nudgeReconnect()
                    mainHandler.post { tick() }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    flushCounters()
                    mainHandler.post { tick() }
                }
            }
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            try {
                tick()
            } catch (_: Exception) {
                // Never crash guardian loop
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = GuardPrefs(this)
        prefs.ensureDailyResetIfNeeded()

        overlays = TvOverlays(
            context = this,
            prefs = prefs,
            onDismissYoutubeLock = {
                youtubeOverlayDismissedByUser = true
                overlays.hideLockOverlay()
            },
            onKidRequestMoreTime = {
                handleKidRequestMoreTime()
            },
            onParentPinUnlocked = {
                handleParentPinUnlocked()
            },
            onPinBruteForceLocked = {
                botController.notifyParents("⚠️ 安全提醒：電視端連續輸入錯誤家長 PIN 碼 5 次，已自動鎖定 PIN 鍵盤 5 分鐘！")
            },
            onQuizChallengePassed = {
                handleQuizChallengePassed()
            },
            onQuizChallengeFailed = { correctCount, missedQ, correctAns ->
                handleQuizChallengeFailed(correctCount, missedQ, correctAns)
            }
        )

        botController = TelegramBotController(
            context = this,
            prefs = prefs,
            snapshotProvider = { lastSnapshot },
            onStateChanged = { applyStateImmediately() },
            onShowBroadcastMessage = { msg ->
                mainHandler.post {
                    overlays.showBroadcastMessage(msg)
                }
            }
        )

        startForegroundSelf()
        registerScreenReceiver()
        registerNetworkWatcher()

        botController.start()
        startHdmiInputWatcher()
        mainHandler.post(tickRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        botController.restartIfTokenChanged()
        applyStateImmediately()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        mainHandler.removeCallbacks(tickRunnable)
        flushCounters()
        restoreAudioIfNeeded()
        overlays.hideAll()
        stopHdmiInputWatcher()
        botController.stop()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun getCurrentSnapshot(): NowPlayingSnapshot = lastSnapshot

    fun showBroadcastPopup(text: String) {
        mainHandler.post {
            overlays.showBroadcastMessage(text)
        }
    }

    fun reloadBotConfig() {
        botController.restartIfTokenChanged()
    }

    fun applyStateImmediately() {
        mainHandler.post {
            flushCounters()
            youtubeOverlayDismissedByUser = false
            tick()
        }
    }

    fun onForegroundChanged(pkg: String, cls: String) {
        mainHandler.post {
            val lockMode = prefs.computeActiveLockMode()
        val isNowLocked = lockMode != ActiveLockMode.NONE
        if (isNowLocked && !prefs.wasLockedPersisted) {
            prefs.startNewLockRound()
        }
        if (prefs.wasLockedPersisted != isNowLocked) {
            prefs.wasLockedPersisted = isNowLocked
        }
            if (lockMode == ActiveLockMode.FULL_TV && pkg != packageName) {
                enforceFullTvLock()
            } else if (lockMode == ActiveLockMode.YOUTUBE_ONLY) {
                if (TvAccessibilityService.isYoutubePackage(pkg) ||
                    (prefs.protectSettingsWhileLocked && isSettingsPackage(pkg))
                ) {
                    youtubeOverlayDismissedByUser = false
                    enforceYoutubeLock()
                }
            }
        }
    }

    private fun startForegroundSelf() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "電視時間管家背景守護",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }

        val pending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("電視時間管家運作中")
            .setContentText("正在守護電視使用時間與 Telegram 遠端控制")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun registerScreenReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
    }

    private fun registerNetworkWatcher() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    botController.nudgeReconnect()
                }
            }
            networkCallback = cb
            cm.registerDefaultNetworkCallback(cb)
        } catch (_: Exception) {
            // Optional watcher
        }
    }

    private fun tick() {
        prefs.ensureDailyResetIfNeeded()
        val snapshot = captureSnapshot()
        lastSnapshot = snapshot

        val lockMode = prefs.computeActiveLockMode()
        val isNowLocked = lockMode != ActiveLockMode.NONE
        if (isNowLocked && !prefs.wasLockedPersisted) {
            prefs.startNewLockRound()
        }
        if (prefs.wasLockedPersisted != isNowLocked) {
            prefs.wasLockedPersisted = isNowLocked
        }

        // 1. Handle lock enforcement first
        when (lockMode) {
            ActiveLockMode.FULL_TV -> {
                lastCountElapsedMs = 0L
                overlays.updateBonusCountdown(null)
                enforceFullTvLock()
                return
            }
            ActiveLockMode.YOUTUBE_ONLY -> {
                restoreAudioIfNeeded()
                LockScreenActivity.finishIfActive()
                val blockedPkg = snapshot.isYoutube ||
                    (prefs.protectSettingsWhileLocked && isSettingsPackage(snapshot.foregroundPackage))
                if (blockedPkg) {
                    youtubeOverlayDismissedByUser = false
                    overlays.updateBonusCountdown(null)
                    enforceYoutubeLock()
                } else if (youtubeOverlayDismissedByUser) {
                    overlays.hideLockOverlay()
                }
            }
            ActiveLockMode.NONE -> {
                restoreAudioIfNeeded()
                overlays.hideLockOverlay()
                LockScreenActivity.finishIfActive()
                TvAccessibilityService.clearIfPackage(packageName)
                youtubeOverlayDismissedByUser = false
            }
        }

        // 2. If screen off or screensaver or inside our own visible UI, do not count
        val ownUiVisible = MainActivity.isResumed || LockScreenActivity.isResumed
        if (!snapshot.isScreenOn || snapshot.isDreaming || ownUiVisible) {
            lastCountElapsedMs = 0L
            overlays.updateBonusCountdown(null)
            return
        }

        // 3. Record watch history
        recordWatchHistory(snapshot)

        // 4. Shorts detection & action
        if (snapshot.isYoutube && snapshot.isShortDetected && !prefs.isParentTemporarilyUnlocked()) {
            handleShortDetected(snapshot)
        }

        // 5. Count time using monotonic SystemClock.elapsedRealtime() so extra tick() calls never double-count
        if (!prefs.isParentTemporarilyUnlocked() && !overlays.isBroadcastMessageShowing()) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val deltaSec = if (lastCountElapsedMs <= 0L) {
                lastCountElapsedMs = nowElapsed
                0
            } else {
                val elapsed = ((nowElapsed - lastCountElapsedMs) / 1000L).toInt().coerceIn(0, 5)
                if (elapsed > 0) {
                    lastCountElapsedMs += elapsed * 1000L
                }
                elapsed
            }

            if (deltaSec > 0) {
                // Handle exact timed break granted during manual lock
                val grantRem = prefs.timedGrantRemainingSec
                if (grantRem > 0) {
                    val nextGrant = (grantRem - deltaSec).coerceAtLeast(0)
                    prefs.timedGrantRemainingSec = nextGrant
                    if (nextGrant in 61..300 && !prefs.warned5Min) {
                        prefs.warned5Min = true
                        overlays.showWarningBanner("⏰ 提醒：加時時間還剩 5 分鐘喔！")
                    } else if (nextGrant in 1..60 && !prefs.warned1Min) {
                        prefs.warned1Min = true
                        overlays.showWarningBanner("⏰ 最後提醒：加時還剩 1 分鐘就要鎖回電視囉！")
                    } else if (nextGrant <= 0) {
                        prefs.timedGrantRemainingSec = -1
                        prefs.showBonusTimer = false
                        lastCountElapsedMs = 0L
                        overlays.updateBonusCountdown(null)
                        enforceFullTvLock()
                        botController.notifyParents("⏰ 剛剛加給小朋友的臨時時間已到，已自動重新鎖住整台電視。")
                        return
                    }
                }

                unsavedTvSeconds += deltaSec
                if (snapshot.isYoutube) {
                    unsavedYtSeconds += deltaSec
                }

                if (unsavedTvSeconds >= 5 || unsavedYtSeconds >= 5) {
                    flushCounters()
                } else {
                    evaluateTimerThresholds()
                }
            }
        } else {
            lastCountElapsedMs = 0L
        }

        // 6. Update compact top-right bonus countdown timer if bonus time is active
        val grantRemNow = prefs.timedGrantRemainingSec
        val shouldShowCountdown = prefs.showBonusTimer &&
            !prefs.isParentTemporarilyUnlocked() &&
            lockMode == ActiveLockMode.NONE &&
            (grantRemNow > 0 || (!prefs.unlimitedToday && (prefs.timerScope == TimerScope.FULL_TV || snapshot.isYoutube)))
        if (shouldShowCountdown) {
            val displaySec = if (grantRemNow > 0) {
                grantRemNow
            } else {
                val effectiveUsed = prefs.getActiveUsedSeconds() +
                    if (prefs.timerScope == TimerScope.FULL_TV) unsavedTvSeconds else unsavedYtSeconds
                (prefs.getEffectiveLimitMinutes() * 60 - effectiveUsed).coerceAtLeast(0)
            }
            overlays.updateBonusCountdown(if (displaySec > 0) displaySec else null)
        } else {
            overlays.updateBonusCountdown(null)
        }
    }

    private fun flushCounters() {
        if (unsavedTvSeconds > 0) {
            prefs.tvUsedSeconds += unsavedTvSeconds
            unsavedTvSeconds = 0
        }
        if (unsavedYtSeconds > 0) {
            prefs.youtubeUsedSeconds += unsavedYtSeconds
            unsavedYtSeconds = 0
        }
        evaluateTimerThresholds()
    }

    private fun evaluateTimerThresholds() {
        if (prefs.unlimitedToday || prefs.isParentTemporarilyUnlocked() || prefs.timedGrantRemainingSec > 0) return

        val effectiveUsed = prefs.getActiveUsedSeconds() +
            if (prefs.timerScope == TimerScope.FULL_TV) unsavedTvSeconds else unsavedYtSeconds
        val limitSec = prefs.getEffectiveLimitMinutes() * 60
        val remSec = (limitSec - effectiveUsed).coerceAtLeast(0)

        val scopeName = if (prefs.timerScope == TimerScope.FULL_TV) "電視" else "YouTube"

        if (remSec in 61..300 && !prefs.warned5Min) {
            prefs.warned5Min = true
            overlays.showWarningBanner("⏰ 提醒：今天看${scopeName}的時間還剩 5 分鐘喔！")
        } else if (remSec in 1..60 && !prefs.warned1Min) {
            prefs.warned1Min = true
            overlays.showWarningBanner("⏰ 最後提醒：還剩 1 分鐘就要休息囉！")
        } else if (remSec <= 0) {
            // Flush immediately so prefs.isTimeExpired() is true
            if (unsavedTvSeconds > 0) {
                prefs.tvUsedSeconds += unsavedTvSeconds
                unsavedTvSeconds = 0
            }
            if (unsavedYtSeconds > 0) {
                prefs.youtubeUsedSeconds += unsavedYtSeconds
                unsavedYtSeconds = 0
            }
            prefs.showBonusTimer = false
            overlays.updateBonusCountdown(null)
            val newMode = prefs.computeActiveLockMode()
            if (newMode == ActiveLockMode.FULL_TV) {
                enforceFullTvLock()
                botController.notifyParents("⏰ 今天電視使用時間已到（${prefs.getEffectiveLimitMinutes()} 分鐘），已自動鎖住整台電視。")
            } else if (newMode == ActiveLockMode.YOUTUBE_ONLY) {
                enforceYoutubeLock()
                botController.notifyParents("⏰ 今天 YouTube 時間已到（${prefs.getEffectiveLimitMinutes()} 分鐘），已自動鎖住 YouTube。")
            }
        }
    }

    private fun enforceFullTvLock() {
        muteAudioForLock()
        val (headline, reason) = prefs.getLockHeadlineAndReason()
        val ringLabel = prefs.getLockRingLabel()
        val requestLabel = if (prefs.isMorningLockActive() && !prefs.manualFullLock) {
            "✋  請爸爸媽媽同意看電視"
        } else {
            "✋  請爸爸媽媽加時間"
        }

        overlays.showLockOverlay(
            isFullTvLock = true,
            ringLabel = ringLabel,
            headline = headline,
            subtitle = reason,
            extraHint = "所有 App 與 HDMI 訊號源皆已暫停",
            requestButtonLabel = requestLabel
        )

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return

        val fg = detectForegroundPackage()
        val now = System.currentTimeMillis()
        if (fg != packageName && now - lastLockEnforceActivityMs >= 700L) {
            lastLockEnforceActivityMs = now
            // Launch our LockScreenActivity to pause HDMI / TV input / YouTube activities & stop hardware video/audio
            try {
                val intent = Intent(this, LockScreenActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                startActivity(intent)
            } catch (_: Exception) {
                TvAccessibilityService.performHome()
            }
        }
    }

    private fun enforceYoutubeLock() {
        TvAccessibilityService.performHome()
        val (headline, reason) = prefs.getLockHeadlineAndReason()
        val ringLabel = prefs.getLockRingLabel()
        overlays.showLockOverlay(
            isFullTvLock = false,
            ringLabel = ringLabel,
            headline = headline,
            subtitle = reason,
            extraHint = "電影、卡通和電視節目還是可以看"
        )
    }

    private fun muteAudioForLock() {
        if (audioMutedByLock) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            savedMusicVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setOnAudioFocusChangeListener { }
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            }
            audioMutedByLock = true
        } catch (_: Exception) {
            // Ignore audio permission edge cases
        }
    }

    private fun restoreAudioIfNeeded() {
        if (!audioMutedByLock) return
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            }
            if (savedMusicVolume >= 0) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVolume, 0)
                savedMusicVolume = -1
            }
        } catch (_: Exception) {
            // Ignore
        } finally {
            audioMutedByLock = false
        }
    }

    private fun handleShortDetected(snapshot: NowPlayingSnapshot) {
        val mode = prefs.shortsMode
        if (mode == ShortsMode.OFF) return

        val title = snapshot.mediaTitle.ifBlank { "（未知片名）" }
        val key = "${mode.code}:$title"
        val now = System.currentTimeMillis()
        if (key == lastHandledShortKey && now - lastHandledShortMs < 10_000L) {
            return
        }
        lastHandledShortKey = key
        lastHandledShortMs = now

        val timeStr = SimpleDateFormat("HH:mm", Locale.TAIWAN).format(Date(now))
        if (mode == ShortsMode.BLOCK) {
            prefs.appendWatchEntry(
                WatchEntry(
                    timestampMs = now,
                    timeLabel = timeStr,
                    source = "YouTube Shorts",
                    title = title,
                    channel = snapshot.mediaChannel,
                    isShort = true,
                    wasBlocked = true
                )
            )
            // Exit Shorts video by pressing Back twice
            TvAccessibilityService.performBack()
            mainHandler.postDelayed({ TvAccessibilityService.performBack() }, 350L)
            overlays.showBroadcastMessage("🚫 Shorts 短片已暫停\n請改看一般影片喔！", durationSec = 5)
            botController.notifyShortDetected(title = title, blocked = true)
        } else if (mode == ShortsMode.NOTIFY) {
            prefs.appendWatchEntry(
                WatchEntry(
                    timestampMs = now,
                    timeLabel = timeStr,
                    source = "YouTube Shorts",
                    title = title,
                    channel = snapshot.mediaChannel,
                    isShort = true,
                    wasBlocked = false
                )
            )
            botController.notifyShortDetected(title = title, blocked = false)
        }
    }

    private fun recordWatchHistory(snapshot: NowPlayingSnapshot) {
        val now = System.currentTimeMillis()
        val timeStr = SimpleDateFormat("HH:mm", Locale.TAIWAN).format(Date(now))

        if (snapshot.isYoutube && snapshot.isMediaPlaying && snapshot.mediaTitle.isNotBlank() && !isAdTitle(snapshot.mediaTitle)) {
            if (!snapshot.isShortDetected) {
                prefs.appendWatchEntry(
                    WatchEntry(
                        timestampMs = now,
                        timeLabel = timeStr,
                        source = "YouTube",
                        title = snapshot.mediaTitle,
                        channel = snapshot.mediaChannel,
                        isShort = false,
                        wasBlocked = false
                    )
                )
            }
            return
        }

        // Also log HDMI / external apps when stayed on them for >= 6 seconds
        val pkg = snapshot.foregroundPackage
        if (pkg.isBlank() || pkg == packageName || LAUNCHER_PACKAGES.contains(pkg) || isSettingsPackage(pkg)) {
            lastLoggedAppPkg = ""
            return
        }
        if (pkg != lastLoggedAppPkg) {
            lastLoggedAppPkg = pkg
            lastLoggedAppStartMs = now
        } else if (now - lastLoggedAppStartMs in 6000L..7500L) {
            val label = if (snapshot.isHdmiOrLiveTv) {
                snapshot.hdmiSourceLabel.ifBlank { "HDMI / 電視節目" }
            } else {
                snapshot.foregroundAppLabel
            }
            if (label.isNotBlank() && !snapshot.isYoutube) {
                prefs.appendWatchEntry(
                    WatchEntry(
                        timestampMs = now,
                        timeLabel = timeStr,
                        source = label,
                        title = if (snapshot.mediaTitle.isNotBlank()) snapshot.mediaTitle else "使用 $label",
                        channel = snapshot.mediaChannel
                    )
                )
            }
        }
    }

    private fun handleKidRequestMoreTime() {
        val now = System.currentTimeMillis()
        val cooldownMs = 60_000L
        if (now - prefs.lastTimeRequestMs < cooldownMs) {
            val waitSec = ((cooldownMs - (now - prefs.lastTimeRequestMs)) / 1000L).coerceAtLeast(1)
            overlays.showWarningBanner("已通知爸爸媽媽囉！請等 $waitSec 秒後再按")
            return
        }
        prefs.lastTimeRequestMs = now
        if (prefs.isMorningLockActive() && !prefs.manualFullLock) {
            overlays.showBroadcastMessage("🌅 已通知爸爸媽媽囉！\n等爸爸媽媽同意就能看", durationSec = 5)
            botController.sendKidMorningApprovalRequest()
        } else {
            overlays.showBroadcastMessage("📨 已通知爸爸媽媽囉！\n請等他們回覆", durationSec = 5)
            botController.sendKidTimeRequest()
        }
    }

    private fun handleParentPinUnlocked() {
        // Keep manualFullLock / manualYoutubeLock intact so lock automatically resumes after 30 min!
        prefs.tempParentUnlockUntilMs = System.currentTimeMillis() + 30 * 60_000L
        if (prefs.isInMorningRestrictedWindow()) {
            prefs.approveMorningToday()
        }
        restoreAudioIfNeeded()
        overlays.hideLockOverlay()
        LockScreenActivity.finishIfActive()
        overlays.showWarningBanner("🔑 家長已透過 PIN 碼暫時解鎖 30 分鐘（時間到自動恢復原鎖定規則）")
        botController.notifyParents("🔑 已在電視端輸入家長 PIN 碼，暫時解鎖 30 分鐘（30 分鐘後將自動恢復原本的鎖定狀態）。")
    }

    private fun handleQuizChallengePassed() {
        prefs.quizExhaustedAfterWin = true
        prefs.addTimeMinutes(10)
        applyStateImmediately()
        overlays.showBroadcastMessage("🎉 挑戰成功！連對 10 題\n獎勵觀看時間 +10 分鐘 ⏱", durationSec = 7)
        botController.notifyParents("🎉 小朋友「挑戰加時」成功！連續答對 10 題，已自動獎勵 10 分鐘（時間到鎖定後將不能再挑戰）。")
    }

    private fun handleQuizChallengeFailed(correctCount: Int, missedQuestion: String, correctAns: String) {
        botController.notifyParents(
            "🧠 小朋友「挑戰加時」失敗（連續答對 $correctCount ／ 10 題），維持鎖定且本輪不能再挑戰。\n" +
                "❌ 答錯題目：$missedQuestion\n" +
                "✅ 正確答案：$correctAns"
        )
    }

    private fun captureSnapshot(): NowPlayingSnapshot {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val isScreenOn = pm.isInteractive
        if (!isScreenOn) {
            return NowPlayingSnapshot(isScreenOn = false)
        }

        val fgPkg = detectForegroundPackage()
        val isDreaming = isDreamPackage(fgPkg)
        val media = TvNotificationListener.queryActiveMedia(this)

        val isYt = TvAccessibilityService.isYoutubePackage(fgPkg) ||
            (media.isPlaying && TvAccessibilityService.isYoutubePackage(media.packageName))

        val isHdmi = !isYt && isHdmiOrLiveTvPackage(fgPkg)
        val hdmiLabel = if (isHdmi) resolveCurrentHdmiLabel() else ""
        val appLabel = when {
            isYt -> "YouTube"
            isHdmi -> hdmiLabel.ifBlank { "HDMI / 電視節目" }
            LAUNCHER_PACKAGES.contains(fgPkg) -> "Google TV 主畫面"
            else -> resolveAppLabel(fgPkg)
        }

        val isShort = detectShort(isYt, media)

        return NowPlayingSnapshot(
            isScreenOn = true,
            isDreaming = isDreaming,
            foregroundPackage = fgPkg,
            foregroundAppLabel = appLabel,
            isYoutube = isYt,
            isHdmiOrLiveTv = isHdmi,
            hdmiSourceLabel = hdmiLabel,
            mediaTitle = media.title,
            mediaChannel = media.channel,
            mediaDurationMs = media.durationMs,
            isMediaPlaying = media.isPlaying,
            isShortDetected = isShort
        )
    }

    private fun detectShort(isYoutube: Boolean, media: ActiveMediaInfo): Boolean {
        if (!isYoutube) return false
        val titleLower = media.title.lowercase()
        if (isAdTitle(media.title)) return false

        // Signal 1: Explicit hashtag in title while playing
        if (media.isPlaying && (
                titleLower.contains("#shorts") ||
                    titleLower.contains("#short") ||
                    titleLower.contains("#短片") ||
                    titleLower.contains("#youtubeshorts")
                )
        ) {
            return true
        }

        // Signal 2: Accessibility tree detected Shorts player UI while media is playing
        if (media.isPlaying && TvAccessibilityService.isShortsUiRecentlyDetected()) {
            return true
        }

        // Signal 3: Duration between 5s and 62s with real non-ad title while playing on YouTube TV
        if (media.isPlaying &&
            media.title.isNotBlank() &&
            media.durationMs in 5_000L..62_000L
        ) {
            return true
        }

        return false
    }

    private fun isAdTitle(title: String): Boolean {
        val lower = title.trim().lowercase()
        if (lower.isEmpty()) return false
        return AD_TITLE_MARKERS.any { lower.contains(it) }
    }

    private fun detectForegroundPackage(): String {
        val ownUiVisible = MainActivity.isResumed || LockScreenActivity.isResumed
        var accPkg = TvAccessibilityService.currentForegroundPackage
        if (accPkg == packageName && !ownUiVisible) {
            accPkg = ""
        }
        // Also check UsageStatsManager in case an HDMI / TV input activity did not trigger Accessibility
        val usagePkg = queryRecentForegroundFromUsageStats()
        if (usagePkg.isNotEmpty() && isHdmiOrLiveTvPackage(usagePkg)) {
            return usagePkg
        }
        if (accPkg.isNotEmpty()) return accPkg
        if (usagePkg == packageName && !ownUiVisible) {
            return ""
        }
        return usagePkg
    }

    private fun queryRecentForegroundFromUsageStats(): String {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return ""
            val end = System.currentTimeMillis()
            val begin = end - 30_000L
            val events = usm.queryEvents(begin, end)
            val event = UsageEvents.Event()
            var latestPkg = ""
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                ) {
                    if (!event.packageName.isNullOrEmpty()) {
                        latestPkg = event.packageName
                    }
                }
            }
            latestPkg
        } catch (_: Exception) {
            ""
        }
    }

    private fun isSettingsPackage(pkg: String): Boolean = SETTINGS_PACKAGES.contains(pkg)

    private fun isDreamPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return DREAM_KEYWORDS.any { lower.contains(it) }
    }

    private fun isHdmiOrLiveTvPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (lower.isEmpty() || lower == packageName) return false
        if (LAUNCHER_PACKAGES.contains(lower)) return false
        return HDMI_OR_TV_KEYWORDS.any { lower.contains(it) }
    }

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank()) return ""
        return try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            pkg
        }
    }

    private fun startHdmiInputWatcher() {
        stopHdmiInputWatcher()
        hdmiLogRunning = true
        hdmiLogThread = Thread({
            // First read recent history to pick up already-tuned HDMI source
            parseRecentHdmiLogsOnce()
            while (hdmiLogRunning) {
                var proc: Process? = null
                try {
                    proc = Runtime.getRuntime().exec(
                        arrayOf(
                            "logcat",
                            "-v", "raw",
                            "-T", "50",
                            "PassthroughTvActivity:V",
                            "LastUsedInput:I",
                            "HdmiInputService:I",
                            "TisCommonApiLib#AudioSignalInfo:D",
                            "*:S"
                        )
                    )
                    val reader = proc.inputStream.bufferedReader()
                    while (hdmiLogRunning) {
                        val line = reader.readLine() ?: break
                        parseHdmiInputLine(line)
                    }
                } catch (_: Exception) {
                    try { Thread.sleep(4000L) } catch (_: InterruptedException) { break }
                } finally {
                    try { proc?.destroy() } catch (_: Exception) {}
                }
            }
        }, "HdmiInputWatcher").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopHdmiInputWatcher() {
        hdmiLogRunning = false
        hdmiLogThread?.interrupt()
        hdmiLogThread = null
    }

    private fun parseRecentHdmiLogsOnce() {
        var proc: Process? = null
        try {
            proc = Runtime.getRuntime().exec(
                arrayOf(
                    "logcat", "-d", "-v", "raw", "-t", "200",
                    "PassthroughTvActivity:V", "LastUsedInput:I", "TisCommonApiLib#AudioSignalInfo:D", "*:S"
                )
            )
            proc.inputStream.bufferedReader().useLines { seq ->
                seq.forEach { parseHdmiInputLine(it) }
            }
        } catch (_: Exception) {
        } finally {
            try { proc?.destroy() } catch (_: Exception) {}
        }
    }

    private fun parseHdmiInputLine(line: String) {
        if (line.isBlank()) return
        val mapped = mapInputIdToFriendlyLabel(line)
        if (mapped.isNotEmpty()) {
            activeHdmiLabelFromSystem = mapped
        }
    }

    private fun mapInputIdToFriendlyLabel(raw: String): String {
        val s = raw.uppercase()
        return when {
            s.contains("HDMI1") || s.contains("HDMI 1") || s.contains("/HW2") || s.contains("%2FHW2") ->
                prefs.hdmi1Name
            s.contains("HDMI2") || s.contains("HDMI 2") || s.contains("/HW3") || s.contains("%2FHW3") ->
                prefs.hdmi2Name
            s.contains("HDMI3") || s.contains("HDMI 3") || s.contains("/HW4") || s.contains("%2FHW4") ->
                prefs.hdmi3Name
            s.contains("COMPOSITE") || s.contains("/HW5") || s.contains("%2FHW5") ->
                "複合（AV 端子）"
            s.contains("DVBTUNER") || s.contains("ATSCTUNER") || s.contains("/HW0") || s.contains("%2FHW0") ->
                "天線（數位電視）"
            else -> ""
        }
    }

    private fun resolveCurrentHdmiLabel(): String {
        // 1. Check MediaTek TvSourcesStatus setting if populated
        try {
            val status = Settings.Global.getString(contentResolver, "TvSourcesStatus") ?: ""
            val fromSetting = mapInputIdToFriendlyLabel(status)
            if (fromSetting.isNotEmpty()) return fromSetting
        } catch (_: Exception) {}

        // 2. Live PassthroughTvActivity / HdmiInputService input ID watcher
        if (activeHdmiLabelFromSystem.isNotEmpty()) {
            return activeHdmiLabelFromSystem
        }

        // 3. Accessibility UI label fallback
        val fromUi = TvAccessibilityService.detectedHdmiSourceFromUi
        if (fromUi.isNotEmpty()) return fromUi

        return "HDMI ／ 電視節目"
    }

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this)
}
