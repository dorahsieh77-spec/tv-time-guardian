package com.tvguardian.app.data

import android.content.Context
import android.content.SharedPreferences
import com.tvguardian.app.model.ActiveLockMode
import com.tvguardian.app.model.QuizQuestion
import com.tvguardian.app.model.ShortsMode
import com.tvguardian.app.model.StarterQuizBank
import com.tvguardian.app.model.TimerScope
import com.tvguardian.app.model.WatchEntry
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class GuardPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("tv_guardian_prefs", Context.MODE_PRIVATE)

    private val lock = Any()

    companion object {
        private const val KEY_BOT_TOKEN = "bot_token"
        private const val KEY_ALLOWED_CHAT_IDS = "allowed_chat_ids"
        private const val KEY_ALLOWED_USER_IDS = "allowed_user_ids"
        private const val KEY_USER_LABELS_JSON = "user_labels_json"
        private const val KEY_CHAT_LABELS_JSON = "chat_labels_json"
        private const val KEY_PAIRING_CODE = "pairing_code"
        private const val KEY_PAIRING_CODE_EXPIRES_AT = "pairing_code_expires_at"
        private const val PAIRING_CODE_TTL_MS = 5 * 60_000L
        private const val KEY_LAST_UPDATE_ID = "last_update_id"
        private const val KEY_PARENT_PIN = "parent_pin"
        private const val KEY_PARENT_PIN_HASH = "parent_pin_hash"
        private const val KEY_PARENT_PIN_SALT = "parent_pin_salt"
        private const val KEY_PIN_IS_CUSTOM = "pin_is_custom"

        private const val KEY_PIN_FAIL_COUNT = "pin_fail_count"
        private const val KEY_PIN_LOCKOUT_UNTIL = "pin_lockout_until"
        private const val KEY_BIND_FAIL_COUNT = "bind_fail_count"
        private const val KEY_BIND_LOCKOUT_UNTIL = "bind_lockout_until"
        private const val MAX_CONSECUTIVE_FAILS = 5
        private const val LOCKOUT_DURATION_MS = 5 * 60_000L

        private const val KEY_TIMER_SCOPE = "timer_scope"
        private const val KEY_SHORTS_MODE = "shorts_mode"
        private const val KEY_SHORTS_STRICT_DURATION = "shorts_strict_duration"
        private const val KEY_WEEKDAY_LIMIT_MIN = "weekday_limit_min"
        private const val KEY_WEEKEND_LIMIT_MIN = "weekend_limit_min"
        private const val KEY_PROTECT_SETTINGS = "protect_settings"
        private const val KEY_HDMI1_NAME = "hdmi1_name"
        private const val KEY_HDMI2_NAME = "hdmi2_name"
        private const val KEY_HDMI3_NAME = "hdmi3_name"
        private const val KEY_MORNING_GUARD_ENABLED = "morning_guard_enabled"
        private const val KEY_MORNING_START_HOUR = "morning_start_hour"
        private const val KEY_MORNING_END_HOUR = "morning_end_hour"
        private const val KEY_MORNING_APPROVED_DATE = "morning_approved_date"

        private const val KEY_CURRENT_DATE = "current_date"
        private const val KEY_TV_USED_SEC = "tv_used_sec"
        private const val KEY_YT_USED_SEC = "yt_used_sec"
        private const val KEY_BONUS_MIN_TODAY = "bonus_min_today"
        private const val KEY_SHOW_BONUS_TIMER = "show_bonus_timer"
        private const val KEY_TIMED_GRANT_REM_SEC = "timed_grant_rem_sec"
        private const val KEY_UNLIMITED_TODAY = "unlimited_today"
        private const val KEY_WARNED_5_MIN = "warned_5_min"
        private const val KEY_WARNED_1_MIN = "warned_1_min"

        private const val KEY_MANUAL_FULL_LOCK = "manual_full_lock"
        private const val KEY_MANUAL_YT_LOCK = "manual_yt_lock"
        private const val KEY_WATCH_HISTORY = "watch_history_json"
        private const val KEY_LAST_TIME_REQ_MS = "last_time_req_ms"
        private const val KEY_WAITING_CUSTOM_MSG_CHAT = "waiting_custom_msg_chat"
        private const val KEY_WAITING_QUIZ_IMPORT_CHAT = "waiting_quiz_import_chat"
        private const val KEY_TEMP_PARENT_UNLOCK_UNTIL = "temp_parent_unlock_until"

        private const val KEY_QUIZ_ENABLED = "quiz_enabled"
        private const val KEY_QUIZ_BANK_JSON = "quiz_bank_json"
        private const val KEY_QUIZ_BANK_INITIALIZED = "quiz_bank_initialized"
        private const val KEY_LOCK_ROUND_ID = "lock_round_id"
        private const val KEY_WAS_LOCKED_PERSISTED = "was_locked_persisted"
        private const val KEY_CHALLENGE_USED_ROUND_ID = "challenge_used_round_id"
        private const val KEY_QUIZ_EXHAUSTED_AFTER_WIN = "quiz_exhausted_after_win"
    }

    fun todayKey(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.TAIWAN)
        return sdf.format(Date())
    }

    fun isWeekendToday(): Boolean {
        val day = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        return day == Calendar.SATURDAY || day == Calendar.SUNDAY
    }

    fun ensureDailyResetIfNeeded() {
        synchronized(lock) {
            val today = todayKey()
            val saved = prefs.getString(KEY_CURRENT_DATE, "")
            if (saved != today) {
                prefs.edit()
                    .putString(KEY_CURRENT_DATE, today)
                    .putInt(KEY_TV_USED_SEC, 0)
                    .putInt(KEY_YT_USED_SEC, 0)
                    .putInt(KEY_BONUS_MIN_TODAY, 0)
                    .putBoolean(KEY_SHOW_BONUS_TIMER, false)
                    .putInt(KEY_TIMED_GRANT_REM_SEC, -1)
                    .putBoolean(KEY_UNLIMITED_TODAY, false)
                    .putBoolean(KEY_WARNED_5_MIN, false)
                    .putBoolean(KEY_WARNED_1_MIN, false)
                    .putBoolean(KEY_QUIZ_EXHAUSTED_AFTER_WIN, false)
                    .putString(KEY_WATCH_HISTORY, "[]")
                    .apply()
            }
        }
    }

    var botToken: String
        get() = prefs.getString(KEY_BOT_TOKEN, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_BOT_TOKEN, value.trim()).apply()

    var parentPin: String
        get() = if (isDefaultPin()) "0000" else "••••"
        set(value) {
            val digits = value.filter { it.isDigit() }.take(4).padStart(4, '0')
            saveHashedPin(digits)
        }

    fun isDefaultPin(): Boolean {
        migrateLegacyPlaintextPinIfNeeded()
        return !prefs.getBoolean(KEY_PIN_IS_CUSTOM, false) && verifyParentPin("0000")
    }

    fun verifyParentPin(candidate: String): Boolean {
        val clean = candidate.trim()
        if (clean.length != 4 || !clean.all { it.isDigit() }) return false
        migrateLegacyPlaintextPinIfNeeded()
        val storedHash = prefs.getString(KEY_PARENT_PIN_HASH, "") ?: ""
        val salt = prefs.getString(KEY_PARENT_PIN_SALT, "") ?: ""
        if (storedHash.isEmpty() || salt.isEmpty()) {
            return clean == "0000"
        }
        return sha256Hex("$salt:$clean") == storedHash
    }

    private fun saveHashedPin(digits: String) {
        synchronized(lock) {
            val saltBytes = ByteArray(16)
            SecureRandom().nextBytes(saltBytes)
            val salt = saltBytes.joinToString("") { "%02x".format(it) }
            val hash = sha256Hex("$salt:$digits")
            prefs.edit()
                .putString(KEY_PARENT_PIN_SALT, salt)
                .putString(KEY_PARENT_PIN_HASH, hash)
                .putBoolean(KEY_PIN_IS_CUSTOM, digits != "0000")
                .remove(KEY_PARENT_PIN) // Wipe any legacy plaintext PIN
                .apply()
        }
    }

    private fun migrateLegacyPlaintextPinIfNeeded() {
        val legacy = prefs.getString(KEY_PARENT_PIN, null) ?: return
        saveHashedPin(legacy.filter { it.isDigit() }.take(4).padStart(4, '0'))
    }

    private fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    var lastUpdateId: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_ID, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_UPDATE_ID, value).apply()

    fun getAllowedChatIds(): Set<String> {
        synchronized(lock) {
            return (prefs.getStringSet(KEY_ALLOWED_CHAT_IDS, emptySet()) ?: emptySet()).toSet()
        }
    }

    fun addAllowedChatId(chatId: String) {
        synchronized(lock) {
            val updated = getAllowedChatIds().toMutableSet()
            updated.add(chatId.trim())
            prefs.edit().putStringSet(KEY_ALLOWED_CHAT_IDS, updated).apply()
        }
    }

    fun getAllowedUserIds(): Set<String> {
        synchronized(lock) {
            migrateLegacyPrivateChatsToUsersLocked()
            return (prefs.getStringSet(KEY_ALLOWED_USER_IDS, emptySet()) ?: emptySet()).toSet()
        }
    }

    fun addAllowedUserId(userId: String) {
        synchronized(lock) {
            val clean = userId.trim()
            if (clean.isEmpty() || clean == "0") return
            val updated = (prefs.getStringSet(KEY_ALLOWED_USER_IDS, emptySet()) ?: emptySet()).toMutableSet()
            updated.add(clean)
            prefs.edit().putStringSet(KEY_ALLOWED_USER_IDS, updated).apply()
        }
    }

    fun removeAllowedUserId(userId: String): Boolean {
        synchronized(lock) {
            val current = getAllowedUserIds().toMutableSet()
            if (!current.contains(userId) || current.size <= 1) return false
            current.remove(userId)
            prefs.edit().putStringSet(KEY_ALLOWED_USER_IDS, current).apply()
            return true
        }
    }

    fun removeAllowedChatId(chatId: String): Boolean {
        synchronized(lock) {
            val current = getAllowedChatIds().toMutableSet()
            if (!current.contains(chatId) || current.size <= 1) return false
            current.remove(chatId)
            prefs.edit().putStringSet(KEY_ALLOWED_CHAT_IDS, current).apply()
            return true
        }
    }

    fun setUserLabel(userId: String, label: String) {
        if (userId.isBlank() || label.isBlank()) return
        synchronized(lock) {
            val obj = try { JSONObject(prefs.getString(KEY_USER_LABELS_JSON, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
            if (obj.optString(userId) != label) {
                obj.put(userId, label.take(24))
                prefs.edit().putString(KEY_USER_LABELS_JSON, obj.toString()).apply()
            }
        }
    }

    fun getUserLabel(userId: String): String {
        val obj = try { JSONObject(prefs.getString(KEY_USER_LABELS_JSON, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        return obj.optString(userId, "").ifBlank { "家長 #$userId" }
    }

    fun setChatLabel(chatId: String, label: String) {
        if (chatId.isBlank() || label.isBlank()) return
        synchronized(lock) {
            val obj = try { JSONObject(prefs.getString(KEY_CHAT_LABELS_JSON, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
            if (obj.optString(chatId) != label) {
                obj.put(chatId, label.take(28))
                prefs.edit().putString(KEY_CHAT_LABELS_JSON, obj.toString()).apply()
            }
        }
    }

    fun getChatLabel(chatId: String): String {
        val obj = try { JSONObject(prefs.getString(KEY_CHAT_LABELS_JSON, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        val saved = obj.optString(chatId, "")
        if (saved.isNotBlank()) return saved
        return if ((chatId.toLongOrNull() ?: 0L) < 0L) "家庭群組 ($chatId)" else "私訊 ($chatId)"
    }

    private fun migrateLegacyPrivateChatsToUsersLocked() {
        val users = prefs.getStringSet(KEY_ALLOWED_USER_IDS, emptySet()) ?: emptySet()
        if (users.isNotEmpty()) return
        val chats = prefs.getStringSet(KEY_ALLOWED_CHAT_IDS, emptySet()) ?: emptySet()
        // In Telegram, positive chat IDs are 1-on-1 private chats where chat.id == user.id
        val migrated = chats.filter { (it.toLongOrNull() ?: 0L) > 0L }.toSet()
        if (migrated.isNotEmpty()) {
            prefs.edit().putStringSet(KEY_ALLOWED_USER_IDS, migrated).apply()
        }
    }

    fun isAuthorizedActor(chatId: String, userId: String): Boolean {
        if (chatId.isBlank() || userId.isBlank()) return false
        return getAllowedChatIds().contains(chatId) && getAllowedUserIds().contains(userId)
    }

    fun hasAnyAuthorizedParent(): Boolean {
        return getAllowedChatIds().isNotEmpty() && getAllowedUserIds().isNotEmpty()
    }

    /**
     * Generates a fresh 6-digit OTP pairing code valid for 5 minutes.
     * Should only be called after PIN verification (or during initial unbound setup).
     */
    fun generateExpiringPairingCode(): String {
        synchronized(lock) {
            val code = (100000 + SecureRandom().nextInt(900000)).toString()
            prefs.edit()
                .putString(KEY_PAIRING_CODE, code)
                .putLong(KEY_PAIRING_CODE_EXPIRES_AT, System.currentTimeMillis() + PAIRING_CODE_TTL_MS)
                .apply()
            return code
        }
    }

    fun getActivePairingCodeRemainingSec(): Int {
        val exp = prefs.getLong(KEY_PAIRING_CODE_EXPIRES_AT, 0L)
        val diff = exp - System.currentTimeMillis()
        return if (diff > 0) ((diff + 999L) / 1000L).toInt() else 0
    }

    fun verifyAndConsumePairingCode(candidate: String): Boolean {
        synchronized(lock) {
            val clean = candidate.trim()
            if (clean.length != 6 || !clean.all { it.isDigit() }) return false
            val stored = prefs.getString(KEY_PAIRING_CODE, "") ?: ""
            val exp = prefs.getLong(KEY_PAIRING_CODE_EXPIRES_AT, 0L)
            if (stored.isEmpty() || System.currentTimeMillis() > exp) return false
            if (stored != clean) return false
            // Consume immediately so code can never be reused
            prefs.edit()
                .remove(KEY_PAIRING_CODE)
                .putLong(KEY_PAIRING_CODE_EXPIRES_AT, 0L)
                .apply()
            return true
        }
    }

    fun getTvPinLockoutRemainingSec(): Int {
        val until = prefs.getLong(KEY_PIN_LOCKOUT_UNTIL, 0L)
        val diff = until - System.currentTimeMillis()
        return if (diff > 0) ((diff + 999L) / 1000L).toInt() else 0
    }

    fun recordTvPinFailure(): Pair<Int, Boolean> {
        synchronized(lock) {
            val fails = prefs.getInt(KEY_PIN_FAIL_COUNT, 0) + 1
            return if (fails >= MAX_CONSECUTIVE_FAILS) {
                prefs.edit()
                    .putInt(KEY_PIN_FAIL_COUNT, 0)
                    .putLong(KEY_PIN_LOCKOUT_UNTIL, System.currentTimeMillis() + LOCKOUT_DURATION_MS)
                    .apply()
                fails to true
            } else {
                prefs.edit().putInt(KEY_PIN_FAIL_COUNT, fails).apply()
                fails to false
            }
        }
    }

    fun resetTvPinFailures() {
        prefs.edit()
            .putInt(KEY_PIN_FAIL_COUNT, 0)
            .putLong(KEY_PIN_LOCKOUT_UNTIL, 0L)
            .apply()
    }

    fun getBindLockoutRemainingSec(): Int {
        val until = prefs.getLong(KEY_BIND_LOCKOUT_UNTIL, 0L)
        val diff = until - System.currentTimeMillis()
        return if (diff > 0) ((diff + 999L) / 1000L).toInt() else 0
    }

    fun recordBindFailure(): Pair<Int, Boolean> {
        synchronized(lock) {
            val fails = prefs.getInt(KEY_BIND_FAIL_COUNT, 0) + 1
            return if (fails >= MAX_CONSECUTIVE_FAILS) {
                prefs.edit()
                    .putInt(KEY_BIND_FAIL_COUNT, 0)
                    .putLong(KEY_BIND_LOCKOUT_UNTIL, System.currentTimeMillis() + LOCKOUT_DURATION_MS)
                    .apply()
                fails to true
            } else {
                prefs.edit().putInt(KEY_BIND_FAIL_COUNT, fails).apply()
                fails to false
            }
        }
    }

    fun resetBindFailures() {
        prefs.edit()
            .putInt(KEY_BIND_FAIL_COUNT, 0)
            .putLong(KEY_BIND_LOCKOUT_UNTIL, 0L)
            .apply()
    }

    fun clearAllowedChatIds() {
        synchronized(lock) {
            prefs.edit()
                .putStringSet(KEY_ALLOWED_CHAT_IDS, emptySet())
                .putStringSet(KEY_ALLOWED_USER_IDS, emptySet())
                .apply()
        }
    }

    var timerScope: TimerScope
        get() = TimerScope.fromCode(prefs.getString(KEY_TIMER_SCOPE, TimerScope.FULL_TV.code))
        set(value) = prefs.edit().putString(KEY_TIMER_SCOPE, value.code).apply()

    var shortsMode: ShortsMode
        get() = ShortsMode.fromCode(prefs.getString(KEY_SHORTS_MODE, ShortsMode.BLOCK.code))
        set(value) = prefs.edit().putString(KEY_SHORTS_MODE, value.code).apply()

    /**
     * true = 嚴格判定（Shorts 介面／標籤＋5~62秒片長輔助）
     * false = 精準判定（僅依 Shorts 播放介面特徵與 #shorts 標籤，避免誤判一般短片）
     */
    var shortsStrictDuration: Boolean
        get() = prefs.getBoolean(KEY_SHORTS_STRICT_DURATION, true)
        set(value) = prefs.edit().putBoolean(KEY_SHORTS_STRICT_DURATION, value).apply()

    var weekdayLimitMinutes: Int
        get() = prefs.getInt(KEY_WEEKDAY_LIMIT_MIN, 30).coerceIn(5, 600)
        set(value) = prefs.edit().putInt(KEY_WEEKDAY_LIMIT_MIN, value.coerceIn(5, 600)).apply()

    var weekendLimitMinutes: Int
        get() = prefs.getInt(KEY_WEEKEND_LIMIT_MIN, 60).coerceIn(5, 600)
        set(value) = prefs.edit().putInt(KEY_WEEKEND_LIMIT_MIN, value.coerceIn(5, 600)).apply()

    var protectSettingsWhileLocked: Boolean
        get() = prefs.getBoolean(KEY_PROTECT_SETTINGS, true)
        set(value) = prefs.edit().putBoolean(KEY_PROTECT_SETTINGS, value).apply()

    var hdmi1Name: String
        get() = prefs.getString(KEY_HDMI1_NAME, "HDMI 1")?.trim().orEmpty().ifEmpty { "HDMI 1" }
        set(value) = prefs.edit().putString(KEY_HDMI1_NAME, value.trim()).apply()

    var hdmi2Name: String
        get() = prefs.getString(KEY_HDMI2_NAME, "HDMI 2")?.trim().orEmpty().ifEmpty { "HDMI 2" }
        set(value) = prefs.edit().putString(KEY_HDMI2_NAME, value.trim()).apply()

    var hdmi3Name: String
        get() = prefs.getString(KEY_HDMI3_NAME, "HDMI 3")?.trim().orEmpty().ifEmpty { "HDMI 3" }
        set(value) = prefs.edit().putString(KEY_HDMI3_NAME, value.trim()).apply()

    var morningGuardEnabled: Boolean
        get() = prefs.getBoolean(KEY_MORNING_GUARD_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_MORNING_GUARD_ENABLED, value).apply()

    var morningStartHour: Int
        get() = prefs.getInt(KEY_MORNING_START_HOUR, 4).coerceIn(0, 23)
        set(value) = prefs.edit().putInt(KEY_MORNING_START_HOUR, ((value % 24) + 24) % 24).apply()

    var morningEndHour: Int
        get() = prefs.getInt(KEY_MORNING_END_HOUR, 9).coerceIn(0, 23)
        set(value) = prefs.edit().putInt(KEY_MORNING_END_HOUR, ((value % 24) + 24) % 24).apply()

    var morningApprovedDate: String
        get() = prefs.getString(KEY_MORNING_APPROVED_DATE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_MORNING_APPROVED_DATE, value).apply()

    fun formatQuietWindowRange(): String {
        val s = String.format("%02d:00", morningStartHour)
        val e = String.format("%02d:00", morningEndHour)
        return if (morningStartHour > morningEndHour) "$s～隔日 $e" else "$s～$e"
    }

    private fun currentQuietApprovalToken(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        // Separate evening vs morning approval when window crosses midnight (e.g. 21:00 -> 09:00)
        return if (morningStartHour > morningEndHour) {
            val phase = if (hour >= morningStartHour) "pm" else "am"
            "${todayKey()}:$phase"
        } else {
            todayKey()
        }
    }

    fun isInMorningRestrictedWindow(): Boolean {
        if (!morningGuardEnabled) return false
        val start = morningStartHour
        val end = morningEndHour
        if (start == end) return false
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (start < end) {
            hour in start until end
        } else {
            // Cross-midnight window, e.g. 21:00..09:00
            hour >= start || hour < end
        }
    }

    fun isMorningLockActive(): Boolean {
        return isInMorningRestrictedWindow() && morningApprovedDate != currentQuietApprovalToken()
    }

    fun approveMorningToday() {
        morningApprovedDate = currentQuietApprovalToken()
    }

    var tvUsedSeconds: Int
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getInt(KEY_TV_USED_SEC, 0)
        }
        set(value) = prefs.edit().putInt(KEY_TV_USED_SEC, value.coerceAtLeast(0)).apply()

    var youtubeUsedSeconds: Int
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getInt(KEY_YT_USED_SEC, 0)
        }
        set(value) = prefs.edit().putInt(KEY_YT_USED_SEC, value.coerceAtLeast(0)).apply()

    var bonusMinutesToday: Int
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getInt(KEY_BONUS_MIN_TODAY, 0)
        }
        set(value) = prefs.edit().putInt(KEY_BONUS_MIN_TODAY, value).apply()

    var showBonusTimer: Boolean
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getBoolean(KEY_SHOW_BONUS_TIMER, false)
        }
        set(value) = prefs.edit().putBoolean(KEY_SHOW_BONUS_TIMER, value).apply()

    /**
     * > 0 when parent granted an exact timed break (e.g. +15 min) while TV was manually locked.
     * Automatically re-locks TV when this hits 0. -1 means inactive.
     */
    var timedGrantRemainingSec: Int
        get() = prefs.getInt(KEY_TIMED_GRANT_REM_SEC, -1)
        set(value) = prefs.edit().putInt(KEY_TIMED_GRANT_REM_SEC, value).apply()

    var unlimitedToday: Boolean
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getBoolean(KEY_UNLIMITED_TODAY, false)
        }
        set(value) = prefs.edit().putBoolean(KEY_UNLIMITED_TODAY, value).apply()

    var warned5Min: Boolean
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getBoolean(KEY_WARNED_5_MIN, false)
        }
        set(value) = prefs.edit().putBoolean(KEY_WARNED_5_MIN, value).apply()

    var warned1Min: Boolean
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getBoolean(KEY_WARNED_1_MIN, false)
        }
        set(value) = prefs.edit().putBoolean(KEY_WARNED_1_MIN, value).apply()

    var manualFullLock: Boolean
        get() = prefs.getBoolean(KEY_MANUAL_FULL_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_MANUAL_FULL_LOCK, value).apply()

    var manualYoutubeLock: Boolean
        get() = prefs.getBoolean(KEY_MANUAL_YT_LOCK, false)
        set(value) = prefs.edit().putBoolean(KEY_MANUAL_YT_LOCK, value).apply()

    var lastTimeRequestMs: Long
        get() = prefs.getLong(KEY_LAST_TIME_REQ_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_TIME_REQ_MS, value).apply()

    var waitingCustomMessageChatId: String
        get() = prefs.getString(KEY_WAITING_CUSTOM_MSG_CHAT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WAITING_CUSTOM_MSG_CHAT, value).apply()

    var waitingQuizImportChatId: String
        get() = prefs.getString(KEY_WAITING_QUIZ_IMPORT_CHAT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WAITING_QUIZ_IMPORT_CHAT, value).apply()

    var quizChallengeEnabled: Boolean
        get() = prefs.getBoolean(KEY_QUIZ_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_QUIZ_ENABLED, value).apply()

    var currentLockRoundId: Long
        get() = prefs.getLong(KEY_LOCK_ROUND_ID, 1L)
        private set(value) = prefs.edit().putLong(KEY_LOCK_ROUND_ID, value).apply()

    var wasLockedPersisted: Boolean
        get() = prefs.getBoolean(KEY_WAS_LOCKED_PERSISTED, false)
        set(value) = prefs.edit().putBoolean(KEY_WAS_LOCKED_PERSISTED, value).apply()

    var challengeUsedRoundId: Long
        get() = prefs.getLong(KEY_CHALLENGE_USED_ROUND_ID, 0L)
        set(value) = prefs.edit().putLong(KEY_CHALLENGE_USED_ROUND_ID, value).apply()

    var quizExhaustedAfterWin: Boolean
        get() {
            ensureDailyResetIfNeeded()
            return prefs.getBoolean(KEY_QUIZ_EXHAUSTED_AFTER_WIN, false)
        }
        set(value) = prefs.edit().putBoolean(KEY_QUIZ_EXHAUSTED_AFTER_WIN, value).apply()

    fun startNewLockRound() {
        synchronized(lock) {
            currentLockRoundId = currentLockRoundId + 1L
        }
    }

    fun resetChallengeForCurrentRound() {
        synchronized(lock) {
            challengeUsedRoundId = 0L
            quizExhaustedAfterWin = false
        }
    }

    fun markChallengeUsedThisRound() {
        synchronized(lock) {
            challengeUsedRoundId = currentLockRoundId
        }
    }

    fun isChallengeAlreadyUsedThisRound(): Boolean {
        return challengeUsedRoundId == currentLockRoundId
    }

    fun getQuizQuestions(): List<QuizQuestion> {
        synchronized(lock) {
            if (!prefs.getBoolean(KEY_QUIZ_BANK_INITIALIZED, false)) {
                val starter = StarterQuizBank.createDefaultQuestions()
                saveQuizQuestions(starter)
                prefs.edit().putBoolean(KEY_QUIZ_BANK_INITIALIZED, true).apply()
                return starter
            }
            val raw = prefs.getString(KEY_QUIZ_BANK_JSON, "[]") ?: "[]"
            val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
            val list = mutableListOf<QuizQuestion>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                QuizQuestion.fromJson(obj)?.let { list.add(it) }
            }
            return list
        }
    }

    fun saveQuizQuestions(questions: List<QuizQuestion>) {
        synchronized(lock) {
            val arr = JSONArray()
            questions.forEach { arr.put(it.toJson()) }
            prefs.edit()
                .putString(KEY_QUIZ_BANK_JSON, arr.toString())
                .putBoolean(KEY_QUIZ_BANK_INITIALIZED, true)
                .apply()
        }
    }

    fun appendQuizQuestions(incoming: List<QuizQuestion>): Pair<Int, Int> {
        synchronized(lock) {
            val current = getQuizQuestions().toMutableList()
            val existingKeys = current.map { it.question.trim() }.toMutableSet()
            var added = 0
            for (q in incoming) {
                val key = q.question.trim()
                if (key.isNotEmpty() && !existingKeys.contains(key)) {
                    current.add(q)
                    existingKeys.add(key)
                    added++
                }
            }
            saveQuizQuestions(current)
            return added to current.size
        }
    }

    fun clearQuizQuestions() {
        synchronized(lock) {
            prefs.edit()
                .putString(KEY_QUIZ_BANK_JSON, "[]")
                .putBoolean(KEY_QUIZ_BANK_INITIALIZED, true)
                .apply()
        }
    }

    fun canStartQuizChallengeNow(): Boolean {
        if (!quizChallengeEnabled) return false
        if (isMorningLockActive() && !manualFullLock) return false
        if (quizExhaustedAfterWin) return false
        if (isChallengeAlreadyUsedThisRound()) return false
        return getQuizQuestions().size >= 10
    }

    var tempParentUnlockUntilMs: Long
        get() = prefs.getLong(KEY_TEMP_PARENT_UNLOCK_UNTIL, 0L)
        set(value) = prefs.edit().putLong(KEY_TEMP_PARENT_UNLOCK_UNTIL, value).apply()

    fun isParentTemporarilyUnlocked(): Boolean {
        return System.currentTimeMillis() < tempParentUnlockUntilMs
    }

    fun getDailyBaseLimitMinutes(): Int =
        if (isWeekendToday()) weekendLimitMinutes else weekdayLimitMinutes

    fun getEffectiveLimitMinutes(): Int =
        (getDailyBaseLimitMinutes() + bonusMinutesToday).coerceAtLeast(0)

    fun getActiveUsedSeconds(): Int =
        if (timerScope == TimerScope.FULL_TV) tvUsedSeconds else youtubeUsedSeconds

    fun getActiveUsedMinutes(): Int = getActiveUsedSeconds() / 60

    fun getRemainingSeconds(): Int {
        if (unlimitedToday) return Int.MAX_VALUE
        val limitSec = getEffectiveLimitMinutes() * 60
        return (limitSec - getActiveUsedSeconds()).coerceAtLeast(0)
    }

    fun getRemainingMinutesCeil(): Int {
        if (unlimitedToday) return Int.MAX_VALUE
        val rem = getRemainingSeconds()
        if (rem <= 0) return 0
        return (rem + 59) / 60
    }

    fun isTimeExpired(): Boolean {
        if (unlimitedToday) return false
        return getRemainingSeconds() <= 0
    }

    fun computeActiveLockMode(): ActiveLockMode {
        if (isParentTemporarilyUnlocked()) return ActiveLockMode.NONE
        if (timedGrantRemainingSec > 0) return ActiveLockMode.NONE
        if (manualFullLock) return ActiveLockMode.FULL_TV
        if (isMorningLockActive()) return ActiveLockMode.FULL_TV
        if (isTimeExpired()) {
            return if (timerScope == TimerScope.FULL_TV) {
                ActiveLockMode.FULL_TV
            } else {
                ActiveLockMode.YOUTUBE_ONLY
            }
        }
        if (manualYoutubeLock) return ActiveLockMode.YOUTUBE_ONLY
        return ActiveLockMode.NONE
    }

    fun getLockHeadlineAndReason(): Pair<String, String> {
        return when {
            manualFullLock -> "電視休息一下" to "爸爸媽媽先把整台電視鎖起來了（作業模式）"
            isMorningLockActive() ->
                "管制時段！先問問爸爸媽媽" to "${formatQuietWindowRange()} 看電視需要先經過爸爸媽媽同意喔"
            isTimeExpired() && timerScope == TimerScope.FULL_TV ->
                "電視休息一下" to "今天看電視的時間到囉，讓眼睛休息一下吧！"
            manualYoutubeLock -> "YouTube 休息一下" to "爸爸媽媽先把 YouTube 鎖起來了"
            isTimeExpired() -> "YouTube 休息一下" to "今天看 YouTube 的時間到囉！"
            else -> "休息一下" to ""
        }
    }

    fun getLockRingLabel(): String {
        return when {
            manualFullLock -> "作業時間"
            isMorningLockActive() -> "時段管制"
            isTimeExpired() -> "時間到了"
            manualYoutubeLock -> "爸爸媽媽鎖的"
            else -> "休息中"
        }
    }

    fun addTimeMinutes(minutes: Int) {
        synchronized(lock) {
            ensureDailyResetIfNeeded()
            tempParentUnlockUntilMs = 0L
            showBonusTimer = true
            if (isInMorningRestrictedWindow()) approveMorningToday()

            // If TV is manually locked (homework mode), grant an exact timed break that re-locks automatically!
            if (manualFullLock) {
                val base = if (timedGrantRemainingSec > 0) timedGrantRemainingSec else 0
                timedGrantRemainingSec = base + minutes * 60
                val remSec = timedGrantRemainingSec
                if (remSec > 300) warned5Min = false
                if (remSec > 60) warned1Min = false
                return
            }

            // Otherwise extend today's quota cleanly
            val currentUsedMin = (getActiveUsedSeconds() + 59) / 60
            val currentLimitMin = getEffectiveLimitMinutes()
            val newTargetLimit = maxOf(currentLimitMin, currentUsedMin) + minutes
            bonusMinutesToday = newTargetLimit - getDailyBaseLimitMinutes()
            manualYoutubeLock = false
            // Reset warnings if we now have more than 5 / 1 min left
            val remSec = getRemainingSeconds()
            if (remSec > 300) warned5Min = false
            if (remSec > 60) warned1Min = false
        }
    }

    fun unlockAll() {
        synchronized(lock) {
            manualFullLock = false
            manualYoutubeLock = false
            timedGrantRemainingSec = -1
            if (isInMorningRestrictedWindow()) approveMorningToday()
            // If time had expired, grant +30 min automatically so unlock actually unlocks!
            if (!unlimitedToday && getRemainingSeconds() <= 0) {
                addTimeMinutes(30)
            }
        }
    }

    fun restoreNormalRules() {
        synchronized(lock) {
            ensureDailyResetIfNeeded()
            manualFullLock = false
            manualYoutubeLock = false
            unlimitedToday = false
            bonusMinutesToday = 0
            showBonusTimer = false
            timedGrantRemainingSec = -1
            morningApprovedDate = ""
            tempParentUnlockUntilMs = 0L
            val remSec = getRemainingSeconds()
            warned5Min = remSec <= 300
            warned1Min = remSec <= 60
        }
    }

    fun resetTodayUsage() {
        synchronized(lock) {
            tvUsedSeconds = 0
            youtubeUsedSeconds = 0
            bonusMinutesToday = 0
            warned5Min = false
            warned1Min = false
        }
    }

    fun appendWatchEntry(entry: WatchEntry) {
        synchronized(lock) {
            ensureDailyResetIfNeeded()
            val arr = try {
                JSONArray(prefs.getString(KEY_WATCH_HISTORY, "[]") ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            // Deduplicate consecutive identical entries within 2 minutes
            if (arr.length() > 0) {
                val last = arr.optJSONObject(arr.length() - 1)
                if (last != null &&
                    last.optString("title") == entry.title &&
                    last.optString("source") == entry.source &&
                    last.optBoolean("wasBlocked") == entry.wasBlocked
                ) {
                    return
                }
            }
            val obj = JSONObject().apply {
                put("ts", entry.timestampMs)
                put("time", entry.timeLabel)
                put("source", entry.source)
                put("title", entry.title)
                put("channel", entry.channel)
                put("isShort", entry.isShort)
                put("wasBlocked", entry.wasBlocked)
            }
            arr.put(obj)
            // Keep at most 120 entries per day
            val trimmed = if (arr.length() > 120) {
                JSONArray().apply {
                    for (i in arr.length() - 120 until arr.length()) {
                        put(arr.get(i))
                    }
                }
            } else arr
            prefs.edit().putString(KEY_WATCH_HISTORY, trimmed.toString()).apply()
        }
    }

    fun getWatchHistoryToday(): List<WatchEntry> {
        synchronized(lock) {
            ensureDailyResetIfNeeded()
            val arr = try {
                JSONArray(prefs.getString(KEY_WATCH_HISTORY, "[]") ?: "[]")
            } catch (_: Exception) {
                return emptyList()
            }
            val result = mutableListOf<WatchEntry>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                result.add(
                    WatchEntry(
                        timestampMs = obj.optLong("ts", 0L),
                        timeLabel = obj.optString("time", ""),
                        source = obj.optString("source", ""),
                        title = obj.optString("title", ""),
                        channel = obj.optString("channel", ""),
                        isShort = obj.optBoolean("isShort", false),
                        wasBlocked = obj.optBoolean("wasBlocked", false)
                    )
                )
            }
            return result
        }
    }
}
