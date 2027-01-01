package com.tvguardian.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tvguardian.app.data.GuardPrefs
import com.tvguardian.app.model.TimerScope
import com.tvguardian.app.service.TvAccessibilityService
import com.tvguardian.app.service.TvGuardService
import com.tvguardian.app.service.TvNotificationListener

class MainActivity : Activity() {

    companion object {
        @Volatile
        var isResumed: Boolean = false
            private set
    }

    private lateinit var prefs: GuardPrefs
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var headerStatusTv: TextView
    private lateinit var permStatusTv: TextView
    private lateinit var usageStatusTv: TextView

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshDashboard()
            handler.postDelayed(this, 2000L)
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            resources.displayMetrics
        ).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = GuardPrefs(this)
        TvGuardService.start(this)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        TvGuardService.start(this)
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        isResumed = false
        handler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor("#08132B"),
                    Color.parseColor("#0F244D")
                )
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(44), dp(32), dp(44), dp(36))
        }

        // Top header bar
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleTv = TextView(this).apply {
            text = "📺 電視時間管家"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topRow.addView(titleTv)

        headerStatusTv = TextView(this).apply {
            text = "初始化中…"
            setTextColor(Color.parseColor("#FEF08A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E3A8A"))
                cornerRadius = dp(20).toFloat()
            }
        }
        topRow.addView(headerStatusTv)
        root.addView(topRow)

        // Two-column body
        val bodyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(24), 0, 0)
        }

        // Left card: Permissions & Bot status
        val leftCard = makeCard().apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(20)
            }
        }
        leftCard.addView(makeSectionTitle("🛡️ 系統權限與連線狀態"))
        permStatusTv = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setLineSpacing(dp(6).toFloat(), 1f)
        }
        leftCard.addView(permStatusTv)
        bodyRow.addView(leftCard)

        // Right card: Usage summary & actions
        val rightCard = makeCard().apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        rightCard.addView(makeSectionTitle("⏱️ 今日規則與快速操作"))
        usageStatusTv = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setLineSpacing(dp(6).toFloat(), 1f)
            setPadding(0, 0, 0, dp(16))
        }
        rightCard.addView(usageStatusTv)

        val btnConfig = makeTvButton("🤖 設定 Telegram Bot Token / PIN 碼").apply {
            setOnClickListener { promptPinThen { showConfigDialog() } }
        }
        rightCard.addView(btnConfig, makeBtnParams())

        val btnRotatePair = makeTvButton("🔑 顯示一次性配對碼（5 分鐘有效）").apply {
            setOnClickListener {
                // First-time unbound setup can display code directly; once bound, requires Parent PIN!
                if (!prefs.hasAnyAuthorizedParent()) {
                    showPairingCodeDialog()
                } else {
                    promptPinThen { showPairingCodeDialog() }
                }
            }
        }
        rightCard.addView(btnRotatePair, makeBtnParams())

        val btnTestMsg = makeTvButton("📢 測試「大會報告」彈窗").apply {
            setOnClickListener {
                TvGuardService.instance?.showBroadcastPopup("來吃飯囉")
            }
        }
        rightCard.addView(btnTestMsg, makeBtnParams())

        val btnOverlayPerm = makeTvButton("⚙️ 開啟懸浮視窗權限設定").apply {
            setOnClickListener {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (_: Exception) {
                    try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
                }
            }
        }
        rightCard.addView(btnOverlayPerm, makeBtnParams())

        val btnAccPerm = makeTvButton("⚙️ 開啟無障礙服務設定").apply {
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (_: Exception) {
                    try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
                }
            }
        }
        rightCard.addView(btnAccPerm, makeBtnParams())

        bodyRow.addView(rightCard)
        root.addView(bodyRow)

        val tipTv = TextView(this).apply {
            text = "💡 提示：建議使用 Mac 附帶的 setup_tv.sh 腳本透過 Wi-Fi 一鍵授權並填入 Bot Token，完全不用拿遙控器打字。"
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(22), 0, 0)
        }
        root.addView(tipTv)

        scroll.addView(root)
        setContentView(scroll)
        btnConfig.requestFocus()
    }

    private fun refreshDashboard() {
        prefs.ensureDailyResetIfNeeded()
        val svc = TvGuardService.instance
        val bot = svc?.botController

        headerStatusTv.text = bot?.statusSummary ?: "服務啟動中…"

        val hasOverlay = Settings.canDrawOverlays(this)
        val hasAcc = TvAccessibilityService.instance != null
        val hasNotif = TvNotificationListener.isConnected
        val hasUsage = hasUsageStatsPermission()
        val hasToken = prefs.botToken.isNotBlank()
        val boundChats = prefs.getAllowedChatIds().size
        val boundUsers = prefs.getAllowedUserIds().size
        val codeRemSec = prefs.getActivePairingCodeRemainingSec()

        permStatusTv.text = buildString {
            appendLine("${icon(svc != null)} 背景守護服務（Foreground Service）")
            appendLine("${icon(hasOverlay)} 懸浮視窗權限（蓋過所有 App 與 HDMI）")
            appendLine("${icon(hasAcc)} 無障礙守護服務（鎖定與 Shorts 偵測）")
            appendLine("${icon(hasNotif)} 影片資訊監聽（讀取 YouTube 片名）")
            appendLine("${icon(hasUsage)} 使用量存取權限（HDMI / App 切換偵測）")
            appendLine("${icon(hasToken)} Telegram Bot Token：${if (hasToken) "已設定" else "尚未設定"}")
            appendLine("${icon(boundChats > 0 && boundUsers > 0)} 已授權家長：$boundUsers 位（聊天室 $boundChats 個）")
            if (codeRemSec > 0) {
                append("🔑 一次性配對碼有效中（剩約 ${(codeRemSec + 59) / 60} 分鐘，已隱藏）")
            } else {
                append("🔒 一次性配對碼已隱藏（請點右側「顯示一次性配對碼」取得）")
            }
        }

        val usedMin = prefs.getActiveUsedMinutes()
        val limitMin = prefs.getEffectiveLimitMinutes()
        val scopeLabel = if (prefs.timerScope == TimerScope.FULL_TV) {
            "整台電視（含所有 App 與 HDMI）"
        } else {
            "僅計算 YouTube"
        }
        usageStatusTv.text = buildString {
            appendLine("• 計時範圍：$scopeLabel")
            appendLine("• 今日已看：$usedMin ／ $limitMin 分鐘")
            appendLine("• 平日／假日上限：${prefs.weekdayLimitMinutes} 分 ／ ${prefs.weekendLimitMinutes} 分")
            appendLine("• 管制時段（${prefs.formatQuietWindowRange()} 需同意）：${if (prefs.morningGuardEnabled) "開啟" else "關閉"}")
            appendLine("• Shorts 規則：${prefs.shortsMode.label}")
            append("• 家長 PIN 碼：${if (prefs.isDefaultPin()) "⚠️ 尚未修改預設值" else "已設定（••••）"}")
        }
    }

    private fun icon(ok: Boolean): String = if (ok) "✅" else "⚠️"

    private fun hasUsageStatsPermission(): Boolean {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    private fun promptPinThen(onSuccess: () -> Unit) {
        if (prefs.botToken.isBlank() && prefs.isDefaultPin()) {
            onSuccess()
            return
        }
        val lockoutSec = prefs.getTvPinLockoutRemainingSec()
        if (lockoutSec > 0) {
            AlertDialog.Builder(this)
                .setTitle("🔒 PIN 鍵盤已暫時鎖定")
                .setMessage("連續輸入錯誤次數過多，請等待約 ${(lockoutSec + 59) / 60} 分鐘後再試。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }
        val input = EditText(this).apply {
            hint = "輸入 4 位數家長 PIN 碼"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("🔑 請輸入家長 PIN 碼")
            .setView(input)
            .setPositiveButton("確認") { _, _ ->
                if (prefs.verifyParentPin(input.text.toString())) {
                    prefs.resetTvPinFailures()
                    onSuccess()
                } else {
                    val (_, lockedOut) = prefs.recordTvPinFailure()
                    if (lockedOut) {
                        TvGuardService.instance?.botController?.notifyParents(
                            "⚠️ 安全提醒：電視設定頁連續輸入錯誤家長 PIN 碼 5 次，已自動鎖定 PIN 鍵盤 5 分鐘！"
                        )
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showPairingCodeDialog() {
        val code = prefs.generateExpiringPairingCode()
        refreshDashboard()
        AlertDialog.Builder(this)
            .setTitle("🔑 一次性 Telegram 配對碼")
            .setMessage(
                "配對碼：$code\n\n" +
                    "請在 5 分鐘內於 Telegram 對 Bot（或家庭群組）傳送：\n" +
                    "/bind $code\n\n" +
                    "• 綁定成功後將立即作廢\n" +
                    "• 超過 5 分鐘將自動失效"
            )
            .setPositiveButton("知道了（關閉隱藏）") { _, _ -> refreshDashboard() }
            .show()
    }

    private fun showConfigDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val tokenInput = EditText(this).apply {
            hint = "Telegram Bot Token（留空代表不變更）"
        }
        val pinInput = EditText(this).apply {
            hint = "新 4 位數家長 PIN 碼（留空代表不變更）"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        layout.addView(tokenInput)
        layout.addView(pinInput)

        AlertDialog.Builder(this)
            .setTitle("🤖 設定 Bot Token 與家長 PIN 碼")
            .setView(layout)
            .setPositiveButton("儲存並連線") { _, _ ->
                val newToken = tokenInput.text.toString().trim()
                val newPin = pinInput.text.toString().trim()
                if (newToken.isNotBlank()) prefs.botToken = newToken
                if (newPin.length == 4 && newPin.all { it.isDigit() }) prefs.parentPin = newPin
                TvGuardService.instance?.reloadBotConfig()
                refreshDashboard()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun makeCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(22), dp(24), dp(22))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#132852"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#3B82F6"))
            }
        }
    }

    private fun makeSectionTitle(title: String): TextView {
        return TextView(this).apply {
            text = title
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(14))
        }
    }

    private fun makeTvButton(label: String): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            styleBtn(this, false)
            setOnFocusChangeListener { v, hasFocus -> styleBtn(v as TextView, hasFocus) }
        }
    }

    private fun styleBtn(tv: TextView, focused: Boolean) {
        tv.setTextColor(if (focused) Color.parseColor("#0F172A") else Color.WHITE)
        tv.background = GradientDrawable().apply {
            setColor(if (focused) Color.parseColor("#FDE68A") else Color.parseColor("#1E40AF"))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(2), if (focused) Color.WHITE else Color.parseColor("#3B82F6"))
        }
    }

    private fun makeBtnParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }
}
