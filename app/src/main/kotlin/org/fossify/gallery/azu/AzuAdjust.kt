package org.fossify.gallery.azu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Azu 相簿：編輯器的「調整」— 亮度、對比、飽和度、色溫、銳利度、暗角。
 * 亮度～色溫用顏色矩陣（很快）；銳利度一段一段算，避免大圖一次吃太多記憶體。
 */
class AzuAdjustParams {
    var brightness = 0   // -100..100
    var contrast = 0     // -100..100
    var saturation = 0   // -100..100
    var warmth = 0       // -100..100
    var sharpness = 0    // 0..100
    var vignette = 0     // 0..100

    val isIdentity
        get() = brightness == 0 && contrast == 0 && saturation == 0 && warmth == 0 && sharpness == 0 && vignette == 0

    fun reset() {
        brightness = 0; contrast = 0; saturation = 0; warmth = 0; sharpness = 0; vignette = 0
    }

    fun sameAs(o: AzuAdjustParams) = brightness == o.brightness && contrast == o.contrast && saturation == o.saturation &&
        warmth == o.warmth && sharpness == o.sharpness && vignette == o.vignette

    fun copy() = AzuAdjustParams().also {
        it.brightness = brightness; it.contrast = contrast; it.saturation = saturation
        it.warmth = warmth; it.sharpness = sharpness; it.vignette = vignette
    }
}

object AzuAdjust {

    /**
     * 一鍵自動調整：看圖的亮度分布（直方圖）和平均顏色，算出亮度、對比、飽和度、色溫。
     * 不用 AI、不連網。只動這四個，銳利度、暗角保持原樣。
     * - 對比：最暗、最亮的 0.5% 不算，剩下的拉開到接近全黑～全白（最多 +50，不會把對比調低）
     * - 亮度：中間調移到正中間；整張太暗或太亮再補一點（最多 ±35）
     * - 飽和度：顏色偏淡才加（最多 +25）
     * - 色溫：整張偏黃或偏藍時，往中間拉回一半（最多 ±20）
     */
    fun auto(src: Bitmap): AzuAdjustParams {
        val result = AzuAdjustParams()
        val step = max(1, max(src.width, src.height) / 256)
        val hist = IntArray(256)
        var count = 0
        var sumL = 0L
        var sumR = 0L
        var sumB = 0L
        var sumChroma = 0L
        var y = 0
        val row = IntArray(src.width)
        while (y < src.height) {
            src.getPixels(row, 0, src.width, 0, y, src.width, 1)
            var x = 0
            while (x < src.width) {
                val c = row[x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val l = (r * 299 + g * 587 + b * 114) / 1000
                hist[l]++
                sumL += l; sumR += r; sumB += b
                sumChroma += max(r, max(g, b)) - min(r, min(g, b))
                count++
                x += step
            }
            y += step
        }
        if (count == 0) return result

        fun percentile(p: Float): Int {
            val target = (count * p).toInt()
            var acc = 0
            for (i in 0..255) {
                acc += hist[i]
                if (acc > target) return i
            }
            return 255
        }
        val lo = percentile(0.005f)
        val hi = percentile(0.995f)
        val mean = sumL.toFloat() / count

        // 對比：c = 1 + contrast / 100
        val range = max(1, hi - lo)
        val c = (235f / range).coerceIn(1f, 1.5f)
        result.contrast = ((c - 1f) * 100f).toInt()

        // 亮度：套完對比之後，中間調移到 128；整張平均太暗、太亮再補
        val mid = (lo + hi) / 2f
        var b = 128f - (c * (mid - 128f) + 128f)
        val meanAfter = c * (mean - 128f) + 128f + b
        if (meanAfter < 105f) b += (105f - meanAfter) * 0.6f
        if (meanAfter > 165f) b -= (meanAfter - 165f) * 0.6f
        result.brightness = (b / 1.1f).toInt().coerceIn(-35, 35)

        // 飽和度：平均色彩濃度低才加
        val chroma = sumChroma.toFloat() / count / 255f
        result.saturation = ((0.30f - chroma) * 120f).toInt().coerceIn(0, 25)

        // 色溫：紅藍差太多（偏色）時拉回一半；色溫每 1 會讓紅藍差 0.7
        val cast = (sumR - sumB).toFloat() / count
        result.warmth = if (kotlin.math.abs(cast) < 10f) 0 else (-(cast * 0.5f) / 0.7f).toInt().coerceIn(-20, 20)
        return result
    }

    /** 回傳新的圖（不動原圖）；什麼都沒調就回傳原圖 */
    fun apply(src: Bitmap, p: AzuAdjustParams): Bitmap {
        if (p.isIdentity) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        colorMatrix(p)?.let { paint.colorFilter = ColorMatrixColorFilter(it) }
        canvas.drawBitmap(src, 0f, 0f, paint)

        if (p.sharpness > 0) sharpen(out, p.sharpness / 100f * 1.6f)

        if (p.vignette > 0) {
            val w = out.width.toFloat()
            val h = out.height.toFloat()
            val radius = hypot(w, h) / 2f
            val alpha = (p.vignette / 100f * 210).toInt()
            val v = Paint(Paint.ANTI_ALIAS_FLAG)
            v.shader = RadialGradient(
                w / 2f, h / 2f, radius,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(alpha, 0, 0, 0)),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, v)
        }
        return out
    }

