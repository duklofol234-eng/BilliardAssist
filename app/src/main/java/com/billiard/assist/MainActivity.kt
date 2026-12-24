package com.billiard.assist

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.billiard.assist.capture.ScreenCaptureService
import com.billiard.assist.data.SettingsStore

class MainActivity : ComponentActivity() {

    private lateinit var settings: SettingsStore
    private lateinit var statusView: TextView
    private lateinit var lineWidthLabel: TextView
    private lateinit var colorButton: Button

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updateStatusText()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        requestScreenCapture()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            startCaptureService(result.resultCode, result.data!!)
        } else {
            Toast.makeText(this, "Захват экрана отменён", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsStore(this)
        setContentView(buildUi())
        updateStatusText()
    }

    override fun onResume() {
        super.onResume()
        updateStatusText()
    }

    private fun buildUi(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#101010"))
            setPadding(48, 96, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Billiard Assist"
            textSize = 30f
            setTextColor(Color.parseColor("#39FF14"))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(title)

        statusView = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 48)
        }
        root.addView(statusView)

        val startBtn = makeButton("ЗАПУСТИТЬ ОВЕРЛЕЙ", "#39FF14", "#000000") {
            onStartClicked()
        }
        root.addView(startBtn)

        val stopBtn = makeButton("ОСТАНОВИТЬ", "#FF4444", "#FFFFFF") {
            stopCaptureService()
        }
        root.addView(stopBtn)

        lineWidthLabel = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.LTGRAY)
            setPadding(0, 48, 0, 16)
            text = "Толщина линий: ${settings.lineWidth.toInt()} px"
        }
        root.addView(lineWidthLabel)

        val seekBar = SeekBar(this).apply {
            max = 24
            progress = (settings.lineWidth - 4f).toInt().coerceIn(0, 24)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = (progress + 4).toFloat()
                    settings.lineWidth = value
                    lineWidthLabel.text = "Толщина линий: ${value.toInt()} px"
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(
            seekBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 32 }
        )

        colorButton = makeButton(colorPresetLabel(), "#2A2A2A", "#FFFFFF") {
            settings.colorPresetIndex = settings.colorPresetIndex + 1
            colorButton.text = colorPresetLabel()
            colorButton.setTextColor(settings.primaryLineColor)
        }
        colorButton.setTextColor(settings.primaryLineColor)
        root.addView(colorButton)

        return root
    }

    private fun makeButton(
        label: String,
        bgHex: String,
        textHex: String,
        onClick: () -> Unit
    ): Button {
        return Button(this).apply {
            text = label
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(Color.parseColor(bgHex))
            setTextColor(Color.parseColor(textHex))
            setPadding(32, 32, 32, 32)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = 24
            }
        }
    }

    private fun colorPresetLabel(): String {
        val names = listOf("Неон-зелёный", "Ярко-жёлтый", "Белый", "Бирюзовый")
        val idx = settings.colorPresetIndex.coerceIn(0, names.lastIndex)
        return "Цвет линий: ${names[idx]}"
    }

    private fun onStartClicked() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разреши показ поверх других приложений", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        requestScreenCapture()
    }

    private fun requestScreenCapture() {
        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun startCaptureService(resultCode: Int, data: Intent) {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        Toast.makeText(this, "Оверлей запущен", Toast.LENGTH_SHORT).show()
    }

    private fun stopCaptureService() {
        val intent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ScreenCaptureService.ACTION_STOP
        }
        startService(intent)
        Toast.makeText(this, "Оверлей остановлен", Toast.LENGTH_SHORT).show()
    }

    private fun updateStatusText() {
        val hasOverlay = Settings.canDrawOverlays(this)
        statusView.text = if (hasOverlay) {
            "Разрешение на оверлей: ЕСТЬ"
        } else {
            "Разрешение на оверлей: НЕ ВЫДАНО"
        }
    }
}
