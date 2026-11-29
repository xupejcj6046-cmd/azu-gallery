package org.fossify.gallery.azu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Azu 相簿：看本「捲動模式」裡單張超長的圖（整話接成一張的條漫、長截圖）。
 *
 * 整張載入會超過系統一次能畫的大小（會閃退），縮小載入又會糊。
 * 這裡只把「畫面附近」的幾段解出來畫，捲到哪解到哪，離開畫面的就放掉，所以多長都是清楚的。
 * 還沒解好的地方先用一張縮得很小的全圖墊著（糊的），解好就換成清楚的。
 * 解不了分段的格式，就只顯示那張墊底的圖。
 */
class AzuStripView(context: Context) : View(context) {

    companion object {
        /** 每一段在畫面上大約多高（像素） */
        private const val SLICE_VIEW_PX = 2048

        /** 墊底的全圖最多幾個像素 */
        private const val BASE_MAX_PIXELS = 3_000_000L

        // 所有長圖共用一條背景執行緒，照順序解（分段解碼器不能同時被兩邊用）
        private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "azu-strip").apply { isDaemon = true } }
    }

    private var file: File? = null
    private var srcW = 0
    private var srcH = 0

    /** 每次換圖、停止都加一，背景做到一半的結果對不上就丟掉 */
    @Volatile
    private var generation = 0
    private var started = false

    private var decoder: BitmapRegionDecoder? = null
    private var base: Bitmap? = null
    private var sample = 1
    private var sliceSrcH = 0
    private val slices = HashMap<Int, Bitmap>()
    private val loading = HashSet<Int>()
    private val failed = HashSet<Int>()   // 解不出來的段，不要一直重試

    // 現在需要哪幾段（背景解之前再看一次，已經捲過去的就不解了）
    @Volatile
    private var wantFirst = 0

    @Volatile
    private var wantLast = -1

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val visible = Rect()
    private val dst = RectF()

    // 畫面每畫一格之前看一次現在露出哪一段（捲動、放大、轉向都會經過這裡）
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        updateVisible()
        true
    }

    /** 設定要顯示的圖；w、h 是原圖的寬高 */
    fun setSource(f: File, w: Int, h: Int) {
        if (f == file && w == srcW && h == srcH && started) return
        stop()
        file = f
        srcW = w
        srcH = h
        requestLayout()
        invalidate()
        if (isAttachedToWindow) start()
    }

    /** 這一格被回收時呼叫 */
    fun release() {
        stop()
        file = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
        if (file != null) start()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        stop()
        super.onDetachedFromWindow()
    }

    private fun start() {
        val f = file ?: return
        if (started || srcW <= 0 || srcH <= 0) return
        started = true
        val gen = ++generation
        val w = srcW
        val h = srcH
        executor.execute {
            if (gen != generation) return@execute
            val d = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(f.path)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(f.path, false)
                }
            } catch (t: Throwable) {
                null
            }
            post {
                if (gen != generation) {
                    executor.execute { d?.recycle() }
                    return@post
                }
                decoder = d
                // 先排畫面上那幾段，再排墊底的全圖
                updateVisible()
                loadBase(f, w, h, gen)
            }
        }
    }

    private fun stop() {
        generation++
        started = false
        val d = decoder
        decoder = null
        base = null
        slices.clear()
        loading.clear()
        failed.clear()
        wantFirst = 0
        wantLast = -1
        // 解碼器可能還在背景被用，排到同一條執行緒的最後面再關
        if (d != null) executor.execute { d.recycle() }
        invalidate()
    }

    private fun loadBase(f: File, w: Int, h: Int, gen: Int) {
        executor.execute {
            if (gen != generation) return@execute
            val bmp = try {
                var s = 1
                while ((w.toLong() / s) * (h.toLong() / s) > BASE_MAX_PIXELS) s *= 2
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            } catch (t: Throwable) {
                null
            }
            post {
                if (gen != generation || bmp == null) return@post
                base = bmp
                invalidate()
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (srcW > 0) (w.toLong() * srcH / srcW).toInt() else 0
        setMeasuredDimension(w, max(h, suggestedMinimumHeight))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) {
            // 寬度變了（轉橫向）：每一段的切法跟著變，全部重來
            slices.clear()
            loading.clear()
            failed.clear()
            wantLast = -1
            sliceSrcH = 0
        }
    }

    /** 看現在露出畫面的是哪一段，需要的排進去解，離太遠的放掉 */
    private fun updateVisible() {
        val d = decoder ?: return
        if (width <= 0 || height <= 0 || srcW <= 0 || srcH <= 0) return
        if (!getLocalVisibleRect(visible) || visible.height() <= 0) {
            // 整格都不在畫面上
            if (slices.isNotEmpty()) slices.clear()
            wantLast = -1
            return
        }
        val srcPerView = srcW / width.toFloat()
        if (sliceSrcH == 0) {
            // 原圖比畫面寬時先縮小再解（2 的次方），省記憶體也比較快
            sample = max(1, Integer.highestOneBit(max(1, srcPerView.toInt())))
            sliceSrcH = max(256, (SLICE_VIEW_PX * srcPerView).toInt())
        }
        val margin = visible.height() / 2
        val top = ((visible.top - margin) * srcPerView).toInt().coerceIn(0, srcH - 1)
        val bottom = ((visible.bottom + margin) * srcPerView).toInt().coerceIn(0, srcH - 1)
        val first = top / sliceSrcH
        val last = bottom / sliceSrcH
        wantFirst = first
        wantLast = last
        if (slices.isNotEmpty()) {
            val it = slices.keys.iterator()
            while (it.hasNext()) {
                val i = it.next()
                if (i < first - 1 || i > last + 1) it.remove()
            }
        }
        for (i in first..last) {
            if (i !in slices && i !in failed && loading.add(i)) loadSlice(i, d)
        }
    }

    private fun loadSlice(index: Int, d: BitmapRegionDecoder) {
        val gen = generation
        val sliceH = sliceSrcH
        val s = sample
        val rect = Rect(0, index * sliceH, srcW, min(srcH, (index + 1) * sliceH))
        executor.execute {
            val wanted = gen == generation && index >= wantFirst - 1 && index <= wantLast + 1
            val bmp = if (!wanted) null else try {
                d.decodeRegion(rect, BitmapFactory.Options().apply { inSampleSize = s })
            } catch (t: Throwable) {
                null
            }
            post {
                if (gen != generation || sliceH != sliceSrcH) return@post
                loading.remove(index)
                if (wanted && bmp == null) failed.add(index)
                if (bmp != null && index >= wantFirst - 1 && index <= wantLast + 1) {
                    slices[index] = bmp
                    invalidate()
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (srcW <= 0 || srcH <= 0 || width <= 0) return
        base?.let {
            dst.set(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawBitmap(it, null, dst, paint)
        }
        if (sliceSrcH <= 0) return
        val viewPerSrc = width / srcW.toFloat()
        for ((i, bmp) in slices) {
            val top = i.toLong() * sliceSrcH * viewPerSrc
            val bottom = min(srcH.toLong(), (i + 1).toLong() * sliceSrcH) * viewPerSrc
            dst.set(0f, top, width.toFloat(), bottom)
            canvas.drawBitmap(bmp, null, dst, paint)
        }
    }
}
