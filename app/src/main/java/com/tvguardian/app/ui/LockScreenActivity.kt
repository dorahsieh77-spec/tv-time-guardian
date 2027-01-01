package com.tvguardian.app.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.tvguardian.app.data.GuardPrefs
import com.tvguardian.app.model.ActiveLockMode
import com.tvguardian.app.service.TvGuardService
import java.lang.ref.WeakReference

/**
 * Fullscreen backing Activity for FULL_TV lock mode.
 * Bringing this Activity to the foreground pauses HDMI / Live TV / YouTube / Game activities
 * so hardware video planes and HDMI audio stop cleanly while the Lock Overlay remains on top.
 */
class LockScreenActivity : Activity() {

    companion object {
        private var activeRef: WeakReference<LockScreenActivity>? = null

        @Volatile
        var isResumed: Boolean = false
            private set

        fun finishIfActive() {
            isResumed = false
            val act = activeRef?.get() ?: return
            if (!act.isFinishing) {
                act.runOnUiThread {
                    if (!act.isFinishing) act.finish()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeRef = WeakReference(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#08142E"))
        }
        val tv = TextView(this).apply {
            text = "📺 電視時間管家鎖定中"
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 24f
            gravity = Gravity.CENTER
        }
        root.addView(
            tv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        isResumed = true
        activeRef = WeakReference(this)
        val prefs = GuardPrefs(this)
        if (prefs.computeActiveLockMode() != ActiveLockMode.FULL_TV) {
            isResumed = false
            finish()
        } else {
            TvGuardService.start(this)
        }
    }

    override fun onPause() {
        isResumed = false
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_HOME) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        if (activeRef?.get() === this) {
            activeRef = null
        }
        super.onDestroy()
    }
}
