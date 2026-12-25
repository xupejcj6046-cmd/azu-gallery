package org.fossify.gallery.azu

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.RequestOptions
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getFileOutputStream
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.R
import org.fossify.gallery.activities.SimpleActivity
import org.fossify.gallery.databinding.AzuActivityCollageBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Azu 相簿：把選取的 2～20 張圖片拼成一張。
 * 版型：直向長圖（例如多張截圖接起來）、橫向長圖、格狀；可選間距和背景顏色。
 * 存在第一張圖片所在的資料夾，檔名 Collage_日期_時間.jpg。
 */
class AzuCollageActivity : SimpleActivity() {

    companion object {
        const val MAX_IMAGES = 20
        private const val EXTRA_PATHS = "azu_collage_paths"
        private const val OUTPUT_LONG_SIDE = 2160
        private const val MAX_OUTPUT_PIXELS = 50_000_000.0
        private const val PREVIEW_LONG_SIDE = 1400

        private const val LAYOUT_VERTICAL = 0
        private const val LAYOUT_HORIZONTAL = 1
        private const val LAYOUT_GRID = 2
        private const val PREFS = "azu_collage"
        private const val PREF_LAYOUT = "layout"
        private const val PREF_SPACING = "spacing"
        private const val PREF_BLACK = "black_background"

        fun start(activity: Activity, paths: List<String>) {
            activity.startActivity(Intent(activity, AzuCollageActivity::class.java).putStringArrayListExtra(EXTRA_PATHS, ArrayList(paths)))
        }
    }

    private val binding by viewBinding(AzuActivityCollageBinding::inflate)
    private var paths = ArrayList<String>()
    private var ratios = FloatArray(0) // 寬 / 高
    private var layout = LAYOUT_VERTICAL
    private var spacing = 0           // 0 無、1 細、2 粗
    private var background = Color.WHITE
    private var previewSeq = 0
    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(padTopSystem = listOf(binding.collageTopBar), padBottomSystem = listOf(binding.collagePanel))

        paths = intent.getStringArrayListExtra(EXTRA_PATHS) ?: arrayListOf()
        if (paths.size < 2) {
            toast(getString(R.string.azu_collage_need_images, MAX_IMAGES))
            finish()
            return
        }
        if (paths.size > MAX_IMAGES) paths = ArrayList(paths.take(MAX_IMAGES))

        // 點子 12/25 B7：記住上次的版面、間距、背景
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val saved = AzuRememberedOptions.collage(prefs.getInt(PREF_LAYOUT, LAYOUT_VERTICAL), prefs.getInt(PREF_SPACING, 0), prefs.getBoolean(PREF_BLACK, false))
        layout = saved.layout
        spacing = saved.spacing
        background = if (saved.blackBackground) Color.BLACK else Color.WHITE
        fun changed() {
            prefs.edit().putInt(PREF_LAYOUT, layout).putInt(PREF_SPACING, spacing).putBoolean(PREF_BLACK, background == Color.BLACK).apply()
            updateUi()
            refreshPreview()
        }

        binding.collageBack.setOnClickListener { finish() }
        binding.collageSave.setOnClickListener { save() }
        binding.collageVertical.setOnClickListener { layout = LAYOUT_VERTICAL; changed() }
        binding.collageHorizontal.setOnClickListener { layout = LAYOUT_HORIZONTAL; changed() }
        binding.collageGrid.setOnClickListener { layout = LAYOUT_GRID; changed() }
        binding.collageSpacingNone.setOnClickListener { spacing = 0; changed() }
        binding.collageSpacingThin.setOnClickListener { spacing = 1; changed() }
        binding.collageSpacingThick.setOnClickListener { spacing = 2; changed() }
        binding.collageBgWhite.setOnClickListener { background = Color.WHITE; changed() }
        binding.collageBgBlack.setOnClickListener { background = Color.BLACK; changed() }
        updateUi()

