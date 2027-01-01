package com.tvguardian.app.model

enum class TimerScope(val code: String, val label: String) {
    FULL_TV("full_tv", "整台電視（含所有 App 與 HDMI）"),
    YOUTUBE_ONLY("youtube_only", "僅計算 YouTube");

    companion object {
        fun fromCode(code: String?): TimerScope =
            values().firstOrNull { it.code == code } ?: FULL_TV
    }
}

enum class ShortsMode(val code: String, val label: String) {
    BLOCK("block", "直接擋掉"),
    NOTIFY("notify", "只通知"),
    OFF("off", "關閉偵測");

    companion object {
        fun fromCode(code: String?): ShortsMode =
            values().firstOrNull { it.code == code } ?: BLOCK
    }
}

enum class ActiveLockMode {
    NONE,
    YOUTUBE_ONLY,
    FULL_TV
}

data class WatchEntry(
    val timestampMs: Long,
    val timeLabel: String,
    val source: String,
    val title: String,
    val channel: String = "",
    val isShort: Boolean = false,
    val wasBlocked: Boolean = false
)

data class NowPlayingSnapshot(
    val isScreenOn: Boolean = true,
    val isDreaming: Boolean = false,
    val foregroundPackage: String = "",
    val foregroundAppLabel: String = "",
    val isYoutube: Boolean = false,
    val isHdmiOrLiveTv: Boolean = false,
    val hdmiSourceLabel: String = "",
    val mediaTitle: String = "",
    val mediaChannel: String = "",
    val mediaDurationMs: Long = 0L,
    val isMediaPlaying: Boolean = false,
    val isShortDetected: Boolean = false
)
