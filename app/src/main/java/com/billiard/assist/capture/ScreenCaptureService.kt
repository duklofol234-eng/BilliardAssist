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
import android.util.Log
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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class ScreenCaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "billiard_assist_capture"
        private const val NOTIFICATION_ID = 1001
        private const val TAG = "BilliardAssist"

        // Минимальная доля "белых" пикселей в центре шара, чтобы считать его битком (было 0.35).
        private const val CUE_WHITE_MIN = 0.28f

        // Направления 8 лучей (k и k+4 всегда противоположны).
        private val RAY_DX = floatArrayOf(1f, 0.7071f, 0f, -0.7071f, -1f, -0.7071f, 0f, 0.7071f)
        private val RAY_DY = floatArrayOf(0f, 0.7071f, 1f, 0.7071f, 0f, -0.7071f, -1f, -0.7071f)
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

    // Состояние детектора
    private var roiPixels = IntArray(0)
    private var cachedAutoBounds: TableBounds? = null
    private var framesSinceBoundsDetect = 1000
    private var lastCuePos: Vec2? = null
    private var cueMissFrames = 0

    private data class DetectedBlob(
        val pos: Vec2,
        val radiusPx: Float,
        val whiteRatio: Float,
        val avgSat: Float
    )

    private class Circle(val cx: Float, val cy: Float, val r: Float)

    private class FeltModel(val h: Float, val s: Float, val v: Float)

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

        // Android 14+: callback ОБЯЗАТЕЛЬНО регистрируется до createVirtualDisplay().
        mediaProjection?.registerCallback(projectionCallback, captureHandler)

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
            } catch (e: Exception) {
                Log.e(TAG, "analyzeFrame failed", e)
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

    // ------------------------------------------------------------------------------------
    //  Рамка стола
    // ------------------------------------------------------------------------------------

    /** Верхняя граница, выше которой стол быть не может (статус-бар + верхнее меню игры). */
    private fun tableTopGuard(): Float {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBar = if (id > 0) resources.getDimensionPixelSize(id).toFloat() else 0f
        val shortSide = min(screenWidth, screenHeight).toFloat()
        return max(statusBar, shortSide * 0.09f)
    }

    private fun defaultBounds(): TableBounds {
        val guard = tableTopGuard()
        return TableBounds(
            left = screenWidth * 0.14f,
            top = max(screenHeight * 0.18f, guard),
            right = screenWidth * 0.86f,
            bottom = screenHeight * 0.82f,
            ballRadius = (min(screenWidth, screenHeight) * 0.025f).coerceAtLeast(18f)
        )
    }

    private fun resolveTable(bitmap: Bitmap, w: Int, h: Int, scale: Float): TableBounds {
        val guard = tableTopGuard()
        val saved = settings.loadTableBounds()
        if (saved != null) {
            cachedAutoBounds = null
            framesSinceBoundsDetect = 1000
            return if (saved.top < guard && saved.bottom - guard > 200f) {
                saved.copy(top = guard)
            } else {
                saved
            }
        }

        framesSinceBoundsDetect++
        if (cachedAutoBounds == null || framesSinceBoundsDetect >= 30) {
            framesSinceBoundsDetect = 0
            val detected = detectTableBounds(bitmap, w, h, scale, guard)
            if (detected != null) cachedAutoBounds = detected
        }
        return cachedAutoBounds ?: defaultBounds()
    }

    /** Ищет сукно по доминирующему цвету, пропуская верхнее меню. */
    private fun detectTableBounds(
        bitmap: Bitmap,
        w: Int,
        h: Int,
        scale: Float,
        guardTop: Float
    ): TableBounds? {
        val st = 4
        val cols = w / st
        val rows = h / st
        if (cols < 20 || rows < 20) return null

        val sStep = 6
        val x0 = (w * 0.25f).toInt()
        val x1 = (w * 0.75f).toInt()
        val y0 = (h * 0.30f).toInt()
        val y1 = (h * 0.70f).toInt()
        val capacity = ((x1 - x0) / sStep + 2) * ((y1 - y0) / sStep + 2)
        val samples = IntArray(capacity)
        var n = 0
        var y = y0
        while (y < y1) {
            var x = x0
            while (x < x1) {
                if (n < capacity) {
                    samples[n] = bitmap.getPixel(x, y)
                    n++
                }
                x += sStep
            }
            y += sStep
        }

        val felt = buildFeltModel(samples, n) ?: return null

        val hsv = FloatArray(3)
        val mask = BooleanArray(cols * rows)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                Color.colorToHSV(bitmap.getPixel(c * st, r * st), hsv)
                mask[r * cols + c] = isFeltLike(hsv, felt)
            }
        }

        val firstRow = ceil(guardTop / scale / st).toInt().coerceIn(0, rows - 1)
        val rowCov = FloatArray(rows)
        for (r in firstRow until rows) {
            var cnt = 0
            for (c in 0 until cols) {
                if (mask[r * cols + c]) cnt++
            }
            rowCov[r] = cnt.toFloat() / cols
        }
        val rowRun = findRun(rowCov, firstRow, rows - 1, 0.30f, 2) ?: return null

        val runRows = rowRun[1] - rowRun[0] + 1
        val colCov = FloatArray(cols)
        for (c in 0 until cols) {
            var cnt = 0
            for (r in rowRun[0]..rowRun[1]) {
                if (mask[r * cols + c]) cnt++
            }
            colCov[c] = cnt.toFloat() / runRows
        }
        val colRun = findRun(colCov, 0, cols - 1, 0.30f, 2) ?: return null

        val l = colRun[0] * st * scale
        val t = max(rowRun[0] * st * scale, guardTop)
        val rgt = (colRun[1] + 1) * st * scale
        val btm = (rowRun[1] + 1) * st * scale

        val bw = rgt - l
        val bh = btm - t
        val shortSide = min(screenWidth, screenHeight).toFloat()
        if (bw < shortSide * 0.4f || bh < shortSide * 0.3f) return null

        val radius = (max(bw, bh) / 76f).coerceIn(12f, 60f)
        return TableBounds(
            left = l,
            top = t,
            right = rgt,
            bottom = btm,
            ballRadius = radius
        )
    }

    private fun findRun(cov: FloatArray, from: Int, to: Int, thr: Float, maxGap: Int): IntArray? {
        if (from > to) return null
        var seed = -1
        var best = thr
        for (i in from..to) {
            if (cov[i] >= best) {
                best = cov[i]
                seed = i
            }
        }
        if (seed < 0) return null

        var s = seed
        var gap = 0
        var i = seed - 1
        while (i >= from) {
            if (cov[i] >= thr) {
                s = i
                gap = 0
            } else {
                gap++
                if (gap > maxGap) break
            }
            i--
        }

        var e = seed
        gap = 0
        i = seed + 1
        while (i <= to) {
            if (cov[i] >= thr) {
                e = i
                gap = 0
            } else {
                gap++
                if (gap > maxGap) break
            }
            i++
        }
        return intArrayOf(s, e)
    }

    // ------------------------------------------------------------------------------------
    //  Цвет сукна
    // ------------------------------------------------------------------------------------

    private fun hueDiff(a: Float, b: Float): Float {
        val d = abs(a - b)
        return min(d, 360f - d)
    }

    /** Доминирующий оттенок (гистограмма по 10°) + средние S и V сукна. */
    private fun buildFeltModel(colors: IntArray, n: Int): FeltModel? {
        if (n <= 0) return null
        val hist = IntArray(36)
        val hsv = FloatArray(3)
        var valid = 0
        for (i in 0 until n) {
            Color.colorToHSV(colors[i], hsv)
            if (hsv[1] > 0.25f && hsv[2] > 0.20f) {
                val bin = min(35, (hsv[0] / 10f).toInt())
                hist[bin]++
                valid++
            }
        }
        if (valid < n * 0.15f) return null

        var bestBin = 0
        var bestSum = -1
        for (b in 0 until 36) {
            val sum = hist[b] + hist[(b + 35) % 36] + hist[(b + 1) % 36]
            if (sum > bestSum) {
                bestSum = sum
                bestBin = b
            }
        }
        val center = bestBin * 10f + 5f

        var sumOff = 0f
        var sumS = 0f
        var sumV = 0f
        var cnt = 0
        for (i in 0 until n) {
            Color.colorToHSV(colors[i], hsv)
            if (hsv[1] > 0.20f && hsv[2] > 0.15f && hueDiff(hsv[0], center) <= 25f) {
                sumOff += ((hsv[0] - center + 540f) % 360f) - 180f
                sumS += hsv[1]
                sumV += hsv[2]
                cnt++
            }
        }
        if (cnt < 8) return null

        val meanH = ((center + sumOff / cnt) + 360f) % 360f
        return FeltModel(meanH, sumS / cnt, sumV / cnt)
    }

    /**
     * Пиксель похож на сукно (включая полупрозрачный логотип POOL того же оттенка).
     * Логотип имеет тот же оттенок и умеренно меняет S/V, поэтому допуски по V и S широкие.
     */
    private fun isFeltLike(hsv: FloatArray, f: FeltModel): Boolean {
        if (hsv[1] < max(0.14f, f.s * 0.30f)) return false
        if (hueDiff(hsv[0], f.h) > 24f) return false
        if (hsv[2] < f.v * 0.30f) return false
        if (abs(hsv[2] - f.v) > 0.45f) return false
        if (hsv[1] - f.s > 0.40f) return false
        return true
    }

    // ------------------------------------------------------------------------------------
    //  Детектор шаров
    // ------------------------------------------------------------------------------------

    private fun publish(
        table: TableBounds,
        cue: Ball?,
        targets: List<Ball>,
        status: String,
        fps: Int
    ) {
        val bestShot = if (cue != null && targets.isNotEmpty()) {
            trajectoryEngine.findBestShot(cue, targets, table)
        } else {
            null
        }
        AnalysisState.update(
            FrameAnalysis(
                tableBounds = table,
                cueBall = cue,
                targetBalls = targets,
                bestShot = bestShot,
                statusText = status,
                fps = fps
            )
        )
    }

    private fun analyzeFrame(bitmap: Bitmap, w: Int, h: Int, scale: Float, fps: Int) {
        val table = resolveTable(bitmap, w, h, scale)

        val left = (table.left / scale).toInt().coerceIn(0, w - 2)
        val top = (table.top / scale).toInt().coerceIn(0, h - 2)
        val right = (table.right / scale).toInt().coerceIn(left + 1, w)
        val bottom = (table.bottom / scale).toInt().coerceIn(top + 1, h)
        val roiW = right - left
        val roiH = bottom - top
        if (roiW < 40 || roiH < 40) return

        if (roiPixels.size < roiW * roiH) roiPixels = IntArray(roiW * roiH)
        bitmap.getPixels(roiPixels, 0, roiW, left, top, roiW, roiH)

        // 1. Модель сукна
        val sampleStep = 5
        val sw = roiW / sampleStep
        val sh = roiH / sampleStep
        val samples = IntArray(max(1, sw * sh))
        var sn = 0
        for (sy in 0 until sh) {
            for (sx in 0 until sw) {
                samples[sn] = roiPixels[sy * sampleStep * roiW + sx * sampleStep]
                sn++
            }
        }
        val felt = buildFeltModel(samples, sn)
        if (felt == null) {
            publish(table, null, emptyList(), "Сукно не найдено", fps)
            return
        }

        // 2. Маски на сетке: A = всё, что не сукно/логотип; B = явно белое (биток)
        val step = 2
        val gw = roiW / step
        val gh = roiH / step
        if (gw < 10 || gh < 10) return

        val maskA = BooleanArray(gw * gh)
        val maskB = BooleanArray(gw * gh)
        val hsv = FloatArray(3)
        var countA = 0
        for (gy in 0 until gh) {
            val rowBase = gy * step * roiW
            for (gx in 0 until gw) {
                val c = roiPixels[rowBase + gx * step]
                Color.colorToHSV(c, hsv)
                val white = hsv[1] < 0.26f && hsv[2] > 0.68f
                val i = gy * gw + gx
                maskB[i] = white
                val notFelt = white || !isFeltLike(hsv, felt)
                maskA[i] = notFelt
                if (notFelt) countA++
            }
        }
        val useMaskA = countA < gw * gh * 0.45f

        // 3. Поиск кругов
        val rc = table.ballRadius / scale / step
        val rMax = rc * 1.6f + 0.5f
        val rMinA = max(2f, rc * 0.5f)
        val rMinB = max(2.5f, rc * 0.6f)

        val circlesB = findCircles(maskB, gw, gh, rMinB, rMax)
        val circlesA = if (useMaskA) findCircles(maskA, gw, gh, rMinA, rMax) else emptyList()

        // Блик на цветном шаре даёт маленький белый круг внутри большого круга A — отбрасываем его.
        val keptB = circlesB.filter { b ->
            circlesA.none { a -> overlaps(a, b) && b.r < 0.7f * a.r }
        }
        val keptA = circlesA.filter { a ->
            keptB.none { b -> overlaps(a, b) }
        }

        val blobs = ArrayList<DetectedBlob>()
        for (c in keptB) blobs.add(measureBlob(c, step, roiW, roiH, left, top, scale))
        for (c in keptA) blobs.add(measureBlob(c, step, roiW, roiH, left, top, scale))

        // 4. Выбор битка
        val ranked = blobs
            .filter { it.whiteRatio >= CUE_WHITE_MIN }
            .sortedByDescending { cueScore(it) }
        val bestWhite = ranked.firstOrNull()
        val last = lastCuePos

        var pickedCue: DetectedBlob? = null
        if (bestWhite != null && bestWhite.whiteRatio >= 0.5f) {
            pickedCue = bestWhite
        } else if (last != null) {
            var bestD = table.ballRadius * 1.6f
            for (b in blobs) {
                if (b.whiteRatio >= 0.12f) {
                    val d = b.pos.distanceTo(last)
                    if (d < bestD) {
                        bestD = d
                        pickedCue = b
                    }
                }
            }
        }
        if (pickedCue == null) pickedCue = bestWhite

        val finalCue: DetectedBlob? = pickedCue
        var cuePosition: Vec2? = finalCue?.pos
        if (finalCue != null) {
            lastCuePos = finalCue.pos
            cueMissFrames = 0
        } else if (last != null && cueMissFrames < 6) {
            // Короткое удержание, чтобы биток не мигал на 1-2 плохих кадрах
            cueMissFrames++
            cuePosition = last
        } else {
            lastCuePos = null
        }

        val cp = cuePosition
        val cueBall = if (cp != null) Ball(0, cp, table.ballRadius) else null

        val targetBlobs = ArrayList<DetectedBlob>()
        for (b in blobs) {
            if (b === finalCue) continue
            if (cp != null && b.pos.distanceTo(cp) < table.ballRadius * 0.8f) continue
            targetBlobs.add(b)
        }
        val limited = if (targetBlobs.size > 15) targetBlobs.subList(0, 15) else targetBlobs
        val targetBalls = limited.mapIndexed { i, b -> Ball(i + 1, b.pos, table.ballRadius) }

        val status = when {
            cueBall != null && targetBalls.isNotEmpty() -> "Шары: ${targetBalls.size + 1} (биток ОК)"
            cueBall != null -> "Биток найден, жду цель"
            targetBalls.isNotEmpty() -> "Найдено шаров: ${targetBalls.size} (нет битка)"
            else -> "Ищу шары..."
        }

        publish(table, cueBall, targetBalls, status, fps)
    }

    private fun cueScore(b: DetectedBlob): Float = b.whiteRatio - b.avgSat * 0.3f

    private fun overlaps(a: Circle, b: Circle): Boolean {
        return hypot(a.cx - b.cx, a.cy - b.cy) < 0.9f * max(a.r, b.r)
    }

    /** Измеряет долю белого и среднюю насыщенность в центральной части круга. */
    private fun measureBlob(
        c: Circle,
        step: Int,
        roiW: Int,
        roiH: Int,
        left: Int,
        top: Int,
        scale: Float
    ): DetectedBlob {
        val cxp = c.cx * step
        val cyp = c.cy * step
        val rp = c.r * step
        val rr = max(2f, rp * 0.7f)
        val x0 = max(0, (cxp - rr).toInt())
        val x1 = min(roiW - 1, (cxp + rr).toInt())
        val y0 = max(0, (cyp - rr).toInt())
        val y1 = min(roiH - 1, (cyp + rr).toInt())
        val rr2 = rr * rr

        val hsv = FloatArray(3)
        var total = 0
        var white = 0
        var sumS = 0f
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x - cxp
                val dy = y - cyp
                if (dx * dx + dy * dy > rr2) continue
                Color.colorToHSV(roiPixels[y * roiW + x], hsv)
                total++
                sumS += hsv[1]
                if (hsv[1] < 0.30f && hsv[2] > 0.62f) white++
            }
        }
        val whiteRatio = if (total > 0) white.toFloat() / total else 0f
        val avgSat = if (total > 0) sumS / total else 1f
        return DetectedBlob(
            Vec2((left + cxp) * scale, (top + cyp) * scale),
            rp * scale,
            whiteRatio,
            avgSat
        )
    }

    /**
     * Ищет круглые объекты на бинарной маске: карта расстояний (chamfer 3-4) даёт центры,
     * затем лучевая проверка отбрасывает полосы/логотип и уточняет центр и радиус.
     * Шар, касающийся логотипа/линии/другого шара, всё равно проходит (достаточно 5 из 8 лучей).
     */
    private fun findCircles(
        mask: BooleanArray,
        gw: Int,
        gh: Int,
        rMin: Float,
        rMax: Float
    ): List<Circle> {
        val n = gw * gh
        val dt = IntArray(n)

        for (y in 0 until gh) {
            for (x in 0 until gw) {
                val i = y * gw + x
                if (!mask[i]) {
                    dt[i] = 0
                    continue
                }
                val west = if (x > 0) dt[i - 1] else 0
                val nw = if (x > 0 && y > 0) dt[i - gw - 1] else 0
                val north = if (y > 0) dt[i - gw] else 0
                val ne = if (y > 0 && x < gw - 1) dt[i - gw + 1] else 0
                dt[i] = min(min(west + 3, nw + 4), min(north + 3, ne + 4))
            }
        }
        for (y in gh - 1 downTo 0) {
            for (x in gw - 1 downTo 0) {
                val i = y * gw + x
                if (!mask[i]) continue
                val east = if (x < gw - 1) dt[i + 1] else 0
                val se = if (x < gw - 1 && y < gh - 1) dt[i + gw + 1] else 0
                val south = if (y < gh - 1) dt[i + gw] else 0
                val sw = if (x > 0 && y < gh - 1) dt[i + gw - 1] else 0
                val d = min(min(east + 3, se + 4), min(south + 3, sw + 4))
                if (d < dt[i]) dt[i] = d
            }
        }

        val minDt = (rMin * 3f).toInt()
        val peaks = ArrayList<Int>()
        for (i in 0 until n) {
            val d = dt[i]
            if (d < minDt) continue
            val x = i % gw
            val y = i / gw
            var isMax = true
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                    if (dt[ny * gw + nx] > d) isMax = false
                }
            }
            if (isMax) peaks.add(i)
        }
        peaks.sortByDescending { dt[it] }

        val result = ArrayList<Circle>()
        var attempts = 0
        for (p in peaks) {
            if (attempts > 500 || result.size >= 40) break
            val px = (p % gw).toFloat()
            val py = (p / gw).toFloat()
            val r0 = dt[p] / 3f

            var near = false
            for (c in result) {
                if (hypot(c.cx - px, c.cy - py) < 1.3f * c.r) {
                    near = true
                    break
                }
            }
            if (near) continue
            attempts++

            val fit = fitCircle(mask, gw, gh, px, py, r0, rMin, rMax) ?: continue
            for (c in result) {
                if (hypot(c.cx - fit.cx, c.cy - fit.cy) < 1.3f * max(c.r, fit.r)) {
                    near = true
                    break
                }
            }
            if (!near) result.add(fit)
        }
        return result
    }

    private fun fitCircle(
        mask: BooleanArray,
        gw: Int,
        gh: Int,
        startX: Float,
        startY: Float,
        r0: Float,
        rMin: Float,
        rMax: Float
    ): Circle? {
        var cx = startX
        var cy = startY
        var rEst = r0
        val lens = FloatArray(8)
        val ok = BooleanArray(8)

        for (iter in 0 until 3) {
            val tMax = rEst * 1.7f + 2f
            var validCount = 0
            var validSum = 0f
            for (k in 0 until 8) {
                val dx = RAY_DX[k]
                val dy = RAY_DY[k]
                var t = 0.5f
                var hit = -1f
                while (t <= tMax) {
                    val gx = floor(cx + dx * t + 0.5f).toInt()
                    val gy = floor(cy + dy * t + 0.5f).toInt()
                    if (gx < 0 || gy < 0 || gx >= gw || gy >= gh || !mask[gy * gw + gx]) {
                        hit = t
                        break
                    }
                    t += 0.5f
                }
                lens[k] = hit
                if (hit >= 0f) {
                    validCount++
                    validSum += hit
                }
            }
            if (validCount < 5) return null

            val m = validSum / validCount
            var consCount = 0
            var consSum = 0f
            for (k in 0 until 8) {
                ok[k] = lens[k] >= 0f && lens[k] >= 0.55f * m && lens[k] <= 1.5f * m
                if (ok[k]) {
                    consCount++
                    consSum += lens[k]
                }
            }
            if (consCount < 5) return null
            val mc = consSum / consCount

            var sumX = 0f
            var sumY = 0f
            var pairs = 0
            for (k in 0 until 4) {
                if (ok[k] && ok[k + 4]) {
                    val proj = (lens[k] - lens[k + 4]) * 0.5f
                    sumX += RAY_DX[k] * proj
                    sumY += RAY_DY[k] * proj
                    pairs++
                }
            }
            if (pairs > 0) {
                var shiftX = sumX * 2f / pairs
                var shiftY = sumY * 2f / pairs
                val mag = hypot(shiftX, shiftY)
                if (mag > mc && mag > 0f) {
                    shiftX *= mc / mag
                    shiftY *= mc / mag
                }
                cx += shiftX
                cy += shiftY
            }
            rEst = mc
        }

        if (rEst < rMin || rEst > rMax) return null
        val edge = 0.6f * rEst
        if (cx < edge || cy < edge || cx > gw - 1 - edge || cy > gh - 1 - edge) return null
        return Circle(cx, cy, rEst)
    }

    // ------------------------------------------------------------------------------------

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
