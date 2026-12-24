package com.billiard.assist.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.billiard.assist.data.AnalysisState
import com.billiard.assist.data.FrameAnalysis
import com.billiard.assist.data.SettingsStore
import com.billiard.assist.engine.Ball
import com.billiard.assist.engine.TableBounds
import com.billiard.assist.engine.TrajectoryEngine
import com.billiard.assist.engine.Vec2
import com.billiard.assist.overlay.OverlayService

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private lateinit var settings: SettingsStore
    private val trajectoryEngine = TrajectoryEngine()

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    private var frameCount = 0
    private var lastFpsTime = 0L
    private var currentFps = 0

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        readDisplayMetrics()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification())

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            startOverlayService()
            startProjection(resultCode, resultData)
        } else {
            AnalysisState.update(FrameAnalysis(statusText = "Нет разрешения на захват"))
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun readDisplayMetrics() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi
    }

    private fun startOverlayService() {
        startService(Intent(this, OverlayService::class.java))
    }

    private fun startProjection(resultCode: Int, resultData: Intent) {
        stopProjection()

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, resultData) ?: return
        mediaProjection = projection

        val thread = HandlerThread("ScreenCaptureThread").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, handler)

        val reader = ImageReader.newInstance(
            screenWidth,
            screenHeight,
            PixelFormat.RGBA_8888,
            2
        )
        imageReader = reader

        lastFpsTime = System.currentTimeMillis()
        frameCount = 0

        reader.setOnImageAvailableListener({ ir ->
            val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                processFrame(image.width, image.height)
            } finally {
                image.close()
            }
        }, handler)

        virtualDisplay = projection.createVirtualDisplay(
            "BilliardAssistCapture",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )

        AnalysisState.update(
            FrameAnalysis(
                tableBounds = defaultTableBounds(),
                statusText = "Захват активен"
            )
        )
    }

    private fun processFrame(width: Int, height: Int) {
        frameCount++
        val now = System.currentTimeMillis()
        if (now - lastFpsTime >= 1000L) {
            currentFps = frameCount
            frameCount = 0
            lastFpsTime = now
        }

        val bounds = settings.loadTableBounds() ?: defaultTableBounds(width, height)

        val cueBall = Ball(
            id = 0,
            position = Vec2(bounds.left + bounds.width * 0.35f, bounds.top + bounds.height * 0.55f),
            radius = bounds.ballRadius
        )
        val demoTarget = Ball(
            id = 1,
            position = Vec2(bounds.left + bounds.width * 0.7f, bounds.top + bounds.height * 0.3f),
            radius = bounds.ballRadius
        )

        val bestShot = trajectoryEngine.findBestShot(
            cueBall = cueBall,
            targetBalls = listOf(demoTarget),
            table = bounds
        )

        AnalysisState.update(
            FrameAnalysis(
                tableBounds = bounds,
                cueBall = cueBall,
                targetBalls = listOf(demoTarget),
                bestShot = bestShot,
                fps = currentFps,
                statusText = if (bestShot != null) "Линия построена" else "Поиск шаров..."
            )
        )
    }

    private fun defaultTableBounds(
        w: Int = screenWidth,
        h: Int = screenHeight
    ): TableBounds {
        val marginX = w * 0.08f
        val marginY = h * 0.16f
        val radius = (minOf(w, h) * 0.025f).coerceAtLeast(16f)
        return TableBounds(
            left = marginX,
            top = marginY,
            right = w - marginX,
            bottom = h - marginY,
            ballRadius = radius
        )
    }

    private fun stopProjection() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
    }

    override fun onDestroy() {
        stopProjection()
        stopService(Intent(this, OverlayService::class.java))
        AnalysisState.reset()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Billiard Assist",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Billiard Assist активен")
            .setContentText("Оверлей траекторий запущен")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "billiard_assist_capture"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_STOP = "com.billiard.assist.action.STOP"
    }
}
