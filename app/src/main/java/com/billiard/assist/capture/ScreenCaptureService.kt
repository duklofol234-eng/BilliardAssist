package com.billiard.assist.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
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
    private var lastAnalyzeTime = 0L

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
                val now = System.currentTimeMillis()
                // Анализируем ~12 раз в секунду — плавно и без перегрева
                if (now - lastAnalyzeTime >= 80L) {
                    lastAnalyzeTime = now
                    processFrame(image)
                }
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
    }

    private fun processFrame(image: Image) {
        frameCount++
        val now = System.currentTimeMillis()
        if (now - lastFpsTime >= 1000L) {
            currentFps = frameCount
            frameCount = 0
            lastFpsTime = now
        }

        val width = image.width
        val height = image.height
        val bounds = settings.loadTableBounds() ?: defaultTableBounds(width, height)

        val detected = detectBallsInTable(image, bounds)
        val cueBall = detected.first
        val targetBalls = detected.second

        val bestShot = if (cueBall != null && targetBalls.isNotEmpty()) {
            trajectoryEngine.findBestShot(
                cueBall = cueBall,
                targetBalls = targetBalls,
                table = bounds
            )
        } else {
            null
        }

        val status = when {
            cueBall == null -> "Поиск битка..."
            targetBalls.isEmpty() -> "Поиск целей..."
            bestShot != null -> "Авто: удар найден"
            else -> "Авто: нет прямого удара"
        }

        AnalysisState.update(
            FrameAnalysis(
                tableBounds = bounds,
                cueBall = cueBall,
                targetBalls = targetBalls,
                bestShot = bestShot,
                fps = currentFps,
                statusText = status
            )
        )
    }

    /**
     * Быстрый поиск битка и цветных шаров внутри рамки стола на чистом Kotlin.
     * Сам определяет цвет сукна (подходит для синего, зелёного, чёрного и красного столов).
     */
    private fun detectBallsInTable(image: Image, bounds: TableBounds): Pair<Ball?, List<Ball>> {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        val imgW = image.width
        val imgH = image.height

        // Отступаем чуть внутрь от бортов, чтобы не ловить лузы и рамку
        val pad = bounds.ballRadius * 0.6f
        val left = (bounds.left + pad).toInt().coerceIn(0, imgW - 1)
        val top = (bounds.top + pad).toInt().coerceIn(0, imgH - 1)
        val right = (bounds.right - pad).toInt().coerceIn(left + 1, imgW - 1)
        val bottom = (bounds.bottom - pad).toInt().coerceIn(top + 1, imgH - 1)

        val step = 6 // Шаг сканирования в пикселях (ускоряет работу в 36 раз)
        val cols = max(1, (right - left) / step)
        val rows = max(1, (bottom - top) / step)

        // 1. Определяем доминирующий цвет сукна (квантизованная гистограмма)
        val colorHist = HashMap<Int, Int>(256)
        var dominantKey = 0
        var dominantCount = 0

        for (ry in 0 until rows step 2) {
            val y = top + ry * step
            val rowOffset = y * rowStride
            for (rx in 0 until cols step 2) {
                val x = left + rx * step
                val idx = rowOffset + x * pixelStride
                if (idx + 2 >= buffer.limit()) continue
                val r = buffer.get(idx).toInt() and 0xFF
                val g = buffer.get(idx + 1).toInt() and 0xFF
                val b = buffer.get(idx + 2).toInt() and 0xFF
                val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                val c = (colorHist[key] ?: 0) + 1
                colorHist[key] = c
                if (c > dominantCount) {
                    dominantCount = c
                    dominantKey = key
                }
            }
        }

        val clothR = ((dominantKey shr 8) and 0xF) * 16 + 8
        val clothG = ((dominantKey shr 4) and 0xF) * 16 + 8
        val clothB = (dominantKey and 0xF) * 16 + 8

        // 2. Маска отличий от сукна
        val isFg = BooleanArray(cols * rows)
        for (ry in 0 until rows) {
            val y = top + ry * step
            val rowOffset = y * rowStride
            for (rx in 0 until cols) {
                val x = left + rx * step
                val idx = rowOffset + x * pixelStride
                if (idx + 2 >= buffer.limit()) continue
                val r = buffer.get(idx).toInt() and 0xFF
                val g = buffer.get(idx + 1).toInt() and 0xFF
                val b = buffer.get(idx + 2).toInt() and 0xFF
                val diff = abs(r - clothR) + abs(g - clothG) + abs(b - clothB)
                // Порог отсекает логотип POOL и лёгкую тень на сукне
                isFg[ry * cols + rx] = diff > 95
            }
        }

        // 3. Поиск связных пятен (шаров)
        val visited = BooleanArray(cols * rows)
        val queue = IntArray(cols * rows)

        var bestCue: Ball? = null
        var bestCueScore = -1f
        val targets = mutableListOf<Ball>()
        var nextId = 1

        val expectedRadiusPx = bounds.ballRadius
        val minCells = 5
        val maxCells = max(60, ((expectedRadiusPx * 2.2f) / step).let { (it * it).toInt() })

        for (ry in 0 until rows) {
            for (rx in 0 until cols) {
                val start = ry * cols + rx
                if (!isFg[start] || visited[start]) continue

                var head = 0
                var tail = 0
                queue[tail++] = start
                visited[start] = true

                var sumX = 0L
                var sumY = 0L
                var minX = rx
                var maxX = rx
                var minY = ry
                var maxY = ry
                var sumR = 0L
                var sumG = 0L
                var sumB = 0L
                var whiteCells = 0

                while (head < tail) {
                    val cur = queue[head++]
                    val cy = cur / cols
                    val cx = cur % cols

                    sumX += cx
                    sumY += cy
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val px = left + cx * step
                    val py = top + cy * step
                    val idx = py * rowStride + px * pixelStride
                    if (idx + 2 < buffer.limit()) {
                        val r = buffer.get(idx).toInt() and 0xFF
                        val g = buffer.get(idx + 1).toInt() and 0xFF
                        val b = buffer.get(idx + 2).toInt() and 0xFF
                        sumR += r
                        sumG += g
                        sumB += b
                        val maxC = max(r, max(g, b))
                        val minC = min(r, min(g, b))
                        if (minC > 185 && (maxC - minC) < 42) {
                            whiteCells++
                        }
                    }

                    // 4-связные соседи
                    if (cx > 0) {
                        val n = cur - 1
                        if (isFg[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cx + 1 < cols) {
                        val n = cur + 1
                        if (isFg[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy > 0) {
                        val n = cur - cols
                        if (isFg[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                    if (cy + 1 < rows) {
                        val n = cur + cols
                        if (isFg[n] && !visited[n]) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                val count = tail
                if (count < minCells || count > maxCells) continue

                val bw = (maxX - minX + 1).toFloat()
                val bh = (maxY - minY + 1).toFloat()
                val aspect = bw / max(1f, bh)
                // Отбрасываем вытянутые объекты (кий, линии прицела)
                if (aspect < 0.55f || aspect > 1.85f) continue

                val centerX = left + (sumX.toFloat() / count) * step
                val centerY = top + (sumY.toFloat() / count) * step

                val avgR = (sumR / count).toInt()
                val avgG = (sumG / count).toInt()
                val avgB = (sumB / count).toInt()
                val hsv = FloatArray(3)
                Color.RGBToHSV(avgR, avgG, avgB, hsv)
                val saturation = hsv[1]
                val value = hsv[2]

                val whiteRatio = whiteCells.toFloat() / count
                val isCueCandidate = whiteRatio > 0.35f || (saturation < 0.22f && value > 0.72f)

                if (isCueCandidate) {
                    val cueScore = whiteRatio * 2f + value - saturation
                    if (cueScore > bestCueScore) {
                        bestCueScore = cueScore
                        bestCue = Ball(id = 0, position = Vec2(centerX, centerY), radius = expectedRadiusPx)
                    }
                } else {
                    targets.add(Ball(id = nextId++, position = Vec2(centerX, centerY), radius = expectedRadiusPx))
                }
            }
        }

        return Pair(bestCue, targets)
    }

    private fun defaultTableBounds(
        w: Int = screenWidth,
        h: Int = screenHeight
    ): TableBounds {
        val marginX = w * 0.14f
        val marginY = h * 0.18f
        val radius = (minOf(w, h) * 0.025f).coerceAtLeast(18f)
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
            .setContentText("Автопоиск шаров запущен")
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