        // 先讀每張圖的長寬比例（用小縮圖，會照 EXIF 轉正）
        ensureBackgroundThread {
            val r = FloatArray(paths.size) { i ->
                try {
                    val b = load(paths[i], 256, 256, crop = false)
                    b.width / b.height.toFloat()
                } catch (e: Exception) {
                    1f
                }
            }
            runOnUiThread {
                ratios = r
                refreshPreview()
            }
        }
    }

    private fun updateUi() {
        val primary = getProperPrimaryColor()
        fun mark(view: TextView, selected: Boolean) = view.setTextColor(if (selected) primary else Color.WHITE)
        mark(binding.collageVertical, layout == LAYOUT_VERTICAL)
        mark(binding.collageHorizontal, layout == LAYOUT_HORIZONTAL)
        mark(binding.collageGrid, layout == LAYOUT_GRID)
        mark(binding.collageSpacingNone, spacing == 0)
        mark(binding.collageSpacingThin, spacing == 1)
        mark(binding.collageSpacingThick, spacing == 2)
        mark(binding.collageBgWhite, background == Color.WHITE)
        mark(binding.collageBgBlack, background == Color.BLACK)
    }

    private fun refreshPreview() {
        if (ratios.isEmpty()) return
        val seq = ++previewSeq
        binding.collageProgress.beVisibleIf(true)
        val plan = plan(PREVIEW_LONG_SIDE.toFloat())
        ensureBackgroundThread {
            val bmp = try {
                render(plan)
            } catch (e: OutOfMemoryError) {
                null
            }
            runOnUiThread {
                if (seq != previewSeq || isDestroyed) return@runOnUiThread
                binding.collageProgress.beVisibleIf(false)
                if (bmp != null) binding.collagePreview.setImageBitmap(bmp)
            }
        }
    }

    /** 每張圖的位置（輸出座標）和整張的大小 */
    private class Plan(val width: Int, val height: Int, val rects: List<RectF>, val crop: Boolean, val background: Int)

    private fun plan(longSide: Float): Plan {
        val n = ratios.size
        // 先用「基準大小」排版，最後整體縮放到需要的大小
        val base = OUTPUT_LONG_SIDE.toFloat()
        val gapRatio = when (spacing) {
            1 -> 0.012f
            2 -> 0.035f
            else -> 0f
        }
        val rects = ArrayList<RectF>()
        var w: Float
        var h: Float
        var crop = false
        when (layout) {
            LAYOUT_VERTICAL -> {
                val gap = base * gapRatio
                w = base + gap * 2
                var y = gap
                for (r in ratios) {
                    val ih = base / r
                    rects.add(RectF(gap, y, gap + base, y + ih))
                    y += ih + gap
                }
                h = y
            }

            LAYOUT_HORIZONTAL -> {
                val gap = base * gapRatio
                h = base + gap * 2
                var x = gap
                for (r in ratios) {
                    val iw = base * r
                    rects.add(RectF(x, gap, x + iw, gap + base))
                    x += iw + gap
                }
                w = x
            }

            else -> {
                crop = true
                val cols = ceil(sqrt(n.toDouble())).toInt()
                val rows = ceil(n / cols.toDouble()).toInt()
                val gap = base * gapRatio
                val cell = (base - gap * (cols + 1)) / cols
                w = base
                h = gap + rows * (cell + gap)
                for (i in 0 until n) {
                    val c = i % cols
                    val row = i / cols
                    // 最後一排不滿的話置中
                    val inRow = if (row == rows - 1) n - row * cols else cols
                    val offset = (cols - inRow) * (cell + gap) / 2f
                    val x = gap + offset + c * (cell + gap)
                    val y = gap + row * (cell + gap)
                    rects.add(RectF(x, y, x + cell, y + cell))
                }
            }
        }

        // 縮放到需要的大小：長邊不超過 longSide，總像素不超過上限
        var scale = min(1f, longSide / max(w, h))
        val pixels = (w * scale).toDouble() * (h * scale)
        if (pixels > MAX_OUTPUT_PIXELS) scale *= sqrt(MAX_OUTPUT_PIXELS / pixels).toFloat()
        // JPEG 一邊最長 65535 像素
        if (max(w, h) * scale > 65000f) scale = 65000f / max(w, h)
        val scaled = rects.map { RectF(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }
        return Plan(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()), scaled, crop, background)
    }

    private fun render(plan: Plan): Bitmap {
        val out = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(plan.background)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        plan.rects.forEachIndexed { i, rect ->
            val tw = max(1, rect.width().roundToInt())
            val th = max(1, rect.height().roundToInt())
            val bmp = try {
                load(paths[i], tw, th, plan.crop)
            } catch (e: Exception) {
                null
            } ?: return@forEachIndexed
            canvas.drawBitmap(bmp, null, rect, paint)
        }
        return out
    }

    private fun load(path: String, w: Int, h: Int, crop: Boolean): Bitmap {
        var options = RequestOptions()
            .format(DecodeFormat.PREFER_ARGB_8888)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
        options = if (crop) options.centerCrop() else options.downsample(DownsampleStrategy.CENTER_INSIDE).fitCenter()
        return Glide.with(applicationContext).asBitmap().load(path).apply(options).submit(w, h).get()
    }

    private fun save() {
        if (saving || ratios.isEmpty()) return
        saving = true
        toast(org.fossify.commons.R.string.saving)
        val plan = plan(Float.MAX_VALUE)
        val folder = paths.first().getParentPath()
        val name = "Collage_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".jpg"
        val target = File(folder, name).absolutePath
        ensureBackgroundThread {
            val bmp = try {
                render(plan)
            } catch (e: OutOfMemoryError) {
                toast(org.fossify.commons.R.string.out_of_memory_error)
                null
            }
            if (bmp == null) {
                saving = false
                return@ensureBackgroundThread
            }
            runOnUiThread {
                getFileOutputStream(FileDirItem(target, name), true) { out ->
                    if (out == null) {
                        saving = false
                        toast(R.string.image_editing_failed)
                        return@getFileOutputStream
                    }
                    ensureBackgroundThread {
                        try {
                            out.use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                            rescanPaths(arrayListOf(target)) {
                                toast(getString(R.string.azu_collage_saved, target))
                                runOnUiThread { finish() }
                            }
                        } catch (e: Exception) {
                            saving = false
                            showErrorToast(e)
                        }
                    }
                }
            }
        }
    }
}
