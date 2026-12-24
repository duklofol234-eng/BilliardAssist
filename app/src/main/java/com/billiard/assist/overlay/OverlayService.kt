package com.billiard.assist.overlay

import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import androidx.lifecycle.LifecycleService
import com.billiard.assist.data.SettingsStore

class OverlayService : LifecycleService() {

    private lateinit var windowManager: WindowManager
    private lateinit var settings: SettingsStore

    private var overlayView: OverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var toggleButton: Button? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        settings = SettingsStore(this)
        setupOverlayView()
        setupToggleButton()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    private fun windowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun setupOverlayView() {
        if (overlayView != null) return

        val view = OverlayView(this, settings) { isEditing, label ->
            applyTouchMode(isEditing, label)
        }
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0.8f
        }

        windowManager.addView(view, params)
        overlayView = view
        overlayParams = params
    }

    private fun setupToggleButton() {
        if (toggleButton != null) return

        val button = Button(this).apply {
            text = "ЗАДАТЬ УДАР"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(Color.parseColor("#39FF14"))
            setTextColor(Color.BLACK)
            setPadding(24, 16, 24, 16)
            setOnClickListener {
                val view = overlayView ?: return@setOnClickListener
                view.setEditMode(!view.isEditMode())
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 120
            alpha = 0.8f
        }

        windowManager.addView(button, params)
        toggleButton = button
    }

    private fun applyTouchMode(enableEdit: Boolean, label: String) {
        val view = overlayView ?: return
        val params = overlayParams ?: return
        val button = toggleButton ?: return

        button.text = label
        if (enableEdit) {
            params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            button.setBackgroundColor(Color.parseColor("#FFFF00"))
        } else {
            params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            button.setBackgroundColor(Color.parseColor("#39FF14"))
        }

        windowManager.updateViewLayout(view, params)
    }

    override fun onDestroy() {
        super.onDestroy()
        toggleButton?.let {
            try {
                windowManager.removeView(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        toggleButton = null
        overlayView = null
        overlayParams = null
    }
}
