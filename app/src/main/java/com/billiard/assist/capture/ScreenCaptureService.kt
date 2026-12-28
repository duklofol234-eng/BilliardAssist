package com.billiard.assist.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "billiard_assist_capture"
        private const val NOTIFICATION_ID = 1001
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopSelf()
        }
    }

    private lateinit var settings: SettingsStore
    private val trajectoryEngine = TrajectoryEngine()

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDensity = 320

    private var lastFrameTimeMs = 0L
    private var isProcessing = false

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startService(Intent(this, OverlayService::class.java))
        startProjection(resultCode, resultData)

        return START_STICKY
    }

    private fun startProjection(resultCode: Int, resultData: Intent) {
        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)

        captureThread = HandlerThread("ScreenCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        // Обязательно для Android 14+ перед createVirtualDisplay
        mediaProjection?.registerCallback(projectionCallback, captureHandler)

        // Уменьшенное разрешение для высокой скорости (FPS) без нагрева телефона
        val scale = 2
        val capW = (screenWidth / scale).coerceAtLeast(1)
        val capH = (screenHeight / scale).coerceAtLeast(1)

        imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            if (isProcessing) {
                reader.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }

            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            val now = System.currentTimeMillis()
            // Ограничиваем ~10-12 кадров в секунду
            if (now - lastFrameTimeMs < 85L) {
                image.close()
                return@setOnImageAvailableListener
            }
            val dt = (now - lastFrameTimeMs).coerceAtLeast(1L)
            lastFrameTimeMs = now

            isProcessing = true
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * capW

                val bitmap = Bitmap.createBitmap(
                    capW + rowPadding / pixelStride,
                    capH,
                    Bitmap.Config.ARGB_8888
                )
                bitmap.copyPixelsFromBuffer(buffer)

                val fps = (1000f / dt).toInt().coerceIn(1, 60)
                analyzeFrame(bitmap, capW, capH, scale.toFloat(), fps)
                bitmap.recycle()
            } catch (_: Exception) {
                // Игнорируем единичные битые кадры
            } finally {
                image.close()
                isProcessing = false
            }
        }, captureHandler)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "BilliardCapture",
            capW,
            capH,
            screenDensity / scale,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )
    }

    private fun analyzeFrame(bitmap: Bitmap, w: Int, h: Int, scale: Float, fps: Int) {
        val table = settings.loadTableBounds() ?: TableBounds(
            left = screenWidth * 0.14f,
            top = screenHeight * 0.18f,
            right = screenWidth * 0.86f,
            bottom = screenHeight * 0.82f,
            ballRadius = (min(screenWidth, screenHeight) * 0.025f).coerceAtLeast(18f)
        )

        val left = (table.left / scale).toInt().coerceIn(0, w - 1)
        val top = (table.top / scale).toInt().coerceIn(0, h - 1)
        val right = (table.right / scale).toInt().coerceIn(left + 1, w)
        val bottom = (table.bottom / scale).toInt().coerceIn(top + 1, h)

        val step = 4
        val pixelsW = (right - left) / step
        val pixelsH = (bottom - top) / step
        if (pixelsW <= 4 || pixelsH <= 4) return

        // 1. Определяем доминантный цвет сукна (усреднённый HSV по сетке)
        val hsv = FloatArray(3)
        var sumH = 0f
        var sumS = 0f
        var sumV = 0f
        var count = 0

        for (y in top until bottom step step * 2) {
            for (x in left until right step step * 2) {
                val c = bitmap.getPixel(x, y)
                Color.colorToHSV(c, hsv)
                if (hsv[1] > 0.2f && hsv[2] > 0.15f) {
                    sumH += hsv[0]
                    sumS += hsv[1]
                    sumV += hsv[2]
                    count++
                }
            }
        }

        if (count == 0) return
        val feltH = sumH / count
        val feltS = sumS / count
        val feltV = sumV / count

        // 2. Ищем связные пятна (шары), которые отличаются от цвета сукна
        val visited = BooleanArray(pixelsW * pixelsH)
        val detectedBalls = mutableListOf<DetectedBlob>()

        for (gy in 0 until pixelsH) {
            for (gx in 0 until pixelsW) {
                val idx = gy * pixelsW + gx
                if (visited[idx]) continue

                val px = left + gx * step
                val py = top + gy * step
                val c = bitmap.getPixel(px, py)
                Color.colorToHSV(c, hsv)

                if (!isBallCandidate(hsv, feltH, feltS, feltV)) continue

                // BFS-заливка пятна
                val queueX = IntArray(256)
                val queueY = IntArray(256)
                var head = 0
                var tail = 0
                queueX[tail] = gx
                queueY[tail] = gy
                tail++
                visited[idx] = true

                var sumX = 0f
                var sumY = 0f
                var minX = gx
                var maxX = gx
                var minY = gy
                var maxY = gy
                var whiteScore = 0
                var blobCount = 0

                while (head < tail && tail < 250) {
                    val cx = queueX[head]
                    val cy = queueY[head]
                    head++

                    val cpx = left + cx * step
                    val cpy = top + cy * step
                    val cc = bitmap.getPixel(cpx, cpy)
                    Color.colorToHSV(cc, hsv)

                    sumX += cpx
                    sumY += cpy
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    blobCount++

                    // Белый биток: низкая насыщенность + высокая яркость
                    if (hsv[1] < 0.25f && hsv[2] > 0.72f) {
                        whiteScore++
                    }

                    val nxArr = intArrayOf(cx - 1, cx + 1, cx, cx)
                    val nyArr = intArrayOf(cy, cy, cy - 1, cy + 1)
                    for (k in 0 until 4) {
                        val nx = nxArr[k]
                        val ny = nyArr[k]
                        if (nx in 0 until pixelsW && ny in 0 until pixelsH) {
                            val nIdx = ny * pixelsW + nx
                            if (!visited[nIdx]) {
                                val nc = bitmap.getPixel(left + nx * step, top + ny * step)
                                Color.colorToHSV(nc, hsv)
                                if (isBallCandidate(hsv, feltH, feltS, feltV) && tail < 255) {
                                    visited[nIdx] = true
                                    queueX[tail] = nx
                                    queueY[tail] = ny
                                    tail++
                                }
                            }
                        }
                    }
                }

                val bw = (maxX - minX + 1) * step
                val bh = (maxY - minY + 1) * step
                val maxDim = max(bw, bh).toFloat()
                val minDim = max(1, min(bw, bh)).toFloat()
                val ratio = maxDim / minDim
                val expectedDiam = (table.ballRadius * 2f) / scale

                // Фильтр по размеру и круглости (отсеивает кий, логотипы и шум)
                if (blobCount >= 4 &&
                    ratio <= 1.75f &&
                    maxDim >= expectedDiam * 0.45f &&
                    maxDim <= expectedDiam * 1.9f
                ) {
                    val centerX = (sumX / blobCount) * scale
                    val centerY = (sumY / blobCount) * scale
                    val whiteRatio = whiteScore.toFloat() / blobCount.toFloat()
                    detectedBalls.add(DetectedBlob(Vec2(centerX, centerY), whiteRatio))
                }
            }
        }

        // 3. Отделяем биток (самый белый шар) от остальных
        var cueBlob: DetectedBlob? = null
        val targetBlobs = mutableListOf<DetectedBlob>()

        val sortedByWhite = detectedBalls.sortedByDescending { it.whiteRatio }
        if (sortedByWhite.isNotEmpty() && sortedByWhite[0].whiteRatio > 0.35f) {
            cueBlob = sortedByWhite[0]
            targetBlobs.addAll(sortedByWhite.drop(1))
        } else {
            targetBlobs.addAll(detectedBalls)
        }

        val cueBall = cueBlob?.let { Ball(0, it.pos, table.ballRadius) }
        val targetBalls = targetBlobs.mapIndexed { i, b -> Ball(i + 1, b.pos, table.ballRadius) }

        val bestShot = if (cueBall != null && targetBalls.isNotEmpty()) {
            trajectoryEngine.findBestShot(cueBall, targetBalls, table)
        } else {
            null
        }

        val status = when {
            cueBall != null && targetBalls.isNotEmpty() -> "Шары: ${targetBalls.size + 1} (биток ОК)"
            cueBall != null -> "Биток найден, жду цель"
            targetBalls.isNotEmpty() -> "Найдено шаров: ${targetBalls.size} (нет битка)"
            else -> "Ищу стол..."
        }

        AnalysisState.update(
            FrameAnalysis(
                tableBounds = table,
                cueBall = cueBall,
                targetBalls = targetBalls,
                bestShot = bestShot,
                statusText = status,
                fps = fps
            )
        )
    }

    private fun isBallCandidate(hsv: FloatArray, feltH: Float, feltS: Float, feltV: Float): Boolean {
        val dh = min(abs(hsv[0] - feltH), 360f - abs(hsv[0] - feltH))
        val ds = abs(hsv[1] - feltS)
        val dv = abs(hsv[2] - feltV)
        val isDifferentFromFelt = dh > 26f || ds > 0.25f || dv > 0.28f
        val isWhiteBall = hsv[1] < 0.25f && hsv[2] > 0.72f
        return isDifferentFromFelt || isWhiteBall
    }

    private data class DetectedBlob(val pos: Vec2, val whiteRatio: Float)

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
            .setContentText("Автопоиск шаров и расчёт траекторий")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopService(Intent(this, OverlayService::class.java))
        mediaProjection?.unregisterCallback(projectionCallback)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        captureThread?.quitSafely()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
