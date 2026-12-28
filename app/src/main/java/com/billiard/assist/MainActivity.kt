package com.billiard.assist

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.billiard.assist.capture.ScreenCaptureService
import com.billiard.assist.data.AnalysisState
import com.billiard.assist.data.SettingsStore
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var settings: SettingsStore
    private lateinit var statusTextView: TextView
    private lateinit var fpsTextView: TextView
    private lateinit var lineWidthLabel: TextView
    private lateinit var colorButtons: List<Pair<Int, View>>

    // Цвета темы (в стиле нашего логотипа)
    private val bgColor = Color.parseColor("#0B1118")
    private val cardColor = Color.parseColor("#131D29")
    private val cardStroke = Color.parseColor("#1E2F42")
    private val neonCyan = Color.parseColor("#00E5FF")
    private val neonGreen = Color.parseColor("#39FF14")
    private val textPrimary = Color.parseColor("#F2F7FA")
    private val textSecondary = Color.parseColor("#8FA3B8")
    private val dangerRed = Color.parseColor("#FF4D6D")

    private val capturePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }
                Toast.makeText(this, "Оверлей запущен", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Нужно разрешение на захват экрана", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = SettingsStore(this)
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor

        setContentView(buildUi())

        lifecycleScope.launch {
            AnalysisState.state.collectLatest { analysis ->
                statusTextView.text = analysis.statusText.ifBlank { "Готов к запуску" }
                fpsTextView.text = if (analysis.fps > 0) "FPS: ${analysis.fps}" else "Ожидание"
            }
        }
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgColor)
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(32))
        }

        // --- Заголовок ---
        val badge = TextView(this).apply {
            text = "PRO EDITION"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(neonCyan)
            letterSpacing = 0.14f
        }
        root.addView(badge)

        val title = TextView(this).apply {
            text = "BILLIARD ASSIST"
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            setPadding(0, dp(2), 0, dp(4))
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = "Автопоиск шаров • Магнитная привязка • Сила удара"
            textSize = 13f
            setTextColor(textSecondary)
            setPadding(0, 0, 0, dp(22))
        }
        root.addView(subtitle)

        // --- Карточка статуса ---
        val statusCard = createCard()
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(10)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(neonGreen)
            }
        }
        statusRow.addView(dot)

        statusTextView = TextView(this).apply {
            text = "Готов к запуску"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusRow.addView(statusTextView)

        fpsTextView = TextView(this).apply {
            text = "Ожидание"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(neonCyan)
        }
        statusRow.addView(fpsTextView)

        statusCard.addView(statusRow)
        root.addView(statusCard, cardLayoutParams())

        // --- Главные кнопки управления ---
        val startBtn = Button(this).apply {
            text = "ЗАПУСТИТЬ ОВЕРЛЕЙ"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#081018"))
            background = roundedBg(neonGreen, dp(16))
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener { startOverlayFlow() }
        }
        root.addView(
            startBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                bottomMargin = dp(12)
            }
        )

        val stopBtn = Button(this).apply {
            text = "ОСТАНОВИТЬ"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(dangerRed)
            background = roundedBg(cardColor, dp(14), strokeColor = dangerRed, strokeWidth = dp(1))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnClickListener {
                stopService(Intent(this@MainActivity, ScreenCaptureService::class.java))
                Toast.makeText(this@MainActivity, "Оверлей остановлен", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(
            stopBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(20)
            }
        )

        // --- Карточка настроек линий ---
        val settingsCard = createCard()
        val settingsTitle = TextView(this).apply {
            text = "НАСТРОЙКИ ОВЕРЛЕЯ"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(neonCyan)
            letterSpacing = 0.08f
            setPadding(0, 0, 0, dp(14))
        }
        settingsCard.addView(settingsTitle)

        // Переключатель видимости
        val enableRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val enableLabel = TextView(this).apply {
            text = "Показывать линии поверх игры"
            textSize = 15f
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val enableSwitch = Switch(this).apply {
            isChecked = settings.overlayEnabled
            setOnCheckedChangeListener { _, isChecked ->
                settings.overlayEnabled = isChecked
            }
        }
        enableRow.addView(enableLabel)
        enableRow.addView(enableSwitch)
        settingsCard.addView(enableRow)

        // Толщина линий
        val currentWidth = settings.lineWidth.toInt().coerceIn(3, 18)
        lineWidthLabel = TextView(this).apply {
            text = "Толщина линий: ${currentWidth} px"
            textSize = 14f
            setTextColor(textSecondary)
            setPadding(0, 0, 0, dp(6))
        }
        settingsCard.addView(lineWidthLabel)

        val widthSeek = SeekBar(this).apply {
            max = 15
            progress = (currentWidth - 3).coerceIn(0, 15)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = progress + 3
                    settings.lineWidth = value.toFloat()
                    lineWidthLabel.text = "Толщина линий: $value px"
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        settingsCard.addView(widthSeek, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) })

        // Выбор цвета
        val colorTitle = TextView(this).apply {
            text = "Цвет траектории"
            textSize = 14f
            setTextColor(textSecondary)
            setPadding(0, 0, 0, dp(10))
        }
        settingsCard.addView(colorTitle)

        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }

        val palette = listOf(
            Color.parseColor("#39FF14"), // Неон-зелёный
            Color.parseColor("#00E5FF"), // Бирюзовый
            Color.parseColor("#FFFF00"), // Жёлтый
            Color.parseColor("#FF4D6D")  // Розовый
        )

        colorButtons = palette.map { color ->
            val swatch = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                    marginEnd = dp(14)
                }
                setOnClickListener {
                    settings.primaryLineColor = color
                    updateColorSelection(color)
                }
            }
            colorRow.addView(swatch)
            color to swatch
        }
        updateColorSelection(settings.primaryLineColor)
        settingsCard.addView(colorRow)

        root.addView(settingsCard, cardLayoutParams())

        // --- Краткая памятка ---
        val tipsCard = createCard()
        val tipsTitle = TextView(this).apply {
            text = "КАК ПОЛЬЗОВАТЬСЯ В МАТЧЕ"
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(neonCyan)
            letterSpacing = 0.08f
            setPadding(0, 0, 0, dp(8))
        }
        val tipsBody = TextView(this).apply {
            text = "• АВТО включается сразу и сам ищет шары на столе.\n" +
                "• РУЧНОЙ включает магнитную привязку: тапни рядом с шаром — точка сама встанет в центр.\n" +
                "• Сверху всегда видна шкала СИЛА: XX% с учётом угла среза."
            textSize = 13f
            setLineSpacing(dp(4).toFloat(), 1f)
            setTextColor(textSecondary)
        }
        tipsCard.addView(tipsTitle)
        tipsCard.addView(tipsBody)
        root.addView(tipsCard, cardLayoutParams())

        scroll.addView(root)
        return scroll
    }

    private fun updateColorSelection(selectedColor: Int) {
        for ((color, view) in colorButtons) {
            val isSelected = color == selectedColor
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                if (isSelected) {
                    setStroke(dp(3), Color.WHITE)
                }
            }
        }
    }

    private fun startOverlayFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Разреши показ поверх других окон",
                Toast.LENGTH_LONG
            ).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        capturePermissionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun createCard(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cardColor, dp(16), strokeColor = cardStroke, strokeWidth = dp(1))
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
    }

    private fun cardLayoutParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = dp(16)
        }
    }

    private fun roundedBg(
        fillColor: Int,
        radiusPx: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidth: Int = 0
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(fillColor)
            if (strokeWidth > 0) {
                setStroke(strokeWidth, strokeColor)
            }
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
