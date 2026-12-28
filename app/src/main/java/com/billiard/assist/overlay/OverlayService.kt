package com.billiard.assist.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.billiard.assist.data.AnalysisState
import com.billiard.assist.data.SettingsStore
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class OverlayService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var settings: SettingsStore
    private lateinit var overlayView: OverlayView
    private lateinit var manualButton: Button
    private lateinit var autoButton: Button
    private lateinit var overlayParams: WindowManager.LayoutParams

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settings = SettingsStore(this)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        overlayView = OverlayView(this, settings) { editMode, stepLabel ->
            updateTouchable(editMode)
            manualButton.text = stepLabel
            styleButton(
                manualButton,
                bgHex = if (editMode) "#FFC107" else "#39FF14",
                textColor = Color.BLACK
            )
        }

        overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(overlayView, overlayParams)

        manualButton = Button(this).apply {
            text = "РУЧНОЙ"
            textSize = 12f
            isAllCaps = true
            setPadding(24, 14, 24, 14)
            setOnClickListener { overlayView.onControlButtonClicked() }
        }
        styleButton(manualButton, "#39FF14", Color.BLACK)

        autoButton = Button(this).apply {
            text = "АВТО"
            textSize = 12f
            isAllCaps = true
            setPadding(24, 14, 24, 14)
            setOnClickListener { overlayView.enableAutoMode() }
        }
        styleButton(autoButton, "#00E5FF", Color.BLACK)

        val manualParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 110
        }

        val autoParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 210
        }

        windowManager.addView(manualButton, manualParams)
        windowManager.addView(autoButton, autoParams)

        lifecycleScope.launch {
            AnalysisState.state.collectLatest { analysis ->
                overlayView.updateFromAnalysis(analysis)
            }
        }
    }

    private fun updateTouchable(touchable: Boolean) {
        if (touchable) {
            overlayParams.flags = overlayParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            overlayParams.flags = overlayParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        windowManager.updateViewLayout(overlayView, overlayParams)
    }

    private fun styleButton(button: Button, bgHex: String, textColor: Int) {
        button.setTextColor(textColor)
        button.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f
            setColor(Color.parseColor(bgHex))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::overlayView.isInitialized && overlayView.isAttachedToWindow) {
            windowManager.removeView(overlayView)
        }
        if (::manualButton.isInitialized && manualButton.isAttachedToWindow) {
            windowManager.removeView(manualButton)
        }
        if (::autoButton.isInitialized && autoButton.isAttachedToWindow) {
            windowManager.removeView(autoButton)
        }
    }
}
