package com.tvguardian.app.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

class TvAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TvAccessibilityService? = null
            private set

        @Volatile
        var currentForegroundPackage: String = ""
            private set

        @Volatile
        var currentClassName: String = ""
            private set

        @Volatile
        var lastShortsUiDetectedMs: Long = 0L
            private set

        @Volatile
        var lastWindowEventMs: Long = 0L
            private set

        @Volatile
        var detectedHdmiSourceFromUi: String = ""
            private set

        private val YOUTUBE_PACKAGES = setOf(
            "com.google.android.youtube.tv",
            "com.google.android.youtube.tvkids",
            "com.teamsmart.videomanager.tv",
            "com.liskovsoft.smarttubetv",
            "com.liskovsoft.smarttubetv.beta"
        )

        private val IGNORED_TRANSIENT_PACKAGES = setOf(
            "com.android.systemui"
        )

        private val SHORTS_PLAYER_CUES = listOf(
            "這部短片",
            "短片播放器",
            "喜歡這部短片",
            "不喜歡這部短片",
            "shorts 播放器",
            "like this short",
            "dislike this short",
            "remix this short",
            "play shorts",
            "播放 shorts"
        )

        fun isYoutubePackage(pkg: String?): Boolean =
            !pkg.isNullOrEmpty() && YOUTUBE_PACKAGES.contains(pkg)

        fun performHome(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_HOME) ?: false
        }

        fun performBack(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_BACK) ?: false
        }

        fun isShortsUiRecentlyDetected(windowMs: Long = 4500L): Boolean {
            return System.currentTimeMillis() - lastShortsUiDetectedMs <= windowMs
        }

        fun clearIfPackage(pkg: String) {
            if (currentForegroundPackage == pkg) {
                currentForegroundPackage = ""
            }
        }
    }

    private var lastTreeScanMs = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            TvGuardService.start(this)
        } catch (_: Exception) {
            // BootReceiver will retry if called before user unlock
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: ""
        val cls = event.className?.toString() ?: ""

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) {
            if (pkg.isNotEmpty() && !IGNORED_TRANSIENT_PACKAGES.contains(pkg)) {
                currentForegroundPackage = pkg
                currentClassName = cls
                lastWindowEventMs = System.currentTimeMillis()
                TvGuardService.instance?.onForegroundChanged(pkg, cls)
            }
        }

        if (isYoutubePackage(pkg)) {
            val now = System.currentTimeMillis()
            if (now - lastTreeScanMs >= 700L) {
                lastTreeScanMs = now
                scanYoutubeTreeForShorts()
            }
        } else if (pkg.contains("inputplayer") || pkg.contains("tvcenter") || pkg.contains("launcherx")) {
            scanForHdmiLabelFromEvent(event)
        }
    }

    private fun scanForHdmiLabelFromEvent(event: AccessibilityEvent) {
        try {
            val texts = mutableListOf<String>()
            event.text?.forEach { t -> if (!t.isNullOrBlank()) texts.add(t.toString()) }
            event.contentDescription?.toString()?.let { if (it.isNotBlank()) texts.add(it) }
            val root = rootInActiveWindow
            if (root != null) {
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(root)
                var visited = 0
                while (queue.isNotEmpty() && visited < 40) {
                    val node = queue.removeFirst()
                    visited++
                    node.text?.toString()?.let { if (it.isNotBlank()) texts.add(it) }
                    node.contentDescription?.toString()?.let { if (it.isNotBlank()) texts.add(it) }
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.add(it) }
                    }
                }
            }
            val joined = texts.joinToString(" ").lowercase()
            // Ignore input menu listing all 3 HDMIs at once
            val hasMultiple = (joined.contains("hdmi 1") && joined.contains("hdmi 2")) ||
                (joined.contains("hdmi 2") && joined.contains("hdmi 3"))
            if (hasMultiple) return

            when {
                joined.contains("hdmi 1") || joined.contains("hdmi1") ->
                    detectedHdmiSourceFromUi = "HDMI 1"
                joined.contains("hdmi 2") || joined.contains("hdmi2") ->
                    detectedHdmiSourceFromUi = "HDMI 2"
                joined.contains("hdmi 3") || joined.contains("hdmi3") ->
                    detectedHdmiSourceFromUi = "HDMI 3"
                joined.contains("天線") ->
                    detectedHdmiSourceFromUi = "天線（數位電視）"
                joined.contains("複合") ->
                    detectedHdmiSourceFromUi = "複合（AV 端子）"
            }
        } catch (_: Exception) {}
    }

    private fun scanYoutubeTreeForShorts() {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return

        try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            var foundShortsCue = false

            while (queue.isNotEmpty() && visited < 120) {
                val node = queue.removeFirst()
                visited++

                val text = node.text?.toString()?.lowercase() ?: ""
                val desc = node.contentDescription?.toString()?.lowercase() ?: ""
                val viewId = node.viewIdResourceName?.lowercase() ?: ""

                if (viewId.contains("reel") || viewId.contains("shorts_player")) {
                    foundShortsCue = true
                    break
                }
                for (cue in SHORTS_PLAYER_CUES) {
                    if (text.contains(cue) || desc.contains(cue)) {
                        foundShortsCue = true
                        break
                    }
                }
                if (foundShortsCue) break

                val count = node.childCount
                for (i in 0 until count) {
                    val child = node.getChild(i)
                    if (child != null) queue.add(child)
                }
            }

            if (foundShortsCue) {
                lastShortsUiDetectedMs = System.currentTimeMillis()
            }
        } catch (_: Exception) {
            // Ignore transient accessibility tree recycling errors
        }
    }

    override fun onInterrupt() {
        // Nothing required
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }
}