    private fun colorMatrix(p: AzuAdjustParams): ColorMatrix? {
        if (p.brightness == 0 && p.contrast == 0 && p.saturation == 0 && p.warmth == 0) return null
        val m = ColorMatrix()
        m.setSaturation(1f + p.saturation / 100f)

        val c = if (p.contrast >= 0) 1f + p.contrast / 100f else 1f + p.contrast / 200f
        val t = 128f * (1f - c)
        m.postConcat(ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, t,
            0f, c, 0f, 0f, t,
            0f, 0f, c, 0f, t,
            0f, 0f, 0f, 1f, 0f
        )))

        val b = p.brightness * 1.1f
        val w = p.warmth * 0.35f
        m.postConcat(ColorMatrix(floatArrayOf(
            1f, 0f, 0f, 0f, b + w,
            0f, 1f, 0f, 0f, b + w * 0.2f,
            0f, 0f, 1f, 0f, b - w,
            0f, 0f, 0f, 1f, 0f
        )))
        return m
    }

    /** 銳利化：原圖 + amount ×（原圖 − 3×3 模糊），一次處理一段橫條 */
    private fun sharpen(bmp: Bitmap, amount: Float) {
        val w = bmp.width
        val h = bmp.height
        if (w < 3 || h < 3) return
        val strip = max(16, min(h, 2_000_000 / w))
        var y0 = 0
        var prevLast: IntArray? = null   // 上一段處理前的最後一列
        while (y0 < h) {
            val y1 = min(h, y0 + strip)
            val top = max(0, y0 - 1)
            val bottom = min(h, y1 + 1)
            val rows = bottom - top
            val px = IntArray(w * rows)
            bmp.getPixels(px, 0, w, 0, top, w, rows)
            // 上一段已經寫回，第一列要用處理前的值
            if (top < y0 && prevLast != null) System.arraycopy(prevLast, 0, px, 0, w)
            prevLast = IntArray(w).also { System.arraycopy(px, (y1 - 1 - top) * w, it, 0, w) }

            val out = IntArray(w * (y1 - y0))
            for (y in y0 until y1) {
                val ry = y - top
                val up = if (y == 0) ry else ry - 1
                val dn = if (y == h - 1) ry else ry + 1
                for (x in 0 until w) {
                    val l = if (x == 0) x else x - 1
                    val r = if (x == w - 1) x else x + 1
                    val c = px[ry * w + x]
                    var sr = 0; var sg = 0; var sb = 0
                    var k = 0
                    while (k < 9) {
                        val yy = when (k / 3) { 0 -> up; 1 -> ry; else -> dn }
                        val xx = when (k % 3) { 0 -> l; 1 -> x; else -> r }
                        val q = px[yy * w + xx]
                        sr += (q shr 16) and 0xFF; sg += (q shr 8) and 0xFF; sb += q and 0xFF
                        k++
                    }
                    val cr = (c shr 16) and 0xFF
                    val cg = (c shr 8) and 0xFF
                    val cb = c and 0xFF
                    val nr = (cr + amount * (cr - sr / 9f)).toInt().coerceIn(0, 255)
                    val ng = (cg + amount * (cg - sg / 9f)).toInt().coerceIn(0, 255)
                    val nb = (cb + amount * (cb - sb / 9f)).toInt().coerceIn(0, 255)
                    out[(y - y0) * w + x] = (c and -0x1000000) or (nr shl 16) or (ng shl 8) or nb
                }
            }
            bmp.setPixels(out, 0, w, 0, y0, w, y1 - y0)
            y0 = y1
        }
    }
}
