package com.billiard.assist.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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

/**
 * Foreground-сервис для захвата экрана через MediaProjection.
 */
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

        val
