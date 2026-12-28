package id.amazfit.cameraviewfinder

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import kotlin.math.max
import kotlin.math.min

/**
 * Film simulation presets (Fujifilm / Leica / Kodak / Cinema),
 * aspect ratio cropping, vignette + film grain, and Leica-style bottom watermark frame.
 */
enum class FilmPreset(
    val code: String,
    val displayName: String
) {
    NORMAL("NORM", "Normal"),
    CLASSIC_CHROME("CC", "Fuji Classic Chrome"),
    VELVIA("VLV", "Fuji Velvia"),
    NOSTALGIC_NEG("NN", "Fuji Nostalgic Neg"),
    LEICA_MONO("BW", "Leica Monochrome"),
    PORTRA_400("P400", "Kodak Portra 400"),
    CINEMA("CINE", "Cinema Teal & Orange");

    fun next(): FilmPreset {
        val vals = entries
        return vals[(ordinal + 1) % vals.size]
    }
}

enum class AspectMode(val label: String, val ratio: Float) {
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_16_9("16:9", 16f / 9f),
    RATIO_1_1("1:1", 1f);

    fun next(): AspectMode {
        val vals = entries
        return vals[(ordinal + 1) % vals.size]
    }
}

object FilmFilterEngine {

    fun buildColorMatrix(preset: FilmPreset): ColorMatrix? {
        return when (preset) {
            FilmPreset.NORMAL -> null
            FilmPreset.CLASSIC_CHROME -> {
                // Muted saturation, punchy contrast, cool cyan shadows / warm highlights
                val sat = ColorMatrix().apply { setSaturation(0.60f) }
                val tone = ColorMatrix(
                    floatArrayOf(
                        1.14f, 0f, 0f, 0f, -12f,
                        0f, 1.08f, 0f, 0f, -10f,
                        0f, 0f, 1.06f, 0f, 4f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                sat.postConcat(tone)
                sat
            }
            FilmPreset.VELVIA -> {
                // Vivid, punchy saturation and deep blacks
                val sat = ColorMatrix().apply { setSaturation(1.65f) }
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.18f, 0f, 0f, 0f, -20f,
                        0f, 1.16f, 0f, 0f, -20f,
                        0f, 0f, 1.22f, 0f, -16f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                sat.postConcat(contrast)
                sat
            }
            FilmPreset.NOSTALGIC_NEG -> {
                // Warm amber highlights, lifted shadows, soft retro fade
                val sat = ColorMatrix().apply { setSaturation(0.82f) }
                val warm = ColorMatrix(
                    floatArrayOf(
                        1.16f, 0.06f, 0f, 0f, 18f,
                        0f, 1.04f, 0f, 0f, 10f,
                        0f, 0f, 0.78f, 0f, 14f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                sat.postConcat(warm)
                sat
            }
            FilmPreset.LEICA_MONO -> {
                // High-contrast Leica M Monochrom look
                val mono = ColorMatrix().apply { setSaturation(0f) }
                val contrast = ColorMatrix(
                    floatArrayOf(
                        1.38f, 0f, 0f, 0f, -42f,
                        0f, 1.38f, 0f, 0f, -42f,
                        0f, 0f, 1.38f, 0f, -42f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                mono.postConcat(contrast)
                mono
            }
            FilmPreset.PORTRA_400 -> {
                // Warm golden skin tones, airy highlights
                val sat = ColorMatrix().apply { setSaturation(1.05f) }
                val portra = ColorMatrix(
                    floatArrayOf(
                        1.12f, 0.04f, 0f, 0f, 14f,
                        0f, 1.05f, 0f, 0f, 8f,
                        0f, 0f, 0.88f, 0f, 10f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                sat.postConcat(portra)
                sat
            }
            FilmPreset.CINEMA -> {
                // Teal shadows + warm orange highlights
                val sat = ColorMatrix().apply { setSaturation(1.18f) }
                val cine = ColorMatrix(
                    floatArrayOf(
                        1.20f, 0f, -0.08f, 0f, -8f,
                        0f, 1.02f, 0.04f, 0f, 0f,
                        -0.08f, 0.10f, 1.22f, 0f, 10f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
                sat.postConcat(cine)
                sat
            }
        }
    }

    /**
     * Fast in-place/canvas filter for 220x220 watch live preview bitmaps.
     */
    fun applyPreviewFilter(src: Bitmap, preset: FilmPreset, vignette: Boolean): Bitmap {
        val cm = buildColorMatrix(preset)
        if (cm == null && !vignette) return src

        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (cm != null) {
            paint.colorFilter = ColorMatrixColorFilter(cm)
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        if (vignette) {
            drawVignette(canvas, out.width, out.height, 0.48f)
        }
        return out
    }

    /**
     * Full processing pipeline for captured HD photos:
     * 1. Aspect ratio crop
     * 2. ColorMatrix film simulation
     * 3. Optional vignette & subtle film grain
     * 4. Optional Leica/Fujifilm bottom watermark frame
     */
    fun processCapturedPhoto(
        src: Bitmap,
        preset: FilmPreset,
        aspectMode: AspectMode,
        grainVignette: Boolean,
        watermark: Boolean,
        zoomRatio: Float
    ): Bitmap {
        val cropped = cropToAspect(src, aspectMode)
        val cm = buildColorMatrix(preset)

        val filtered = if (cm != null || grainVignette) {
            val out = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (cm != null) {
                paint.colorFilter = ColorMatrixColorFilter(cm)
            }
            canvas.drawBitmap(cropped, 0f, 0f, paint)
            if (grainVignette) {
                drawVignette(canvas, out.width, out.height, 0.42f)
                applySubtleGrain(out)
            }
            if (cropped != src) cropped.recycle()
            out
        } else {
            cropped
        }

        if (!watermark) return filtered

        val framed = addFilmWatermarkFrame(filtered, preset, zoomRatio)
        if (filtered != src) filtered.recycle()
        return framed
    }

    fun cropToAspect(src: Bitmap, aspectMode: AspectMode): Bitmap {
        val w = src.width
        val h = src.height
        val isPortrait = h > w
        val targetRatio = when (aspectMode) {
            AspectMode.RATIO_1_1 -> 1f
            AspectMode.RATIO_4_3 -> if (isPortrait) 3f / 4f else 4f / 3f
            AspectMode.RATIO_16_9 -> if (isPortrait) 9f / 16f else 16f / 9f
        }
        val currentRatio = w.toFloat() / h.toFloat()
        if (kotlin.math.abs(currentRatio - targetRatio) < 0.02f) return src

        val cropW: Int
        val cropH: Int
        if (currentRatio > targetRatio) {
            cropH = h
            cropW = (h * targetRatio).toInt().coerceIn(1, w)
        } else {
            cropW = w
            cropH = (w / targetRatio).toInt().coerceIn(1, h)
        }
        val x = (w - cropW) / 2
        val y = (h - cropH) / 2
        return Bitmap.createBitmap(src, x, y, cropW, cropH)
    }

    private fun drawVignette(canvas: Canvas, w: Int, h: Int, strength: Float) {
        val cx = w / 2f
        val cy = h / 2f
        val radius = max(w, h) * 0.72f
        val alpha = (255 * strength).toInt().coerceIn(0, 220)
        val grad = RadialGradient(
            cx, cy, radius,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(alpha, 0, 0, 0)),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = grad }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    }

    private fun applySubtleGrain(bmp: Bitmap) {
        // Sampled fast grain on a downscaled noise pattern tiled across the photo
        val noiseSize = 128
        val noiseBmp = Bitmap.createBitmap(noiseSize, noiseSize, Bitmap.Config.ARGB_8888)
        val rng = Random(System.currentTimeMillis())
        val pixels = IntArray(noiseSize * noiseSize)
        for (i in pixels.indices) {
            val v = rng.nextInt(256)
            pixels[i] = Color.argb(18, v, v, v)
        }
        noiseBmp.setPixels(pixels, 0, noiseSize, 0, 0, noiseSize, noiseSize)
        val canvas = Canvas(bmp)
        val paint = Paint()
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                canvas.drawBitmap(noiseBmp, x.toFloat(), y.toFloat(), paint)
                x += noiseSize
            }
            y += noiseSize
        }
        noiseBmp.recycle()
    }

    private fun addFilmWatermarkFrame(src: Bitmap, preset: FilmPreset, zoomRatio: Float): Bitmap {
        val w = src.width
        val h = src.height
        val padSide = max(16, (min(w, h) * 0.025f).toInt())
        val footerH = max(72, (min(w, h) * 0.11f).toInt())

        val out = Bitmap.createBitmap(w + padSide * 2, h + padSide + footerH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, null, Rect(padSide, padSide, padSide + w, padSide + h), null)

        val textYCenter = padSide + h + footerH * 0.56f
        val leftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = max(20f, footerH * 0.30f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = max(16f, footerH * 0.24f)
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }

        val redDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DC2626")
        }
        val dotR = max(5f, footerH * 0.09f)
        val dotX = padSide + dotR + 4f
        canvas.drawCircle(dotX, textYCenter - dotR * 0.7f, dotR, redDotPaint)

        val label = preset.displayName.uppercase(Locale.US)
        canvas.drawText(label, dotX + dotR * 2.2f, textYCenter, leftPaint)

        val dateStr = SimpleDateFormat("dd MMM yyyy", Locale.US).format(Date()).uppercase(Locale.US)
        val meta = String.format(Locale.US, "%.1fx • %s", zoomRatio, dateStr)
        canvas.drawText(meta, (padSide + w).toFloat(), textYCenter, rightPaint)

        return out
    }
}
