package com.tvguardian.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.tvguardian.app.data.GuardPrefs
import com.tvguardian.app.model.QuizQuestion
import com.tvguardian.app.model.QuizType
import kotlin.math.cos
import kotlin.math.sin

class TvOverlays(
    private val context: Context,
    private val prefs: GuardPrefs,
    private val onDismissYoutubeLock: () -> Unit,
    private val onKidRequestMoreTime: () -> Unit,
    private val onParentPinUnlocked: () -> Unit,
    private val onPinBruteForceLocked: () -> Unit,
    private val onQuizChallengePassed: () -> Unit,
    private val onQuizChallengeFailed: (correctCount: Int, missedQuestion: String, correctAns: String) -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lockRoot: View? = null
    private var lockIsFullTv: Boolean = false
    private var lockRingView: ClockRingView? = null
    private var lockTitleView: TextView? = null
    private var lockSubtitleView: TextView? = null
    private var lockExtraHintView: TextView? = null
    private var dismissBtnView: TextView? = null
    private var requestBtnView: TextView? = null
    private var challengeBtnView: TextView? = null
    private var quizPanelHolderView: FrameLayout? = null
    private var isQuizActive: Boolean = false

    private var popupRoot: View? = null
    private var popupCountdownRunnable: Runnable? = null

    private var bannerRoot: View? = null
    private var bannerDismissRunnable: Runnable? = null

    private var countdownRoot: TextView? = null
    private var countdownBg: GradientDrawable? = null

    private fun overlayType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    fun showLockOverlay(
        isFullTvLock: Boolean,
        ringLabel: String,
        headline: String,
        subtitle: String,
        extraHint: String,
        requestButtonLabel: String = "✋  請爸爸媽媽加時間"
    ) {
        if (!Settings.canDrawOverlays(context)) return

        // Update in place if already showing with same mode
        if (lockRoot != null && lockIsFullTv == isFullTvLock) {
            lockRingView?.updateSubLabel(ringLabel)
            lockTitleView?.text = headline
            lockSubtitleView?.text = subtitle
            lockExtraHintView?.text = extraHint
            requestBtnView?.text = requestButtonLabel
            refreshChallengeButtonState()
            return
        }

        hideLockOverlay()
        lockIsFullTv = isFullTvLock

        val root = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                // Consume BACK key so kid cannot escape lock overlay
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor("#08142E"),
                    Color.parseColor("#112C63"),
                    Color.parseColor("#09193A")
                )
            )
            isFocusable = true
            isFocusableInTouchMode = true
        }

        // Main two-column layout matching Image 5
        val contentRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(64), dp(48), dp(64), dp(64))
        }

        // Left: glowing clock ring
        val clockRing = ClockRingView(context, ringLabel).apply {
            layoutParams = LinearLayout.LayoutParams(dp(260), dp(260)).apply {
                marginEnd = dp(64)
            }
        }
        lockRingView = clockRing
        contentRow.addView(clockRing)

        // Right: title, subtitle, buttons
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(dp(440), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        val titleTv = TextView(context).apply {
            text = headline
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 38f)
            typeface = Typeface.DEFAULT_BOLD
        }
        lockTitleView = titleTv
        rightCol.addView(titleTv)

        val subTv = TextView(context).apply {
            text = subtitle
            setTextColor(Color.parseColor("#DBEAFE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(0, dp(12), 0, dp(4))
        }
        lockSubtitleView = subTv
        rightCol.addView(subTv)

        val extraTv = TextView(context).apply {
            text = extraHint
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, dp(28))
        }
        lockExtraHintView = extraTv
        rightCol.addView(extraTv)

        var firstFocusView: View? = null

        if (!isFullTvLock) {
            val dismissBtn = createTvActionButton("✓  知道了").apply {
                setOnClickListener { onDismissYoutubeLock() }
            }
            dismissBtnView = dismissBtn
            firstFocusView = dismissBtn
            rightCol.addView(dismissBtn, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(58)
            ).apply { bottomMargin = dp(14) })
        }

        val requestBtn = createTvActionButton(requestButtonLabel).apply {
            setOnClickListener { onKidRequestMoreTime() }
        }
        requestBtnView = requestBtn
        if (firstFocusView == null) firstFocusView = requestBtn
        rightCol.addView(requestBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(58)
        ).apply { bottomMargin = dp(14) })

        val quizPanelHolder = FrameLayout(context).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#F207142E"))
            isClickable = true
        }
        quizPanelHolderView = quizPanelHolder

        var parentBtnRef: TextView? = null
        fun setBaseLayerInteractive(interactive: Boolean) {
            contentRow.descendantFocusability = if (interactive) {
                ViewGroup.FOCUS_AFTER_DESCENDANTS
            } else {
                ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            contentRow.visibility = if (interactive) View.VISIBLE else View.INVISIBLE
            parentBtnRef?.isFocusable = interactive
            parentBtnRef?.isFocusableInTouchMode = interactive
            parentBtnRef?.visibility = if (interactive) View.VISIBLE else View.INVISIBLE
        }

        val challengeBtn = createTvActionButton("🧠  挑戰加時（連對 10 題 +10 分鐘）").apply {
            setOnClickListener {
                if (!prefs.canStartQuizChallengeNow()) {
                    when {
                        prefs.quizExhaustedAfterWin ->
                            showWarningBanner("挑戰獎勵已經用過囉，真的要讓眼睛休息了！")
                        prefs.isChallengeAlreadyUsedThisRound() ->
                            showWarningBanner("本輪已經挑戰過囉，請先休息或詢問爸爸媽媽！")
                        prefs.getQuizQuestions().size < 10 ->
                            showWarningBanner("題庫題目未滿 10 題，請先在 Telegram 匯入題庫！")
                    }
                    return@setOnClickListener
                }
                prefs.markChallengeUsedThisRound()
                refreshChallengeButtonState()
                val picked = prefs.getQuizQuestions().shuffled().take(10)
                setBaseLayerInteractive(false)
                showQuizChallengeInside(
                    holder = quizPanelHolder,
                    questions = picked,
                    onReturnToLock = {
                        isQuizActive = false
                        quizPanelHolder.visibility = View.GONE
                        quizPanelHolder.removeAllViews()
                        setBaseLayerInteractive(true)
                        refreshChallengeButtonState()
                        firstFocusView?.requestFocus()
                    }
                )
            }
        }
        challengeBtnView = challengeBtn
        rightCol.addView(challengeBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(58)
        ))
        refreshChallengeButtonState()

        contentRow.addView(rightCol)
        root.addView(
            contentRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Bottom-center remote hint
        val hintTv = TextView(context).apply {
            text = "◉  按確認鍵選擇"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }
        root.addView(
            hintTv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(32) }
        )

        // Bottom-right Parent PIN button
        val pinPanelHolder = FrameLayout(context).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#CC050C1D"))
            isClickable = true
        }

        val parentBtn = createSmallOutlineButton("🔑 家長").apply {
            setOnClickListener {
                setBaseLayerInteractive(false)
                showPinEntryInside(pinPanelHolder, onClose = {
                    pinPanelHolder.visibility = View.GONE
                    pinPanelHolder.removeAllViews()
                    setBaseLayerInteractive(true)
                    firstFocusView?.requestFocus()
                })
            }
        }
        parentBtnRef = parentBtn
        root.addView(
            parentBtn,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                dp(44),
                Gravity.BOTTOM or Gravity.END
            ).apply {
                marginEnd = dp(36)
                bottomMargin = dp(24)
            }
        )

        root.addView(
            pinPanelHolder,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        root.addView(
            quizPanelHolder,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        )

        try {
            wm.addView(root, params)
            lockRoot = root
            mainHandler.postDelayed({ firstFocusView?.requestFocus() }, 120L)
        } catch (_: Exception) {
            lockRoot = null
        }
    }

    fun hideLockOverlay() {
        val v = lockRoot ?: return
        lockRoot = null
        lockRingView = null
        lockTitleView = null
        lockSubtitleView = null
        lockExtraHintView = null
        dismissBtnView = null
        requestBtnView = null
        challengeBtnView = null
        quizPanelHolderView = null
        isQuizActive = false
        try {
            wm.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm.removeView(v) } catch (_: Exception) {}
        }
    }

    /**
     * Giant blue popup matching Image 4 ("📢 爸爸媽媽說 / 來吃飯囉 (4)")
     */
    fun showBroadcastMessage(message: String, durationSec: Int = 10) {
        if (!Settings.canDrawOverlays(context)) return
        hideBroadcastMessage()

        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
            mainHandler.postDelayed({ try { tg.release() } catch (_: Exception) {} }, 600L)
        } catch (_: Exception) {}

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(44), dp(26), dp(44), dp(30))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#1D64EC"),
                    Color.parseColor("#1547B8")
                )
            ).apply {
                cornerRadius = dp(24).toFloat()
                setStroke(dp(3), Color.parseColor("#FEF08A"))
            }
            elevation = dp(18).toFloat()
        }

        val headerTv = TextView(context).apply {
            text = "📢  大會報告"
            setTextColor(Color.parseColor("#E0F2FE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        card.addView(headerTv)

        val bodyRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }

        val msgTv = TextView(context).apply {
            text = message
            setTextColor(Color.parseColor("#FEF9C3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (message.length <= 10) 52f else 34f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxWidth = dp(640)
        }
        bodyRow.addView(msgTv)

        val countdownTv = TextView(context).apply {
            text = durationSec.toString()
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#3B82F6"))
                setStroke(dp(2), Color.WHITE)
            }
        }
        bodyRow.addView(
            countdownTv,
            LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginStart = dp(22) }
        )

        card.addView(bodyRow)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        try {
            wm.addView(card, params)
            popupRoot = card
            var remain = durationSec
            val runnable = object : Runnable {
                override fun run() {
                    remain -= 1
                    if (remain <= 0) {
                        hideBroadcastMessage()
                    } else {
                        countdownTv.text = remain.toString()
                        mainHandler.postDelayed(this, 1000L)
                    }
                }
            }
            popupCountdownRunnable = runnable
            mainHandler.postDelayed(runnable, 1000L)
        } catch (_: Exception) {
            popupRoot = null
        }
    }

    fun isBroadcastMessageShowing(): Boolean = popupRoot != null

    fun hideBroadcastMessage() {
        popupCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        popupCountdownRunnable = null
        val v = popupRoot ?: return
        popupRoot = null
        try {
            wm.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm.removeView(v) } catch (_: Exception) {}
        }
    }

    /**
     * Non-intrusive top-right reminder pill for 5 min / 1 min alerts
     */
    fun showWarningBanner(text: String, durationMs: Long = 8000L) {
        if (!Settings.canDrawOverlays(context)) return
        hideWarningBanner()

        val pill = TextView(context).apply {
            this.text = text
            setTextColor(Color.parseColor("#FEF9C3"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(26), dp(16), dp(26), dp(16))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E60F172A"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(2), Color.parseColor("#FBBF24"))
            }
            elevation = dp(12).toFloat()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(32)
            y = if (countdownRoot != null) dp(72) else dp(28)
        }

        try {
            wm.addView(pill, params)
            bannerRoot = pill
            val r = Runnable { hideWarningBanner() }
            bannerDismissRunnable = r
            mainHandler.postDelayed(r, durationMs)
        } catch (_: Exception) {
            bannerRoot = null
        }
    }

    fun hideWarningBanner() {
        bannerDismissRunnable?.let { mainHandler.removeCallbacks(it) }
        bannerDismissRunnable = null
        val v = bannerRoot ?: return
        bannerRoot = null
        try {
            wm.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm.removeView(v) } catch (_: Exception) {}
        }
    }

    /**
     * Compact, unobtrusive top-right countdown pill shown when bonus time has been added.
     */
    fun updateBonusCountdown(remainingSeconds: Int?) {
        if (remainingSeconds == null || remainingSeconds <= 0 || !Settings.canDrawOverlays(context)) {
            hideBonusCountdown()
            return
        }

        val hours = remainingSeconds / 3600
        val mins = (remainingSeconds % 3600) / 60
        val secs = remainingSeconds % 60
        val label = if (hours > 0) {
            String.format("⏱ %d:%02d:%02d", hours, mins, secs)
        } else {
            String.format("⏱ %02d:%02d", mins, secs)
        }

        val (strokeColor, textColor) = when {
            remainingSeconds <= 60 -> Color.parseColor("#F87171") to Color.parseColor("#FEE2E2")
            remainingSeconds <= 300 -> Color.parseColor("#FBBF24") to Color.parseColor("#FEF9C3")
            else -> Color.parseColor("#60A5FA") to Color.parseColor("#F8FAFC")
        }

        val existing = countdownRoot
        if (existing != null) {
            existing.text = label
            existing.setTextColor(textColor)
            countdownBg?.setStroke(dp(1) + 1, strokeColor)
            return
        }

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#B80B1933"))
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1) + 1, strokeColor)
        }
        countdownBg = bg

        val pill = TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = bg
            elevation = dp(6).toFloat()
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(24)
            y = dp(20)
        }

        try {
            wm.addView(pill, params)
            countdownRoot = pill
        } catch (_: Exception) {
            countdownRoot = null
            countdownBg = null
        }
    }

    fun hideBonusCountdown() {
        val v = countdownRoot ?: return
        countdownRoot = null
        countdownBg = null
        try {
            wm.removeViewImmediate(v)
        } catch (_: Exception) {
            try { wm.removeView(v) } catch (_: Exception) {}
        }
    }

    fun hideAll() {
        hideLockOverlay()
        hideBroadcastMessage()
        hideWarningBanner()
        hideBonusCountdown()
    }

    private fun refreshChallengeButtonState() {
        val btn = challengeBtnView ?: return
        val inMorningOnlyLock = prefs.isMorningLockActive() && !prefs.manualFullLock
        if (!prefs.quizChallengeEnabled || inMorningOnlyLock) {
            btn.visibility = View.GONE
            return
        }
        btn.visibility = View.VISIBLE
        val bankSize = prefs.getQuizQuestions().size
        when {
            prefs.quizExhaustedAfterWin -> {
                btn.text = "😴  挑戰獎勵已用完，真的要休息囉！"
                btn.alpha = 0.55f
            }
            prefs.isChallengeAlreadyUsedThisRound() -> {
                btn.text = "🔒  本輪挑戰機會已使用"
                btn.alpha = 0.55f
            }
            bankSize < 10 -> {
                btn.text = "🧠  挑戰加時（題庫未滿 10 題）"
                btn.alpha = 0.55f
            }
            else -> {
                btn.text = "🧠  挑戰加時（連對 10 題 +10 分鐘）"
                btn.alpha = 1.0f
            }
        }
    }

    private fun playTone(toneType: Int, durationMs: Int = 220) {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
            tg.startTone(toneType, durationMs)
            mainHandler.postDelayed({ try { tg.release() } catch (_: Exception) {} }, durationMs + 300L)
        } catch (_: Exception) {}
    }

    private fun showQuizChallengeInside(
        holder: FrameLayout,
        questions: List<QuizQuestion>,
        onReturnToLock: () -> Unit
    ) {
        isQuizActive = true
        holder.visibility = View.VISIBLE
        var currentIndex = 0
        var lockedAnswer = false

        fun renderQuestion() {
            holder.removeAllViews()
            lockedAnswer = false
            val q = questions[currentIndex]

            val scrollWrap = ScrollView(context).apply {
                isFillViewport = true
                isVerticalScrollBarEnabled = false
            }

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
                setPadding(dp(44), dp(22), dp(44), dp(22))
            }

            // Top bar: title + progress + badge
            val topBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(14) }
            }

            val progressTv = TextView(context).apply {
                text = "🧠 挑戰加時  ・  第 ${currentIndex + 1} ／ ${questions.size} 題"
                setTextColor(Color.parseColor("#FEF08A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            topBar.addView(progressTv)

            val dotsText = buildString {
                for (i in questions.indices) {
                    append(
                        when {
                            i < currentIndex -> "🟢"
                            i == currentIndex -> "🟡"
                            else -> "⚪"
                        }
                    )
                }
            }
            val dotsTv = TextView(context).apply {
                text = dotsText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(0, 0, dp(14), 0)
            }
            topBar.addView(dotsTv)

            val badgeTv = TextView(context).apply {
                text = q.type.label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14), dp(5), dp(14), dp(5))
                background = GradientDrawable().apply {
                    setColor(if (q.type == QuizType.TF) Color.parseColor("#0284C7") else Color.parseColor("#7C3AED"))
                    cornerRadius = dp(16).toFloat()
                }
            }
            topBar.addView(badgeTv)
            container.addView(topBar)

            // Question card (compact padding + dynamic text size for long questions)
            val questionCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(28), dp(18), dp(28), dp(18))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#132852"))
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(2), Color.parseColor("#60A5FA"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(14) }
            }

            val qTextSizeSp = when {
                q.question.length <= 24 -> 26f
                q.question.length <= 42 -> 22f
                else -> 19f
            }
            val questionTv = TextView(context).apply {
                text = q.question
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, qTextSizeSp)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setLineSpacing(dp(4).toFloat(), 1f)
            }
            questionCard.addView(questionTv)
            container.addView(questionCard)

            // Feedback area
            val feedbackTv = TextView(context).apply {
                text = "方向鍵選擇答案，按確認鍵作答（連續答對 10 題就 +10 分鐘！）"
                setTextColor(Color.parseColor("#93C5FD"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(14))
            }
            container.addView(feedbackTv)

            fun showResultScreen(passed: Boolean, correctCount: Int, missedQ: QuizQuestion?) {
                holder.removeAllViews()
                val resCard = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(48), dp(38), dp(48), dp(38))
                    background = GradientDrawable().apply {
                        setColor(if (passed) Color.parseColor("#064E3B") else Color.parseColor("#3B0A1A"))
                        cornerRadius = dp(24).toFloat()
                        setStroke(dp(3), if (passed) Color.parseColor("#34D399") else Color.parseColor("#FB7185"))
                    }
                }

                resCard.addView(TextView(context).apply {
                    text = if (passed) "🎉 挑戰成功！連續答對 ${questions.size} 題！" else "😢 挑戰結束（答對 $correctCount ／ ${questions.size} 題）"
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                })

                val detailMsg = if (passed) {
                    "太厲害了！獎勵觀看時間 +10 分鐘 ⏱\n馬上幫你解鎖電視！"
                } else {
                    buildString {
                        if (missedQ != null) {
                            appendLine("正確答案：${missedQ.correctAnswerLabel()}")
                            if (missedQ.explanation.isNotBlank()) {
                                appendLine("💡 ${missedQ.explanation}")
                            }
                            appendLine()
                        }
                        append("本輪挑戰機會已用完，請先休息或詢問爸爸媽媽喔！")
                    }
                }

                resCard.addView(TextView(context).apply {
                    text = detailMsg
                    setTextColor(Color.parseColor("#F1F5F9"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(18), 0, dp(26))
                    setLineSpacing(dp(6).toFloat(), 1f)
                })

                if (!passed) {
                    val backBtn = createTvActionButton("✓  回到鎖定畫面").apply {
                        id = View.generateViewId()
                        gravity = Gravity.CENTER
                        nextFocusUpId = id
                        nextFocusDownId = id
                        nextFocusLeftId = id
                        nextFocusRightId = id
                        setOnClickListener { onReturnToLock() }
                        setOnKeyListener { _, keyCode, event ->
                            if (event.action == KeyEvent.ACTION_DOWN &&
                                (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                                    keyCode == KeyEvent.KEYCODE_ENTER ||
                                    keyCode == KeyEvent.KEYCODE_BACK)
                            ) {
                                onReturnToLock()
                                true
                            } else {
                                false
                            }
                        }
                    }
                    resCard.addView(backBtn, LinearLayout.LayoutParams(dp(280), dp(56)))
                    holder.post { backBtn.requestFocus() }
                    mainHandler.postDelayed({ backBtn.requestFocus() }, 140L)
                }

                holder.addView(
                    resCard,
                    FrameLayout.LayoutParams(
                        dp(700),
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.CENTER
                    )
                )

                if (passed) {
                    mainHandler.postDelayed({
                        isQuizActive = false
                        onQuizChallengePassed()
                    }, 1800L)
                }
            }

            fun handleAnswer(selectedIdx: Int) {
                if (lockedAnswer) return
                lockedAnswer = true
                if (selectedIdx == q.answerIndex) {
                    playTone(ToneGenerator.TONE_PROP_ACK, 200)
                    feedbackTv.setTextColor(Color.parseColor("#4ADE80"))
                    feedbackTv.text = "✅ 答對了！太棒了！"
                    val nextIdx = currentIndex + 1
                    if (nextIdx >= questions.size) {
                        mainHandler.postDelayed({
                            showResultScreen(passed = true, correctCount = questions.size, missedQ = null)
                        }, 650L)
                    } else {
                        currentIndex = nextIdx
                        mainHandler.postDelayed({ renderQuestion() }, 700L)
                    }
                } else {
                    playTone(ToneGenerator.TONE_PROP_NACK, 350)
                    feedbackTv.setTextColor(Color.parseColor("#FCA5A5"))
                    feedbackTv.text = "❌ 答錯囉！正確答案：${q.correctAnswerLabel()}"
                    onQuizChallengeFailed(currentIndex, q.question, q.correctAnswerLabel())
                    mainHandler.postDelayed({
                        showResultScreen(passed = false, correctCount = currentIndex, missedQ = q)
                    }, 1300L)
                }
            }

            var firstOptBtn: View? = null

            if (q.type == QuizType.TF) {
                val tfRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                val trueBtn = createTvActionButton("⭕   正確（○）").apply {
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                    setOnClickListener { handleAnswer(0) }
                }
                val falseBtn = createTvActionButton("❌   錯誤（✕）").apply {
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                    setOnClickListener { handleAnswer(1) }
                }
                firstOptBtn = trueBtn
                tfRow.addView(trueBtn, LinearLayout.LayoutParams(dp(280), dp(90)).apply { marginEnd = dp(32) })
                tfRow.addView(falseBtn, LinearLayout.LayoutParams(dp(280), dp(90)))
                container.addView(tfRow)
            } else {
                // 2x2 widescreen grid so all 4 options ALWAYS fit comfortably even when long
                val maxOptLen = q.options.maxOfOrNull { it.length } ?: 0
                val optTextSizeSp = when {
                    maxOptLen <= 12 -> 20f
                    maxOptLen <= 20 -> 17f
                    else -> 15f
                }

                val gridCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }

                var idx = 0
                while (idx < q.options.size) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(12) }
                    }
                    for (col in 0 until 2) {
                        val curIdx = idx + col
                        if (curIdx < q.options.size) {
                            val letter = ('A' + curIdx)
                            val optText = q.options[curIdx]
                            val optBtn = createTvActionButton("$letter.  $optText").apply {
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, optTextSizeSp)
                                setPadding(dp(20), dp(14), dp(20), dp(14))
                                minHeight = dp(76)
                                setLineSpacing(dp(3).toFloat(), 1f)
                                setOnClickListener { handleAnswer(curIdx) }
                            }
                            if (firstOptBtn == null) firstOptBtn = optBtn
                            row.addView(
                                optBtn,
                                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                                    if (col == 0) marginEnd = dp(14)
                                }
                            )
                        } else {
                            // Spacer to keep single odd option aligned left
                            row.addView(
                                View(context),
                                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                            )
                        }
                    }
                    gridCol.addView(row)
                    idx += 2
                }
                container.addView(gridCol)
            }

            scrollWrap.addView(
                container,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
            holder.addView(
                scrollWrap,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            holder.post { firstOptBtn?.requestFocus() }
            mainHandler.postDelayed({ firstOptBtn?.requestFocus() }, 120L)
        }

        renderQuestion()
    }

    private fun showPinEntryInside(holder: FrameLayout, onClose: () -> Unit) {
        holder.removeAllViews()
        holder.visibility = View.VISIBLE

        val entered = StringBuilder()
        val dotViews = arrayOfNulls<TextView>(4)
        var statusTv: TextView? = null
        var virtualPadContainer: LinearLayout? = null

        fun refreshDots() {
            for (i in 0 until 4) {
                val filled = i < entered.length
                val v = dotViews[i] ?: continue
                v.text = if (filled) "●" else "○"
                v.setTextColor(if (filled) Color.parseColor("#FEF08A") else Color.parseColor("#64748B"))
                v.background = pinBoxBackground(i == entered.length)
            }
        }

        fun formatLockoutText(remSec: Int): String {
            val m = remSec / 60
            val s = remSec % 60
            return "🔒 連續輸錯 5 次，PIN 鍵盤暫時鎖定（剩 ${m} 分 ${s} 秒）"
        }

        fun appendDigit(d: Int) {
            val lockoutSec = prefs.getTvPinLockoutRemainingSec()
            if (lockoutSec > 0) {
                playTone(ToneGenerator.TONE_PROP_NACK, 260)
                statusTv?.text = formatLockoutText(lockoutSec)
                return
            }
            if (entered.length >= 4) return
            entered.append(d)
            statusTv?.text = ""
            refreshDots()
            if (entered.length == 4) {
                val code = entered.toString()
                if (prefs.verifyParentPin(code)) {
                    prefs.resetTvPinFailures()
                    playTone(ToneGenerator.TONE_PROP_ACK, 180)
                    onClose()
                    onParentPinUnlocked()
                } else {
                    playTone(ToneGenerator.TONE_PROP_NACK, 300)
                    val (fails, lockedOut) = prefs.recordTvPinFailure()
                    if (lockedOut) {
                        statusTv?.text = formatLockoutText(prefs.getTvPinLockoutRemainingSec())
                        onPinBruteForceLocked()
                    } else {
                        val remainTries = (5 - fails).coerceAtLeast(1)
                        statusTv?.text = "❌ PIN 碼錯誤（還剩 $remainTries 次機會）"
                    }
                    mainHandler.postDelayed({
                        entered.clear()
                        refreshDots()
                    }, 450L)
                }
            }
        }

        fun backspaceDigit() {
            if (entered.isNotEmpty()) {
                entered.deleteCharAt(entered.length - 1)
                statusTv?.text = ""
                refreshDots()
            } else {
                onClose()
            }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(26), dp(32), dp(26))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F234B"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(2), Color.parseColor("#60A5FA"))
            }
        }

        card.addView(TextView(context).apply {
            text = "🔑 家長 PIN 碼解鎖"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
        })

        card.addView(TextView(context).apply {
            text = "請直接按遙控器數字鍵 0～9\n螢幕隱藏為 ●，輸滿 4 碼自動解鎖"
            setTextColor(Color.parseColor("#93C5FD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(8), 0, dp(20))
        })

        // Invisible focusable key catcher so numeric keys 0-9 work immediately without revealing any digit
        val keyCatcher = TextView(context).apply {
            text = "🔒 隱密數字鍵輸入就緒（按遙控器 0～9）"
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            isFocusable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E3A8A"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(2), Color.parseColor("#FDE047"))
            }
            setOnFocusChangeListener { v, hasFocus ->
                v.background = GradientDrawable().apply {
                    setColor(if (hasFocus) Color.parseColor("#1E3A8A") else Color.parseColor("#1E293B"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(2), if (hasFocus) Color.parseColor("#FDE047") else Color.parseColor("#475569"))
                }
            }
        }

        fun handleNumericKey(keyCode: Int, event: KeyEvent): Boolean {
            if (event.action != KeyEvent.ACTION_DOWN) return false
            return when (keyCode) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                    appendDigit(keyCode - KeyEvent.KEYCODE_0)
                    true
                }
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
                    appendDigit(keyCode - KeyEvent.KEYCODE_NUMPAD_0)
                    true
                }
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_CLEAR -> {
                    backspaceDigit()
                    true
                }
                KeyEvent.KEYCODE_BACK -> {
                    onClose()
                    true
                }
                else -> false
            }
        }

        keyCatcher.setOnKeyListener { _, keyCode, event -> handleNumericKey(keyCode, event) }

        val dotsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        for (idx in 0 until 4) {
            val box = TextView(context).apply {
                text = "○"
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isFocusable = false
                background = pinBoxBackground(idx == 0)
            }
            dotViews[idx] = box
            dotsRow.addView(
                box,
                LinearLayout.LayoutParams(dp(68), dp(74)).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
            )
        }
        card.addView(dotsRow)

        card.addView(
            keyCatcher,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) }
        )

        val initLockout = prefs.getTvPinLockoutRemainingSec()
        val errTv = TextView(context).apply {
            text = if (initLockout > 0) formatLockoutText(initLockout) else ""
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
        }
        statusTv = errTv
        card.addView(errTv)

        // Optional compact on-screen keypad (hidden by default; only for remotes without physical 0-9 keys)
        val padBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 0, 0, dp(12))
        }
        virtualPadContainer = padBox
        val padRows = listOf(
            listOf(1, 2, 3, 4, 5),
            listOf(6, 7, 8, 9, 0)
        )
        var firstPadBtn: View? = null
        for (nums in padRows) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (n in nums) {
                val b = createSmallOutlineButton(n.toString()).apply {
                    setOnClickListener { appendDigit(n) }
                    setOnKeyListener { _, keyCode, event -> handleNumericKey(keyCode, event) }
                }
                if (firstPadBtn == null) firstPadBtn = b
                row.addView(
                    b,
                    LinearLayout.LayoutParams(dp(58), dp(46)).apply {
                        marginStart = dp(4)
                        marginEnd = dp(4)
                        bottomMargin = dp(8)
                    }
                )
            }
            padBox.addView(row)
        }
        card.addView(padBox)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val clearBtn = createSmallOutlineButton("⌫ 清除").apply {
            setOnClickListener {
                entered.clear()
                statusTv?.text = ""
                refreshDots()
                keyCatcher.requestFocus()
            }
            setOnKeyListener { _, keyCode, event -> handleNumericKey(keyCode, event) }
        }
        val togglePadBtn = createSmallOutlineButton("⌨️ 無數字鍵盤").apply {
            setOnClickListener {
                val showing = virtualPadContainer?.visibility == View.VISIBLE
                virtualPadContainer?.visibility = if (showing) View.GONE else View.VISIBLE
                if (!showing) {
                    firstPadBtn?.requestFocus()
                } else {
                    keyCatcher.requestFocus()
                }
            }
            setOnKeyListener { _, keyCode, event -> handleNumericKey(keyCode, event) }
        }
        val cancelBtn = createSmallOutlineButton("取消").apply {
            setOnClickListener { onClose() }
            setOnKeyListener { _, keyCode, event -> handleNumericKey(keyCode, event) }
        }

        btnRow.addView(clearBtn, LinearLayout.LayoutParams(dp(118), dp(46)).apply { marginEnd = dp(12) })
        btnRow.addView(togglePadBtn, LinearLayout.LayoutParams(dp(172), dp(46)).apply { marginEnd = dp(12) })
        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(dp(100), dp(46)))
        card.addView(btnRow)

        holder.addView(
            card,
            FrameLayout.LayoutParams(
                dp(540),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        holder.post { keyCatcher.requestFocus() }
        mainHandler.postDelayed({ keyCatcher.requestFocus() }, 100L)
    }

    private fun pinBoxBackground(focused: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            setColor(if (focused) Color.parseColor("#1D4ED8") else Color.parseColor("#1E293B"))
            cornerRadius = dp(12).toFloat()
            setStroke(
                dp(if (focused) 3 else 2),
                if (focused) Color.parseColor("#FDE047") else Color.parseColor("#475569")
            )
        }
    }

    private fun createTvActionButton(label: String): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(24), 0, dp(24), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            applyActionButtonStyle(this, false)
            setOnFocusChangeListener { v, hasFocus ->
                applyActionButtonStyle(v as TextView, hasFocus)
            }
        }
    }

    private fun applyActionButtonStyle(tv: TextView, focused: Boolean) {
        if (focused) {
            tv.setTextColor(Color.parseColor("#1E293B"))
            tv.background = GradientDrawable().apply {
                setColor(Color.parseColor("#FDE68A"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(3), Color.WHITE)
            }
        } else {
            tv.setTextColor(Color.WHITE)
            tv.background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E40AF"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#60A5FA"))
            }
        }
    }

    private fun createSmallOutlineButton(label: String): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setPadding(dp(20), 0, dp(20), 0)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            applyOutlineButtonStyle(this, false)
            setOnFocusChangeListener { v, hasFocus ->
                applyOutlineButtonStyle(v as TextView, hasFocus)
            }
        }
    }

    private fun applyOutlineButtonStyle(tv: TextView, focused: Boolean) {
        tv.setTextColor(if (focused) Color.parseColor("#0F172A") else Color.parseColor("#E2E8F0"))
        tv.background = GradientDrawable().apply {
            setColor(if (focused) Color.parseColor("#FDE68A") else Color.parseColor("#331E3A8A"))
            cornerRadius = dp(10).toFloat()
            setStroke(dp(2), if (focused) Color.WHITE else Color.parseColor("#60A5FA"))
        }
    }

    /**
     * Custom glowing amber clock circle matching Image 5
     */
    private class ClockRingView(context: Context, private var subLabel: String) : View(context) {
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#55FBBF24")
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#FEF08A")
        }
        private val innerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#142C63")
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#93C5FD")
            strokeCap = Paint.Cap.ROUND
        }
        private val mainTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DBEAFE")
            textAlign = Paint.Align.CENTER
        }

        fun updateSubLabel(label: String) {
            subLabel = label
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = (minOf(width, height) / 2f) - 24f

            canvas.drawCircle(cx, cy, radius, innerFillPaint)

            glowPaint.strokeWidth = 22f
            canvas.drawCircle(cx, cy, radius, glowPaint)

            ringPaint.strokeWidth = 10f
            val rect = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
            canvas.drawOval(rect, ringPaint)

            // 12 clock tick marks
            tickPaint.strokeWidth = 4f
            for (i in 0 until 12) {
                val angle = Math.toRadians((i * 30).toDouble())
                val rOuter = radius - 16f
                val rInner = radius - 28f
                canvas.drawLine(
                    cx + (rInner * cos(angle)).toFloat(),
                    cy + (rInner * sin(angle)).toFloat(),
                    cx + (rOuter * cos(angle)).toFloat(),
                    cy + (rOuter * sin(angle)).toFloat(),
                    tickPaint
                )
            }

            mainTextPaint.textSize = radius * 0.42f
            canvas.drawText("休息", cx, cy + (radius * 0.04f), mainTextPaint)

            subTextPaint.textSize = radius * 0.16f
            canvas.drawText(subLabel, cx, cy + (radius * 0.34f), subTextPaint)
        }
    }
}
