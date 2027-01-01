package com.tvguardian.app.telegram

import android.content.Context
import com.tvguardian.app.data.GuardPrefs
import com.tvguardian.app.model.ActiveLockMode
import com.tvguardian.app.model.NowPlayingSnapshot
import com.tvguardian.app.model.QuizBankParser
import com.tvguardian.app.model.QuizType
import com.tvguardian.app.model.ShortsMode
import com.tvguardian.app.model.TimerScope
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class TelegramBotController(
    private val context: Context,
    private val prefs: GuardPrefs,
    private val snapshotProvider: () -> NowPlayingSnapshot,
    private val onStateChanged: () -> Unit,
    private val onShowBroadcastMessage: (String) -> Unit
) {

    @Volatile
    var botUsername: String = ""
        private set

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var statusSummary: String = "尚未設定 Bot Token"
        private set

    private val running = AtomicBoolean(false)
    private var activeToken: String = ""
    private var pollThread: Thread? = null
    private val sendExecutor = Executors.newSingleThreadExecutor()

    fun start() {
        val token = prefs.botToken
        if (token.isBlank()) {
            statusSummary = "尚未設定 Bot Token"
            isConnected = false
            return
        }
        if (running.get() && token == activeToken) return
        stop()
        activeToken = token
        running.set(true)
        pollThread = Thread({ pollLoop(token) }, "TelegramBotPoller").apply {
            isDaemon = true
            start()
        }
    }

    fun restartIfTokenChanged() {
        val token = prefs.botToken
        if (token != activeToken || (!running.get() && token.isNotBlank())) {
            start()
        }
    }

    fun nudgeReconnect() {
        if (prefs.botToken.isNotBlank() && !running.get()) {
            start()
        }
    }

    fun stop() {
        running.set(false)
        pollThread?.interrupt()
        pollThread = null
        isConnected = false
    }

    fun notifyParents(text: String, replyMarkup: JSONObject? = null) {
        val token = prefs.botToken
        val chats = prefs.getAllowedChatIds()
        if (token.isBlank() || chats.isEmpty()) return
        sendExecutor.execute {
            val api = TelegramApiClient(token)
            for (chatId in chats) {
                api.sendMessage(chatId, text, replyMarkup)
            }
        }
    }

    fun notifyShortDetected(title: String, blocked: Boolean) {
        val text = if (blocked) {
            "🚫 小朋友在看 Shorts 短片，已經幫你擋掉了。\n片名：$title"
        } else {
            "👀 小朋友正在看 Shorts 短片（沒有擋）。\n片名：$title"
        }
        val markup = if (blocked) {
            inlineKeyboard(
                listOf(
                    btn("改成只通知", "shorts:notify"),
                    btn("知道了", "ack")
                )
            )
        } else {
            inlineKeyboard(
                listOf(
                    btn("🚫 以後直接擋", "shorts:block"),
                    btn("知道了", "ack")
                )
            )
        }
        notifyParents(text, markup)
    }

    fun sendKidMorningApprovalRequest() {
        val usedMin = prefs.getActiveUsedMinutes()
        val limitMin = prefs.getEffectiveLimitMinutes()
        val text = buildString {
            appendLine("🌙 小朋友在電視上請求「管制時段（${prefs.formatQuietWindowRange()}）看電視同意」！")
            append("今天已看：$usedMin ／ $limitMin 分鐘")
        }
        val markup = inlineKeyboard(
            listOf(
                btn("✅ 同意本時段看電視", "morning:approve"),
                btn("🙅 先不要（婉拒）", "morning:deny")
            ),
            listOf(
                btn("打開主選單", "menu:main")
            )
        )
        notifyParents(text, markup)
    }

    fun sendKidTimeRequest() {
        val usedMin = prefs.getActiveUsedMinutes()
        val limitMin = prefs.getEffectiveLimitMinutes()
        val scopeText = if (prefs.timerScope == TimerScope.FULL_TV) "整台電視" else "YouTube"
        val text = buildString {
            appendLine("🙋 小朋友在電視上按了「請爸爸媽媽加時間」！")
            append("今天 $scopeText：$usedMin / $limitMin 分鐘")
        }
        val markup = inlineKeyboard(
            listOf(
                btn("+15 分鐘", "req:add15"),
                btn("+30 分鐘", "req:add30")
            ),
            listOf(
                btn("先不加（婉拒）", "req:deny"),
                btn("打開主選單", "menu:main")
            )
        )
        notifyParents(text, markup)
    }

    private fun pollLoop(token: String) {
        val api = TelegramApiClient(token)
        statusSummary = "連線 Telegram 中…"

        // Verify bot token
        while (running.get()) {
            val me = api.getMe()
            if (me != null && me.optBoolean("ok", false)) {
                botUsername = me.optJSONObject("result")?.optString("username") ?: ""
                isConnected = true
                statusSummary = "已連線 @$botUsername"
                break
            } else {
                isConnected = false
                statusSummary = "連線失敗，重試中…"
                try {
                    Thread.sleep(5_000L)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }

        while (running.get()) {
            try {
                val offset = prefs.lastUpdateId + 1
                val resp = api.getUpdates(offset = offset, timeoutSec = 25)
                if (resp != null && resp.optBoolean("ok", false)) {
                    isConnected = true
                    statusSummary = if (botUsername.isNotEmpty()) "已連線 @$botUsername" else "已連線"
                    val results = resp.optJSONArray("result")
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val update = results.optJSONObject(i) ?: continue
                            val updateId = update.optLong("update_id", 0L)
                            if (updateId > prefs.lastUpdateId) {
                                prefs.lastUpdateId = updateId
                            }
                            handleUpdate(api, update)
                        }
                    }
                } else {
                    Thread.sleep(3_000L)
                }
            } catch (_: InterruptedException) {
                return
            } catch (_: Exception) {
                try {
                    Thread.sleep(4_000L)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun handleUpdate(api: TelegramApiClient, update: JSONObject) {
        val callback = update.optJSONObject("callback_query")
        if (callback != null) {
            handleCallback(api, callback)
            return
        }
        val message = update.optJSONObject("message")
        if (message != null) {
            handleMessage(api, message)
        }
    }

    private fun handleMessage(api: TelegramApiClient, message: JSONObject) {
        val chat = message.optJSONObject("chat") ?: return
        val from = message.optJSONObject("from") ?: return
        val userId = from.optLong("id", 0L).toString()
        val userName = from.optString("first_name", "").ifBlank { from.optString("username", "家長") }
        val chatId = chat.optLong("id", 0L).toString()
        val chatTitle = chat.optString("title", "").ifBlank {
            if (chat.optString("type", "") == "private") "私訊 ($userName)" else "群組 ($chatId)"
        }
        val text = message.optString("text", "").trim()
        val document = message.optJSONObject("document")
        if (chatId == "0" || userId == "0" || (text.isEmpty() && document == null)) return

        val cmd = text.split(" ").firstOrNull()?.substringBefore("@")?.lowercase() ?: ""

        // Handle binding with 6-digit one-time pairing code displayed on TV screen (never auto-bind!)
        if (cmd == "/bind") {
            val lockoutSec = prefs.getBindLockoutRemainingSec()
            if (lockoutSec > 0) {
                val mins = (lockoutSec + 59) / 60
                api.sendMessage(chatId, "🔒 配對碼連續輸入錯誤過多，請於 $mins 分鐘後再試。")
                return
            }
            val codeArg = text.split(Regex("\\s+")).getOrNull(1)?.trim() ?: ""
            if (codeArg.isNotEmpty() && prefs.verifyAndConsumePairingCode(codeArg)) {
                prefs.resetBindFailures()
                prefs.addAllowedChatId(chatId)
                prefs.addAllowedUserId(userId)
                prefs.setUserLabel(userId, userName)
                prefs.setChatLabel(chatId, chatTitle)
                api.sendMessage(
                    chatId,
                    "✅ 綁定成功！已授權家長帳號「$userName」與此聊天室控制電視（一次性配對碼已立即作廢）。\n" +
                        "💡 如需再授權另一位家長，請在群組中由已授權家長回覆對方訊息傳送 /addparent，或到電視通過 PIN 碼驗證產生新的一次性配對碼。\n\n" +
                        buildDashboardText(),
                    buildMainKeyboard()
                )
            } else {
                val (fails, lockedOut) = prefs.recordBindFailure()
                if (lockedOut) {
                    api.sendMessage(chatId, "🔒 配對碼連續輸入錯誤 5 次，已鎖定綁定功能 5 分鐘。")
                    notifyParents("⚠️ 安全提醒：Telegram 有人嘗試綁定並連續輸入錯誤配對碼 5 次，已自動鎖定 /bind 功能 5 分鐘。")
                } else {
                    val left = (5 - fails).coerceAtLeast(1)
                    api.sendMessage(
                        chatId,
                        "❌ 配對碼無效或已超過 5 分鐘有效期（還剩 $left 次機會）。\n請到電視「電視時間管家」點選「顯示一次性配對碼」取得新碼後輸入：/bind <6位數配對碼>"
                    )
                }
            }
            return
        }

        // Reject unauthorized chat OR unauthorized user (even inside a bound family group!)
        if (!prefs.isAuthorizedActor(chatId, userId)) {
            if (cmd == "/start") {
                val msg = if (prefs.getAllowedChatIds().contains(chatId)) {
                    "🔒 此群組已綁定，但你的帳號尚未加入家長白名單。\n請由已授權的家長在群組中回覆你的訊息並傳送 /addparent，或使用電視畫面上的 6 位數一次性配對碼傳送 /bind <配對碼>。"
                } else {
                    "🔒 此電視時間管家尚未綁定你的帳號。\n請打開電視上的「📺 電視時間管家」查看 6 位數一次性配對碼，然後在這裡傳送：\n/bind <6位數配對碼>"
                }
                api.sendMessage(chatId, msg)
            }
            return
        }

        // Authorized parent in authorized chat! Keep display labels fresh for parent management UI
        prefs.setUserLabel(userId, userName)
        prefs.setChatLabel(chatId, chatTitle)

        // Allow an authorized parent to whitelist another parent in a family group by replying with /addparent
        if (cmd == "/addparent") {
            val replyFrom = message.optJSONObject("reply_to_message")?.optJSONObject("from")
            val targetId = replyFrom?.optLong("id", 0L)?.toString() ?: "0"
            val targetName = replyFrom?.optString("first_name", "")?.ifBlank { replyFrom.optString("username", "家長") } ?: ""
            if (targetId != "0" && !replyFrom!!.optBoolean("is_bot", false)) {
                prefs.addAllowedUserId(targetId)
                prefs.setUserLabel(targetId, targetName)
                api.sendMessage(chatId, "✅ 已將「$targetName」加入家長操作白名單！現在他也可以在此群組操作電視管家了。")
            } else {
                api.sendMessage(chatId, "💡 請「回覆」另一位家長在群組發出的訊息，並輸入 `/addparent` 即可將對方加入白名單。")
            }
            return
        }
        // Handle uploaded quiz bank document (.txt / .csv / .json)
        if (document != null) {
            val fileId = document.optString("file_id", "")
            val fileName = document.optString("file_name", "題庫檔案")
            val lowerName = fileName.lowercase()
            if (fileId.isNotBlank() && (lowerName.endsWith(".txt") || lowerName.endsWith(".csv") || lowerName.endsWith(".json") || prefs.waitingQuizImportChatId == chatId)) {
                prefs.waitingQuizImportChatId = ""
                val content = api.downloadDocumentText(fileId)
                if (content.isNullOrBlank()) {
                    api.sendMessage(chatId, "❌ 讀取檔案「$fileName」失敗，請確認檔案為 UTF-8 編碼的 .txt / .csv / .json。", buildQuizKeyboard())
                } else {
                    importQuizTextAndReply(api, chatId, content, sourceLabel = "檔案「$fileName」")
                }
                return
            }
        }

        // Check if waiting for quiz text paste
        if (prefs.waitingQuizImportChatId == chatId && text.isNotEmpty() && !text.startsWith("/")) {
            prefs.waitingQuizImportChatId = ""
            importQuizTextAndReply(api, chatId, text, sourceLabel = "文字內容")
            return
        }

        // Check if waiting for custom TV broadcast message
        if (prefs.waitingCustomMessageChatId == chatId && text.isNotEmpty() && !text.startsWith("/")) {
            prefs.waitingCustomMessageChatId = ""
            onShowBroadcastMessage(text)
            api.sendMessage(
                chatId,
                "📢 已經在電視上顯示：「$text」\n\n" + buildDashboardText(),
                buildMainKeyboard()
            )
            return
        }

        when (cmd) {
            "/start", "/menu", "/status" -> {
                prefs.waitingCustomMessageChatId = ""
                prefs.waitingQuizImportChatId = ""
                api.sendMessage(chatId, buildDashboardText(), buildMainKeyboard())
            }
            "/quiz" -> {
                prefs.waitingCustomMessageChatId = ""
                prefs.waitingQuizImportChatId = ""
                api.sendMessage(chatId, buildQuizSummaryText(), buildQuizKeyboard())
            }
            "/say" -> {
                val msg = text.substringAfter(" ", "").trim()
                if (msg.isNotEmpty()) {
                    onShowBroadcastMessage(msg)
                    api.sendMessage(chatId, "📢 已經在電視上顯示：「$msg」", buildMainKeyboard())
                } else {
                    api.sendMessage(chatId, "請在 `/say` 後面加上要顯示的文字，例如：`/say 來吃飯囉`")
                }
            }
            "/lock" -> {
                prefs.tempParentUnlockUntilMs = 0L
                prefs.timedGrantRemainingSec = -1
                prefs.showBonusTimer = false
                prefs.manualFullLock = true
                onStateChanged()
                api.sendMessage(chatId, "✅ 整台電視已經鎖住（作業模式）\n\n" + buildDashboardText(), buildMainKeyboard())
            }
            "/unlock" -> {
                prefs.unlockAll()
                onStateChanged()
                api.sendMessage(chatId, "✅ 整台電視已解鎖\n\n" + buildDashboardText(), buildMainKeyboard())
            }
            else -> {
                // Ignore unrelated group chatter unless it's a private chat
                val chatType = chat.optString("type", "")
                if (chatType == "private") {
                    api.sendMessage(chatId, buildDashboardText(), buildMainKeyboard())
                }
            }
        }
    }

    private fun handleCallback(api: TelegramApiClient, callback: JSONObject) {
        val cbId = callback.optString("id", "")
        val data = callback.optString("data", "")
        val fromObj = callback.optJSONObject("from")
        val userId = fromObj?.optLong("id", 0L)?.toString() ?: "0"
        val userName = fromObj?.optString("first_name", "")?.ifBlank { fromObj.optString("username", "家長") } ?: "家長"
        val msg = callback.optJSONObject("message") ?: return
        val chatObj = msg.optJSONObject("chat")
        val chatId = chatObj?.optLong("id", 0L)?.toString() ?: return
        val chatTitle = chatObj?.optString("title", "")?.ifBlank {
            if (chatObj.optString("type", "") == "private") "私訊 ($userName)" else "群組 ($chatId)"
        } ?: "聊天室"
        val messageId = msg.optLong("message_id", 0L)

        if (!prefs.isAuthorizedActor(chatId, userId)) {
            api.answerCallbackQuery(cbId, "🔒 僅限已授權的家長帳號操作喔！")
            return
        }
        prefs.setUserLabel(userId, userName)
        prefs.setChatLabel(chatId, chatTitle)

        prefs.waitingCustomMessageChatId = ""
        prefs.waitingQuizImportChatId = ""

        when {
            data == "add:15" || data == "req:add15" -> {
                prefs.addTimeMinutes(15)
                onStateChanged()
                onShowBroadcastMessage("🎉 爸爸媽媽幫你加了 15 分鐘喔！")
                api.answerCallbackQuery(cbId, "已加 15 分鐘")
                sendDashboardWithPrefix(api, chatId, "✅ 已幫小朋友加 15 分鐘")
            }
            data == "add:30" || data == "req:add30" -> {
                prefs.addTimeMinutes(30)
                onStateChanged()
                onShowBroadcastMessage("🎉 爸爸媽媽幫你加了 30 分鐘喔！")
                api.answerCallbackQuery(cbId, "已加 30 分鐘")
                sendDashboardWithPrefix(api, chatId, "✅ 已幫小朋友加 30 分鐘")
            }
            data == "add:60" -> {
                prefs.addTimeMinutes(60)
                onStateChanged()
                onShowBroadcastMessage("🎉 爸爸媽媽幫你加了 1 小時喔！")
                api.answerCallbackQuery(cbId, "已加 1 小時")
                sendDashboardWithPrefix(api, chatId, "✅ 已幫小朋友加 1 小時")
            }
            data == "req:deny" -> {
                onShowBroadcastMessage("休息時間，保護眼睛👀✨")
                api.answerCallbackQuery(cbId, "已通知小朋友休息保護眼睛")
                api.sendMessage(chatId, "✅ 已在電視上回覆：「休息時間，保護眼睛👀✨」")
            }
            data == "morning:approve" -> {
                prefs.approveMorningToday()
                prefs.manualFullLock = false
                onStateChanged()
                onShowBroadcastMessage("🎉 爸爸媽媽同意你看電視囉！\n記得準時休息喔")
                api.answerCallbackQuery(cbId, "已同意本時段看電視")
                sendDashboardWithPrefix(api, chatId, "✅ 已同意本管制時段看電視")
            }
            data == "morning:deny" -> {
                onShowBroadcastMessage("現在是休息管制時段喔，先去休息吧！")
                api.answerCallbackQuery(cbId, "已婉拒")
                api.sendMessage(chatId, "✅ 已在電視上回覆小朋友先不要看電視。")
            }
            data == "unlimited" -> {
                prefs.unlimitedToday = true
                prefs.showBonusTimer = false
                prefs.timedGrantRemainingSec = -1
                prefs.manualFullLock = false
                prefs.manualYoutubeLock = false
                if (prefs.isInMorningRestrictedWindow()) prefs.approveMorningToday()
                onStateChanged()
                onShowBroadcastMessage("🌟 爸爸媽媽開放今天不限時間喔！")
                api.answerCallbackQuery(cbId, "今天不限制時間")
                sendDashboardWithPrefix(api, chatId, "✅ 今天已設為不限制時間")
            }
            data == "lock:yt" -> {
                prefs.tempParentUnlockUntilMs = 0L
                prefs.manualYoutubeLock = true
                onStateChanged()
                api.answerCallbackQuery(cbId, "已鎖住 YouTube")
                sendDashboardWithPrefix(api, chatId, "✅ YouTube 已經鎖住")
            }
            data == "lock:full" -> {
                prefs.tempParentUnlockUntilMs = 0L
                prefs.timedGrantRemainingSec = -1
                prefs.showBonusTimer = false
                prefs.manualFullLock = true
                onStateChanged()
                api.answerCallbackQuery(cbId, "整台電視已鎖住")
                sendDashboardWithPrefix(api, chatId, "✅ 整台電視已經鎖住（作業模式）")
            }
            data == "unlock:full" -> {
                prefs.unlockAll()
                onStateChanged()
                api.answerCallbackQuery(cbId, "已解鎖")
                sendDashboardWithPrefix(api, chatId, "✅ 整台電視已解鎖")
            }
            data == "restore" -> {
                prefs.restoreNormalRules()
                onStateChanged()
                api.answerCallbackQuery(cbId, "已恢復正常規則")
                sendDashboardWithPrefix(api, chatId, "✅ 已恢復正常規則")
            }
            data == "refresh" || data == "menu:main" -> {
                api.answerCallbackQuery(cbId, "已更新狀態")
                api.editMessageText(chatId, messageId, buildDashboardText(), buildMainKeyboard())
                    ?: api.sendMessage(chatId, buildDashboardText(), buildMainKeyboard())
            }
            data == "menu:say" -> {
                api.answerCallbackQuery(cbId)
                api.sendMessage(chatId, "📢 請選擇要傳送到電視的訊息：", buildSayKeyboard())
            }
            data.startsWith("say:preset:") -> {
                val text = data.removePrefix("say:preset:")
                onShowBroadcastMessage(text)
                api.answerCallbackQuery(cbId, "已傳送到電視")
                api.sendMessage(chatId, "📢 已經在電視上顯示：「$text」", buildSayKeyboard())
            }
            data == "say:custom" -> {
                prefs.waitingCustomMessageChatId = chatId
                api.answerCallbackQuery(cbId, "請直接輸入文字")
                api.sendMessage(chatId, "✏️ 請直接打字傳送你想顯示在電視上的訊息：")
            }
            data == "history" -> {
                api.answerCallbackQuery(cbId)
                api.sendMessage(chatId, buildHistoryText(), buildMainKeyboard())
            }
            data == "shorts:block" -> {
                prefs.shortsMode = ShortsMode.BLOCK
                api.answerCallbackQuery(cbId, "Shorts 改為直接擋")
                sendDashboardWithPrefix(api, chatId, "✅ Shorts 已改為：直接擋掉")
            }
            data == "shorts:notify" -> {
                prefs.shortsMode = ShortsMode.NOTIFY
                api.answerCallbackQuery(cbId, "Shorts 改為只通知")
                sendDashboardWithPrefix(api, chatId, "✅ Shorts 已改為：只通知（不擋）")
            }
            data == "shorts:off" -> {
                prefs.shortsMode = ShortsMode.OFF
                api.answerCallbackQuery(cbId, "已關閉 Shorts 偵測")
                sendDashboardWithPrefix(api, chatId, "✅ Shorts 偵測已關閉")
            }
            data == "scope:toggle" -> {
                prefs.timerScope = if (prefs.timerScope == TimerScope.FULL_TV) {
                    TimerScope.YOUTUBE_ONLY
                } else {
                    TimerScope.FULL_TV
                }
                onStateChanged()
                api.answerCallbackQuery(cbId, "已切換計時範圍")
                sendDashboardWithPrefix(api, chatId, "✅ 計時範圍已改為：${prefs.timerScope.label}")
            }
            data == "menu:quiz" -> {
                api.answerCallbackQuery(cbId)
                api.editMessageText(chatId, messageId, buildQuizSummaryText(), buildQuizKeyboard())
                    ?: api.sendMessage(chatId, buildQuizSummaryText(), buildQuizKeyboard())
            }
            data == "quiz:import" -> {
                prefs.waitingQuizImportChatId = chatId
                api.answerCallbackQuery(cbId, "請貼上題庫文字或傳送檔案")
                api.sendMessage(chatId, buildQuizFormatGuideText())
            }
            data == "quiz:format" -> {
                api.answerCallbackQuery(cbId)
                api.sendMessage(chatId, buildQuizFormatGuideText(), buildQuizKeyboard())
            }
            data == "quiz:preview" -> {
                api.answerCallbackQuery(cbId)
                api.sendMessage(chatId, buildQuizPreviewText(), buildQuizKeyboard())
            }
            data == "quiz:clear" -> {
                prefs.clearQuizQuestions()
                onStateChanged()
                api.answerCallbackQuery(cbId, "已清空題庫")
                api.sendMessage(chatId, "🗑️ 已清空全部題庫！你可以隨時點「➕ 匯入題庫」重新匯入新題目。\n\n" + buildQuizSummaryText(), buildQuizKeyboard())
            }
            data == "quiz:toggle" -> {
                prefs.quizChallengeEnabled = !prefs.quizChallengeEnabled
                onStateChanged()
                api.answerCallbackQuery(cbId, if (prefs.quizChallengeEnabled) "已開啟挑戰加時" else "已關閉挑戰加時")
                api.editMessageText(chatId, messageId, buildQuizSummaryText(), buildQuizKeyboard())
            }
            data == "quiz:reset_round" -> {
                prefs.resetChallengeForCurrentRound()
                onStateChanged()
                api.answerCallbackQuery(cbId, "已重置本輪挑戰機會")
                api.sendMessage(chatId, "✅ 已重新開放小朋友本輪的「🧠 挑戰加時」機會！\n\n" + buildQuizSummaryText(), buildQuizKeyboard())
            }
            data == "menu:settings" -> {
                api.answerCallbackQuery(cbId)
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
                    ?: api.sendMessage(chatId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:wd:-15" -> {
                prefs.weekdayLimitMinutes = (prefs.weekdayLimitMinutes - 15).coerceAtLeast(15)
                onStateChanged()
                api.answerCallbackQuery(cbId, "平日改為 ${prefs.weekdayLimitMinutes} 分鐘")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:wd:+15" -> {
                prefs.weekdayLimitMinutes = (prefs.weekdayLimitMinutes + 15).coerceAtMost(360)
                onStateChanged()
                api.answerCallbackQuery(cbId, "平日改為 ${prefs.weekdayLimitMinutes} 分鐘")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:we:-15" -> {
                prefs.weekendLimitMinutes = (prefs.weekendLimitMinutes - 15).coerceAtLeast(15)
                onStateChanged()
                api.answerCallbackQuery(cbId, "假日改為 ${prefs.weekendLimitMinutes} 分鐘")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:we:+15" -> {
                prefs.weekendLimitMinutes = (prefs.weekendLimitMinutes + 15).coerceAtMost(480)
                onStateChanged()
                api.answerCallbackQuery(cbId, "假日改為 ${prefs.weekendLimitMinutes} 分鐘")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:shorts:cycle" -> {
                prefs.shortsMode = when (prefs.shortsMode) {
                    ShortsMode.BLOCK -> ShortsMode.NOTIFY
                    ShortsMode.NOTIFY -> ShortsMode.OFF
                    ShortsMode.OFF -> ShortsMode.BLOCK
                }
                api.answerCallbackQuery(cbId, "Shorts：${prefs.shortsMode.label}")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:shorts:strict_toggle" -> {
                prefs.shortsStrictDuration = !prefs.shortsStrictDuration
                val label = if (prefs.shortsStrictDuration) "嚴格（含片長輔助）" else "精準（僅介面與標籤）"
                api.answerCallbackQuery(cbId, "Shorts 判定：$label")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "menu:parents" -> {
                api.answerCallbackQuery(cbId)
                api.editMessageText(chatId, messageId, buildParentsText(), buildParentsKeyboard(userId, chatId))
                    ?: api.sendMessage(chatId, buildParentsText(), buildParentsKeyboard(userId, chatId))
            }
            data.startsWith("parent:rm_user:") -> {
                val targetUid = data.removePrefix("parent:rm_user:")
                if (targetUid == userId) {
                    api.answerCallbackQuery(cbId, "不能移除目前正在操作的自己喔！")
                } else if (prefs.removeAllowedUserId(targetUid)) {
                    api.answerCallbackQuery(cbId, "已移除該家長權限")
                    api.editMessageText(chatId, messageId, buildParentsText(), buildParentsKeyboard(userId, chatId))
                } else {
                    api.answerCallbackQuery(cbId, "至少需保留 1 位已授權家長")
                }
            }
            data.startsWith("parent:rm_chat:") -> {
                val targetCid = data.removePrefix("parent:rm_chat:")
                if (targetCid == chatId) {
                    api.answerCallbackQuery(cbId, "請改從其他已綁定聊天室解除這個聊天室")
                } else if (prefs.removeAllowedChatId(targetCid)) {
                    api.answerCallbackQuery(cbId, "已解除該聊天室綁定")
                    api.editMessageText(chatId, messageId, buildParentsText(), buildParentsKeyboard(userId, chatId))
                } else {
                    api.answerCallbackQuery(cbId, "至少需保留 1 個已綁定聊天室")
                }
            }
            data == "cfg:settings_lock" -> {
                prefs.protectSettingsWhileLocked = !prefs.protectSettingsWhileLocked
                api.answerCallbackQuery(cbId, if (prefs.protectSettingsWhileLocked) "已開啟防進設定" else "已關閉防進設定")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:morning_toggle" -> {
                prefs.morningGuardEnabled = !prefs.morningGuardEnabled
                onStateChanged()
                api.answerCallbackQuery(cbId, if (prefs.morningGuardEnabled) "已開啟時段管制" else "已關閉時段管制")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:quiet:start:-1" -> {
                prefs.morningStartHour = prefs.morningStartHour - 1
                onStateChanged()
                api.answerCallbackQuery(cbId, "管制時段：${prefs.formatQuietWindowRange()}")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:quiet:start:+1" -> {
                prefs.morningStartHour = prefs.morningStartHour + 1
                onStateChanged()
                api.answerCallbackQuery(cbId, "管制時段：${prefs.formatQuietWindowRange()}")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:quiet:end:-1" -> {
                prefs.morningEndHour = prefs.morningEndHour - 1
                onStateChanged()
                api.answerCallbackQuery(cbId, "管制時段：${prefs.formatQuietWindowRange()}")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:quiet:end:+1" -> {
                prefs.morningEndHour = prefs.morningEndHour + 1
                onStateChanged()
                api.answerCallbackQuery(cbId, "管制時段：${prefs.formatQuietWindowRange()}")
                api.editMessageText(chatId, messageId, buildSettingsText(), buildSettingsKeyboard())
            }
            data == "cfg:reset_today" -> {
                prefs.resetTodayUsage()
                onStateChanged()
                api.answerCallbackQuery(cbId, "已歸零今日時間")
                sendDashboardWithPrefix(api, chatId, "✅ 已將今日觀看時間歸零")
            }
            data == "ack" -> {
                api.answerCallbackQuery(cbId, "已確認")
            }
            else -> {
                api.answerCallbackQuery(cbId)
            }
        }
    }

    private fun sendDashboardWithPrefix(api: TelegramApiClient, chatId: String, prefix: String) {
        api.sendMessage(chatId, "$prefix\n\n${buildDashboardText()}", buildMainKeyboard())
    }

    fun buildDashboardText(): String {
        prefs.ensureDailyResetIfNeeded()
        val nowTime = SimpleDateFormat("HH:mm", Locale.TAIWAN).format(Date())
        val dayType = if (prefs.isWeekendToday()) "假日" else "平日"
        val usedMin = prefs.getActiveUsedMinutes()
        val limitMin = prefs.getEffectiveLimitMinutes()
        val ytUsedMin = prefs.youtubeUsedSeconds / 60
        val remMin = prefs.getRemainingMinutesCeil()
        val lockMode = prefs.computeActiveLockMode()
        val snap = snapshotProvider()

        return buildString {
            appendLine("📺 電視時間管家（$nowTime）")
            if (prefs.timerScope == TimerScope.FULL_TV) {
                appendLine("今天整台電視：$usedMin ／ $limitMin 分鐘（$dayType）")
                if (ytUsedMin > 0) {
                    appendLine("  └ 其中 YouTube：$ytUsedMin 分鐘")
                }
            } else {
                appendLine("今天 YouTube：$usedMin ／ $limitMin 分鐘（$dayType）")
            }

            when {
                prefs.isParentTemporarilyUnlocked() -> {
                    val left = ((prefs.tempParentUnlockUntilMs - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1)
                    appendLine("🔑 家長 PIN 碼暫時解鎖中（剩約 $left 分鐘）")
                }
                prefs.timedGrantRemainingSec > 0 -> {
                    val leftMin = (prefs.timedGrantRemainingSec + 59) / 60
                    appendLine("⏱️ 臨時加時觀看中，還剩 $leftMin 分鐘（時間到自動鎖回）")
                }
                lockMode == ActiveLockMode.FULL_TV -> {
                    when {
                        prefs.manualFullLock ->
                            appendLine("📵 整台電視鎖住中（作業模式，含 HDMI 與所有 App）")
                        prefs.isMorningLockActive() ->
                            appendLine("🌙 時段管制鎖住中（${prefs.formatQuietWindowRange()} 需家長同意）")
                        else ->
                            appendLine("🔒 整台電視鎖住中（今日時間已到）")
                    }
                }
                lockMode == ActiveLockMode.YOUTUBE_ONLY -> {
                    appendLine("🔒 鎖住：${prefs.getLockHeadlineAndReason().second}")
                }
                prefs.unlimitedToday -> {
                    appendLine("🌟 今天不限制時間")
                }
                else -> {
                    appendLine("🟢 可以看，還剩 $remMin 分鐘")
                }
            }

            appendLine("Shorts：${prefs.shortsMode.label}")
            append("現在：${formatNowPlaying(snap)}")
        }
    }

    private fun formatNowPlaying(snap: NowPlayingSnapshot): String {
        if (!snap.isScreenOn) return "電視關著"
        if (snap.isDreaming) return "待機畫面（螢幕保護）"
        if (snap.isYoutube) {
            return if (snap.mediaTitle.isNotBlank()) {
                val tag = if (snap.isShortDetected) "[Shorts] " else ""
                "▶️ 正在看 YouTube：$tag${snap.mediaTitle}"
            } else {
                "正在瀏覽 YouTube"
            }
        }
        if (snap.isHdmiOrLiveTv) {
            val label = snap.hdmiSourceLabel.ifBlank { "HDMI ／ 電視節目" }
            val icon = when {
                label.contains("Switch") -> "🎮 正在玩 "
                label.contains("Apple TV") -> "🍎 正在看 "
                label.contains("第四台") -> "📺 正在看 "
                else -> "🖥️ 正在看 "
            }
            return "$icon$label"
        }
        if (snap.foregroundAppLabel.isNotBlank()) {
            return if (snap.mediaTitle.isNotBlank()) {
                "▶️ ${snap.foregroundAppLabel}：${snap.mediaTitle}"
            } else {
                "正在使用 ${snap.foregroundAppLabel}"
            }
        }
        return "Google TV 主畫面"
    }

    private fun buildHistoryText(): String {
        val list = prefs.getWatchHistoryToday()
        if (list.isEmpty()) {
            return "📜 今天還沒有觀看紀錄喔！"
        }
        return buildString {
            appendLine("📜 今天看過的內容（共 ${list.size} 筆，顯示最新 25 筆）：")
            appendLine()
            val recent = list.takeLast(25)
            for (item in recent) {
                val icon = when {
                    item.wasBlocked -> "🚫"
                    item.isShort -> "📱"
                    item.source.contains("YouTube") -> "▶️"
                    item.source.contains("HDMI") -> "🖥️"
                    else -> "📺"
                }
                val suffix = if (item.wasBlocked) "（已擋掉）" else ""
                appendLine("${item.timeLabel} $icon [${item.source}] ${item.title}$suffix")
            }
        }
    }

    private fun buildSettingsText(): String {
        return buildString {
            appendLine("⚙️ 電視時間管家・規則設定")
            appendLine("• 計時範圍：${prefs.timerScope.label}")
            appendLine("• 平日上限：${prefs.weekdayLimitMinutes} 分鐘")
            appendLine("• 假日上限：${prefs.weekendLimitMinutes} 分鐘")
            appendLine("• Shorts 規則：${prefs.shortsMode.label}（${if (prefs.shortsStrictDuration) "嚴格：含片長輔助" else "精準：僅介面與標籤"}）")
            appendLine("• 管制時段（${prefs.formatQuietWindowRange()} 需同意）：${if (prefs.morningGuardEnabled) "開啟" else "關閉"}")
            appendLine("• 鎖定時防進系統設定：${if (prefs.protectSettingsWhileLocked) "開啟" else "關閉"}")
            appendLine("• 已授權家長帳號：${prefs.getAllowedUserIds().size} 位（聊天室 ${prefs.getAllowedChatIds().size} 個）")
            append("• 電視端家長 PIN 碼：${if (prefs.isDefaultPin()) "⚠️ 尚未修改預設值（請儘速更改）" else "已設定（••••）"}")
        }
    }

    private fun buildMainKeyboard(): JSONObject {
        val shortsBtn = when (prefs.shortsMode) {
            ShortsMode.BLOCK -> btn("👀 Shorts：改成只通知", "shorts:notify")
            ShortsMode.NOTIFY -> btn("🚫 Shorts：改成直接擋", "shorts:block")
            ShortsMode.OFF -> btn("🚫 Shorts：開啟直接擋", "shorts:block")
        }
        val scopeBtn = if (prefs.timerScope == TimerScope.FULL_TV) {
            btn("⏱️ 計時：整台電視 (切僅YT)", "scope:toggle")
        } else {
            btn("⏱️ 計時：僅 YouTube (切整台)", "scope:toggle")
        }
        val rows = mutableListOf<List<JSONObject>>()
        if (prefs.isMorningLockActive()) {
            rows.add(listOf(btn("🌙 同意本時段看電視", "morning:approve")))
        }
        rows.add(
            listOf(
                btn("+15 分鐘", "add:15"),
                btn("+30 分鐘", "add:30"),
                btn("+1 小時", "add:60")
            )
        )
        rows.add(
            listOf(
                btn("今天不限制", "unlimited"),
                btn("🔒 鎖住 YouTube", "lock:yt")
            )
        )
        rows.add(
            listOf(
                btn("📵 整台鎖住（作業）", "lock:full"),
                btn("🔓 整台解鎖", "unlock:full")
            )
        )
        rows.add(
            listOf(
                btn("📢 傳訊到電視", "menu:say"),
                btn("📜 今天看過的影片", "history")
            )
        )
        rows.add(
            listOf(
                shortsBtn,
                btn("📚 題庫管理", "menu:quiz")
            )
        )
        rows.add(
            listOf(
                scopeBtn,
                btn("⚙️ 規則設定", "menu:settings")
            )
        )
        rows.add(
            listOf(
                btn("恢復正常規則", "restore"),
                btn("🔄 重新整理", "refresh")
            )
        )
        return inlineKeyboard(*rows.toTypedArray())
    }

    private fun buildSayKeyboard(): JSONObject {
        return inlineKeyboard(
            listOf(
                btn("🪑 坐好", "say:preset:坐好喔！"),
                btn("👀 離遠一點", "say:preset:離電視遠一點喔！")
            ),
            listOf(
                btn("🍚 來吃飯囉", "say:preset:來吃飯囉"),
                btn("🛁 去洗澡", "say:preset:去洗澡囉！")
            ),
            listOf(
                btn("📚 去寫作業", "say:preset:去寫作業囉！"),
                btn("😴 該睡覺了", "say:preset:該睡覺囉！")
            ),
            listOf(
                btn("✏️ 自己打字", "say:custom"),
                btn("↩️ 回主選單", "menu:main")
            )
        )
    }

    private fun importQuizTextAndReply(
        api: TelegramApiClient,
        chatId: String,
        rawText: String,
        sourceLabel: String
    ) {
        val parsed = QuizBankParser.parse(rawText)
        if (parsed.questions.isEmpty()) {
            api.sendMessage(
                chatId,
                "❌ 沒有從${sourceLabel}解析到有效題目，請檢查格式後再試一次！\n\n" + buildQuizFormatGuideText(),
                buildQuizKeyboard()
            )
            return
        }
        val (added, total) = prefs.appendQuizQuestions(parsed.questions)
        val skippedNote = if (parsed.skippedLines > 0) "（略過 ${parsed.skippedLines} 行無法辨識的內容）" else ""
        onStateChanged()
        api.sendMessage(
            chatId,
            "✅ 已從${sourceLabel}成功匯入 $added 題新題目！$skippedNote\n" +
                "目前題庫共 $total 題（需滿 10 題即可挑戰）。\n\n" + buildQuizSummaryText(),
            buildQuizKeyboard()
        )
    }

    private fun buildQuizSummaryText(): String {
        val all = prefs.getQuizQuestions()
        val tfCount = all.count { it.type == QuizType.TF }
        val mcCount = all.count { it.type == QuizType.MC }
        val roundState = when {
            prefs.quizExhaustedAfterWin -> "挑戰獎勵已用完（需休息）"
            prefs.isChallengeAlreadyUsedThisRound() -> "本輪已使用（失敗維持鎖定）"
            else -> "可挑戰"
        }
        return buildString {
            appendLine("📚 挑戰加時・題庫管理")
            appendLine("• 挑戰加時功能：${if (prefs.quizChallengeEnabled) "開啟" else "關閉"}")
            appendLine("• 過關條件：連續答對 10 題 → 獎勵 +10 分鐘")
            appendLine("• 目前題庫：共 ${all.size} 題（是非題 $tfCount 題、選擇題 $mcCount 題）")
            append("• 本輪挑戰狀態：$roundState")
            if (all.size < 10) {
                append("\n⚠️ 題庫目前少於 10 題，請先匯入至少 10 題！")
            }
        }
    }

    private fun buildQuizFormatGuideText(): String {
        return """
            📥 請直接「貼上題目文字」或「傳送 .txt / .csv / .json 檔案」到這裡即可匯入（會自動加進現有題庫並去重）！

            【最簡單文字格式（每行一題，用 | 分隔）】
            是非 | 太陽從東邊升起 | O
            是非 | 鯨魚是魚類 | X
            選擇 | 台灣最高的山是哪一座？ | 阿里山 | 玉山 | 雪山 | 陽明山 | B
            選擇 | 7 × 8 等於多少？ | 54 | 56 | 58 | 64 | 2

            • 是非題答案支援：O / X、對 / 錯、是 / 非、T / F
            • 選擇題支援 2～4 個選項，答案支援 A~D 或 1~4
            • 也可以用 Excel / Google 試算表存成 CSV，或直接丟 JSON 檔！
        """.trimIndent()
    }

    private fun buildQuizPreviewText(): String {
        val all = prefs.getQuizQuestions()
        if (all.isEmpty()) return "📋 目前題庫是空的喔！"
        return buildString {
            appendLine("📋 題庫預覽（共 ${all.size} 題，顯示前 20 題）：")
            appendLine()
            all.take(20).forEachIndexed { idx, q ->
                appendLine("${idx + 1}. [${q.type.label}] ${q.question}")
                appendLine("   答案：${q.correctAnswerLabel()}")
            }
        }
    }

    private fun buildQuizKeyboard(): JSONObject {
        return inlineKeyboard(
            listOf(
                btn("➕ 匯入題庫（貼文字或傳檔）", "quiz:import")
            ),
            listOf(
                btn("👁️ 格式說明", "quiz:format"),
                btn("📋 預覽題庫", "quiz:preview")
            ),
            listOf(
                btn(
                    "🧠 挑戰加時：${if (prefs.quizChallengeEnabled) "開" else "關"}（切換）",
                    "quiz:toggle"
                ),
                btn("🔄 重置本輪機會", "quiz:reset_round")
            ),
            listOf(
                btn("🗑️ 清空全部題庫", "quiz:clear"),
                btn("↩️ 回主選單", "menu:main")
            )
        )
    }

    private fun buildSettingsKeyboard(): JSONObject {
        return inlineKeyboard(
            listOf(
                btn("平日 -15分", "cfg:wd:-15"),
                btn("平日 +15分", "cfg:wd:+15")
            ),
            listOf(
                btn("假日 -15分", "cfg:we:-15"),
                btn("假日 +15分", "cfg:we:+15")
            ),
            listOf(
                btn("Shorts：${prefs.shortsMode.label}（切換）", "cfg:shorts:cycle"),
                btn(
                    "🎯 判定：${if (prefs.shortsStrictDuration) "嚴格" else "精準"}",
                    "cfg:shorts:strict_toggle"
                )
            ),
            listOf(
                btn("👥 家長權限管理（檢視／移除）", "menu:parents")
            ),
            listOf(
                btn(
                    "🌙 時段管制（${prefs.formatQuietWindowRange()}）：${if (prefs.morningGuardEnabled) "開" else "關"}",
                    "cfg:morning_toggle"
                )
            ),
            listOf(
                btn("開始 -1時", "cfg:quiet:start:-1"),
                btn("開始 +1時", "cfg:quiet:start:+1"),
                btn("結束 -1時", "cfg:quiet:end:-1"),
                btn("結束 +1時", "cfg:quiet:end:+1")
            ),
            listOf(
                btn(
                    "防進設定：${if (prefs.protectSettingsWhileLocked) "開" else "關"}",
                    "cfg:settings_lock"
                ),
                btn("🔄 今日計時歸零", "cfg:reset_today")
            ),
            listOf(
                btn("↩️ 回主選單", "menu:main")
            )
        )
    }

    private fun buildParentsText(): String {
        val users = prefs.getAllowedUserIds().sorted()
        val chats = prefs.getAllowedChatIds().sorted()
        return buildString {
            appendLine("👥 家長權限管理")
            appendLine()
            appendLine("【已授權家長帳號（${users.size} 位）】")
            users.forEach { uid ->
                appendLine("• 👤 ${prefs.getUserLabel(uid)}（ID: $uid）")
            }
            appendLine()
            appendLine("【已綁定聊天室／群組（${chats.size} 個）】")
            chats.forEach { cid ->
                appendLine("• 💬 ${prefs.getChatLabel(cid)}（ID: $cid）")
            }
            appendLine()
            append("💡 新增家長：在群組回覆對方訊息傳送 /addparent，或於電視輸入 PIN 碼取得 5 分鐘一次性配對碼後傳送 /bind。")
        }
    }

    private fun buildParentsKeyboard(currentUserId: String, currentChatId: String): JSONObject {
        val rows = mutableListOf<List<JSONObject>>()
        val users = prefs.getAllowedUserIds().sorted()
        if (users.size > 1) {
            users.filter { it != currentUserId }.forEach { uid ->
                rows.add(listOf(btn("❌ 移除家長：${prefs.getUserLabel(uid)}", "parent:rm_user:$uid")))
            }
        }
        val chats = prefs.getAllowedChatIds().sorted()
        if (chats.size > 1) {
            chats.filter { it != currentChatId }.forEach { cid ->
                rows.add(listOf(btn("🔌 解除綁定：${prefs.getChatLabel(cid)}", "parent:rm_chat:$cid")))
            }
        }
        rows.add(
            listOf(
                btn("↩️ 回規則設定", "menu:settings"),
                btn("🏠 回主選單", "menu:main")
            )
        )
        return inlineKeyboard(*rows.toTypedArray())
    }

    private fun btn(text: String, callbackData: String): JSONObject =
        JSONObject().apply {
            put("text", text)
            put("callback_data", callbackData)
        }

    private fun inlineKeyboard(vararg rows: List<JSONObject>): JSONObject {
        val keyboard = JSONArray()
        for (row in rows) {
            val rowArr = JSONArray()
            for (b in row) rowArr.put(b)
            keyboard.put(rowArr)
        }
        return JSONObject().apply {
            put("inline_keyboard", keyboard)
        }
    }
}
