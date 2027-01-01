package com.tvguardian.app.service

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

data class ActiveMediaInfo(
    val packageName: String = "",
    val title: String = "",
    val channel: String = "",
    val durationMs: Long = 0L,
    val isPlaying: Boolean = false
)

class TvNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        fun queryActiveMedia(context: Context): ActiveMediaInfo {
            return try {
                val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
                    ?: return ActiveMediaInfo()
                val component = ComponentName(context, TvNotificationListener::class.java)
                val controllers: List<MediaController> = manager.getActiveSessions(component)
                if (controllers.isEmpty()) return ActiveMediaInfo()

                // Prefer actively playing YouTube controller, then any playing controller, then YouTube controller
                val picked = controllers.firstOrNull {
                    TvAccessibilityService.isYoutubePackage(it.packageName) && isControllerPlaying(it)
                } ?: controllers.firstOrNull {
                    isControllerPlaying(it)
                } ?: controllers.firstOrNull {
                    TvAccessibilityService.isYoutubePackage(it.packageName)
                } ?: controllers.first()

                val meta = picked.metadata
                val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                    ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                    ?: ""
                val channel = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                    ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                    ?: ""
                val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

                ActiveMediaInfo(
                    packageName = picked.packageName ?: "",
                    title = title.trim(),
                    channel = channel.trim(),
                    durationMs = duration,
                    isPlaying = isControllerPlaying(picked)
                )
            } catch (_: SecurityException) {
                ActiveMediaInfo()
            } catch (_: Exception) {
                ActiveMediaInfo()
            }
        }

        private fun isControllerPlaying(controller: MediaController): Boolean {
            val state = controller.playbackState?.state ?: return false
            return state == PlaybackState.STATE_PLAYING ||
                state == PlaybackState.STATE_BUFFERING ||
                state == PlaybackState.STATE_FAST_FORWARDING ||
                state == PlaybackState.STATE_REWINDING
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        try {
            TvGuardService.start(this)
        } catch (_: Exception) {}
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
    }
}
