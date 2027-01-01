package com.tvguardian.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tvguardian.app.data.GuardPrefs
import com.tvguardian.app.model.ShortsMode
import com.tvguardian.app.model.StarterQuizBank
import com.tvguardian.app.model.TimerScope

/**
 * Allows one-command setup via ADB without typing long tokens on a TV remote:
 * adb shell am broadcast -a com.tvguardian.app.ACTION_CONFIGURE \
 *   -n com.tvguardian.app/.service.ConfigReceiver \
 *   --es bot_token "123456:ABC..." \
 *   --es parent_pin "1234" \
 *   --ei weekday_min 30 --ei weekend_min 60
 */
class ConfigReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != "com.tvguardian.app.ACTION_CONFIGURE") return
        val prefs = GuardPrefs(context)

        intent.getStringExtra("bot_token")?.let {
            if (it.isNotBlank()) prefs.botToken = it
        }
        intent.getStringExtra("chat_id")?.let {
            if (it.isNotBlank()) prefs.addAllowedChatId(it)
        }
        intent.getStringExtra("admin_user_id")?.let {
            if (it.isNotBlank()) prefs.addAllowedUserId(it)
        }
        intent.getStringExtra("parent_pin")?.let {
            if (it.isNotBlank()) prefs.parentPin = it
        }
        if (intent.hasExtra("weekday_min")) {
            prefs.weekdayLimitMinutes = intent.getIntExtra("weekday_min", 30)
        }
        if (intent.hasExtra("weekend_min")) {
            prefs.weekendLimitMinutes = intent.getIntExtra("weekend_min", 60)
        }
        intent.getStringExtra("timer_scope")?.let {
            prefs.timerScope = TimerScope.fromCode(it)
        }
        intent.getStringExtra("shorts_mode")?.let {
            prefs.shortsMode = ShortsMode.fromCode(it)
        }
        intent.getStringExtra("hdmi1_name")?.let {
            if (it.isNotBlank()) prefs.hdmi1Name = it
        }
        intent.getStringExtra("hdmi2_name")?.let {
            if (it.isNotBlank()) prefs.hdmi2Name = it
        }
        intent.getStringExtra("hdmi3_name")?.let {
            if (it.isNotBlank()) prefs.hdmi3Name = it
        }
        if (intent.getBooleanExtra("load_default_quiz", false)) {
            prefs.saveQuizQuestions(StarterQuizBank.createDefaultQuestions())
            prefs.resetChallengeForCurrentRound()
        }

        TvGuardService.start(context)
        TvGuardService.instance?.reloadBotConfig()

        val testMsg = intent.getStringExtra("test_message")
        if (!testMsg.isNullOrBlank()) {
            TvGuardService.instance?.showBroadcastPopup(testMsg)
        }
    }
}
