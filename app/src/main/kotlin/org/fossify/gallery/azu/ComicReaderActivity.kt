package org.fossify.gallery.azu

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.handleLockedFolderOpening
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.gallery.R
import org.fossify.gallery.activities.SimpleActivity
import org.fossify.gallery.databinding.AzuActivityComicReaderBinding
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Azu 相簿：看本模式。把一個資料夾當成一本書看。
 * - 捲動模式：圖片由上往下接成一長條（適合條漫）。
 * - 翻頁模式：一次一頁，可以設成「右翻左」（日漫）或「左翻右」。
 * - 每個資料夾各自記住：看到第幾頁（捲動模式連那一頁看到哪裡也記）、用哪個模式、翻頁方向。
 * - 翻頁模式可以雙指放大、點兩下放大（AzuPageZoom）；捲動模式也可以（AzuScrollZoom）。
 * - 捲動模式裡單張超長的圖用 AzuStripView 分段載入（整張載入會超過系統上限）。
 */
class ComicReaderActivity : SimpleActivity() {

    companion object {
        const val EXTRA_PATH = "azu_comic_path"
        private const val PREFS = "azu_comic"
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif")
        private val STRIP_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
        private const val TYPE_IMAGE = 0
        private const val TYPE_STRIP = 1

        fun listPages(folder: String): List<File> =
            File(folder).listFiles()
                ?.filter { it.isFile && !it.name.startsWith('.') && it.extension.lowercase() in IMAGE_EXTENSIONS }
                ?.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
                .orEmpty()
    }

    private val binding by viewBinding(AzuActivityComicReaderBinding::inflate)
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private var folder = ""
    private var pages: List<File> = emptyList()
    private var scrollMode = false
    private var rightToLeft = true
    private var currentPage = 0
    private var snapHelper: PagerSnapHelper? = null
    private var pageZoom: AzuPageZoom? = null
    private var scrollZoom: AzuScrollZoom? = null

    // 捲動模式：每張圖的寬高（已照 EXIF 轉正）。圖還沒載入就先留對的高度，
    // 不然重開後往回捲，上面的圖載入時高度一變，畫面會一次跳掉好幾頁。
    private val pageSizes = ConcurrentHashMap<String, Pair<Int, Int>>()

    // 捲動模式：單張太長、要分段載入的圖（AzuStripView）
    private val stripPages: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // 捲動模式：上次離開時，畫面正中間是那一頁的幾分之幾（0～1）；-1 = 沒有記
    private var restoreFraction = -1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        folder = intent.getStringExtra(EXTRA_PATH).orEmpty()
        pages = listPages(folder)
        if (pages.isEmpty()) {
            toast(R.string.azu_no_images_in_folder)
            finish()
            return
        }

        scrollMode = prefs.getBoolean("mode:$folder", prefs.getBoolean("mode_default", false))
        rightToLeft = prefs.getBoolean("rtl:$folder", prefs.getBoolean("rtl_default", true))
        currentPage = prefs.getInt("page:$folder", 0).coerceIn(0, pages.lastIndex)
        restoreFraction = prefs.getFloat("pos:$folder", -1f)
        measurePagesInBackground()

        binding.comicTitle.text = folder.getFilenameFromPath()
        binding.comicBack.setOnClickListener { finish() }
        binding.comicMode.setOnClickListener {
            scrollMode = !scrollMode
            restoreFraction = -1f
            prefs.edit().putBoolean("mode:$folder", scrollMode).putBoolean("mode_default", scrollMode).apply()
            setupList()
        }
        binding.comicDirection.setOnClickListener {
            rightToLeft = !rightToLeft
            restoreFraction = -1f
            prefs.edit().putBoolean("rtl:$folder", rightToLeft).putBoolean("rtl_default", rightToLeft).apply()
            setupList()
        }

        setupEdgeToEdge(padTopSystem = listOf(binding.comicTopBar), moveBottomSystem = listOf(binding.comicPageNumber))
        setupTapHandling()
        pageZoom = AzuPageZoom(binding.comicList, isEnabled = { !scrollMode }, onZoomEnd = ::snapToCurrentPage)
        scrollZoom = AzuScrollZoom(binding.comicList, isEnabled = { scrollMode })
        setupList()
    }

    override fun onPause() {
        super.onPause()
        if (pages.isNotEmpty()) {
            val editor = prefs.edit().putInt("page:$folder", currentPage)
            val fraction = if (scrollMode) currentScrollFraction() else null
            if (fraction != null) editor.putFloat("pos:$folder", fraction) else editor.remove("pos:$folder")
            editor.apply()
        }
    }

    /** 捲動模式：列表已經捲到 currentPage 之後，再捲到 restoreFraction 記的那個位置（那一頁的幾分之幾） */
    private fun restoreScrollFraction() {
        val list = binding.comicList
        val page = currentPage
        val fraction = restoreFraction
        restoreFraction = -1f
        if (!scrollMode || fraction !in 0f..1f) return
        // 等列表排好、知道這一頁多高，再捲過去
        list.post {
            val manager = list.layoutManager as? LinearLayoutManager ?: return@post
            val child = manager.findViewByPosition(page) ?: return@post
            if (!scrollMode || child.height <= 0) return@post
            manager.scrollToPositionWithOffset(page, (list.height / 2f - fraction * child.height).roundToInt())
        }
    }

    /** 轉成橫向／直向：捲動模式每一頁的高度都跟著變，照原本看到的地方捲回去（不然會跑到別頁） */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!scrollMode || pages.isEmpty()) return
        val fraction = currentScrollFraction() ?: return
        val list = binding.comicList
        val page = currentPage
        val oldWidth = list.width
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int, oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                if (right - left == oldWidth) return   // 還沒換成新的寬度
                list.removeOnLayoutChangeListener(this)
                list.post {
                    if (!scrollMode || isDestroyed) return@post
                    currentPage = page
                    restoreFraction = fraction
                    list.scrollToPosition(page)
                    restoreScrollFraction()
                    updatePageNumber()
                }
            }
        }
        list.addOnLayoutChangeListener(listener)
        // 寬度沒變（例如只是分割畫面改高度）就不用處理
        list.postDelayed({ list.removeOnLayoutChangeListener(listener) }, 1500)
    }

    /** 捲動模式：畫面正中間落在目前這一頁的幾分之幾 */
    private fun currentScrollFraction(): Float? {
        val list = binding.comicList
        val manager = list.layoutManager as? LinearLayoutManager ?: return null
        val child = list.findChildViewUnder(list.width / 2f, list.height / 2f) ?: return null
        if (manager.getPosition(child) != currentPage || child.height <= 0) return null
        return ((list.height / 2f - child.top) / child.height).coerceIn(0f, 1f)
    }

    /** 量一張圖的寬高（只讀檔頭，不解整張圖） */
    private fun measurePage(file: File): Pair<Int, Int>? {
        pageSizes[file.path]?.let { return it }
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            val orientation = try {
                ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (e: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            val sideways = orientation == ExifInterface.ORIENTATION_ROTATE_90 || orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                orientation == ExifInterface.ORIENTATION_TRANSPOSE || orientation == ExifInterface.ORIENTATION_TRANSVERSE
            val size = if (sideways) opts.outHeight to opts.outWidth else opts.outWidth to opts.outHeight
            // 照螢幕寬度載入後還是超過上限的長圖：改用分段載入
            // （只收沒有轉向標記、而且確定可以分段解碼的格式；其他的照舊縮小載入）
            val upright = orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED
            if (upright && file.extension.lowercase() in STRIP_EXTENSIONS) {
                val metrics = resources.displayMetrics
                val fit = min(1f, min(metrics.widthPixels, metrics.heightPixels) / size.first.toFloat())
                if (size.first * fit * size.second * fit > AzuStripDownsample.MAX_PIXELS) stripPages.add(file.path)
            }
            pageSizes.putIfAbsent(file.path, size) ?: size
        } catch (e: Exception) {
            null
        }
    }

    /** 背景先把每一頁的寬高量好，從目前這頁往前後兩邊量（近的先） */
    private fun measurePagesInBackground() {
        val all = pages
        val start = currentPage
        Thread {
            for (d in all.indices) {
                if (isDestroyed) return@Thread
                all.getOrNull(start - d)?.let { measurePage(it) }
                all.getOrNull(start + d + 1)?.let { measurePage(it) }
            }
        }.start()
    }

    private fun setupList() {
        val list = binding.comicList
        pageZoom?.reset()
        scrollZoom?.reset()
        snapHelper?.attachToRecyclerView(null)
        snapHelper = null

        list.layoutManager = if (scrollMode) {
            LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false)
        } else {
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, rightToLeft)
        }
        list.adapter = PageAdapter()
        if (!scrollMode) {
            snapHelper = PagerSnapHelper().also { it.attachToRecyclerView(list) }
        }
        list.clearOnScrollListeners()
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = updateCurrentPage()
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) = updateCurrentPage()
        })
        list.scrollToPosition(currentPage)
        restoreScrollFraction()

        binding.comicMode.setText(if (scrollMode) R.string.azu_mode_scroll else R.string.azu_mode_page)
        binding.comicDirection.setText(if (rightToLeft) R.string.azu_direction_rtl else R.string.azu_direction_ltr)
        binding.comicDirection.beVisibleIf(!scrollMode)
        updatePageNumber()
    }

    private fun updateCurrentPage() {
        val manager = binding.comicList.layoutManager as? LinearLayoutManager ?: return
        val list = binding.comicList
        val position = if (scrollMode) {
            // 捲動模式：以畫面正中間那張當作「目前這一頁」
            list.findChildViewUnder(list.width / 2f, list.height / 2f)?.let { manager.getPosition(it) } ?: RecyclerView.NO_POSITION
        } else {
            snapHelper?.findSnapView(manager)?.let { manager.getPosition(it) } ?: RecyclerView.NO_POSITION
        }
        if (position != RecyclerView.NO_POSITION && position != currentPage) {
            pageZoom?.reset()
            currentPage = position
            updatePageNumber()
        }
    }

    /** 縮放結束後，列表如果停在兩頁中間，就對齊到最近的一頁 */
    private fun snapToCurrentPage() {
        val helper = snapHelper ?: return
        val manager = binding.comicList.layoutManager ?: return
        val view = helper.findSnapView(manager) ?: return
        val distance = helper.calculateDistanceToFinalSnap(manager, view) ?: return
        if (distance[0] != 0 || distance[1] != 0) {
            binding.comicList.smoothScrollBy(distance[0], distance[1])
        }
    }

    private fun updatePageNumber() {
        binding.comicPageNumber.text = getString(R.string.azu_page_number, currentPage + 1, pages.size)
    }

    private fun goToPage(page: Int) {
        if (page !in pages.indices) return
        pageZoom?.reset()
        currentPage = page
        binding.comicList.smoothScrollToPosition(page)
        updatePageNumber()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTapHandling() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val width = binding.comicList.width
                if (!scrollMode && width > 0) {
                    // 翻頁模式：點左右兩側翻頁，點中間顯示／隱藏上方工具列
                    val leftSide = e.x < width / 3f
                    val rightSide = e.x > width * 2 / 3f
                    if (leftSide || rightSide) {
                        val forward = if (rightToLeft) leftSide else rightSide
                        goToPage(if (forward) currentPage + 1 else currentPage - 1)
                        return true
                    }
                }
                toggleBars()
                return true
            }
        })
        binding.comicList.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                detector.onTouchEvent(e)
                return false
            }
        })
    }

    private fun toggleBars() {
        val show = binding.comicTopBar.visibility != View.VISIBLE
        binding.comicTopBar.beVisibleIf(show)
        binding.comicPageNumber.beVisibleIf(show)
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageAdapter.Holder>() {
        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val image = view as? ImageView
            val strip = view as? AzuStripView
        }

        override fun getItemCount() = pages.size

        override fun getItemViewType(position: Int): Int {
            if (!scrollMode) return TYPE_IMAGE
            val file = pages[position]
            if (pageSizes[file.path] == null) measurePage(file)
            return if (file.path in stripPages) TYPE_STRIP else TYPE_IMAGE
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            if (viewType == TYPE_STRIP) {
                val strip = AzuStripView(parent.context)
                strip.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                return Holder(strip)
            }
            val image = LayoutInflater.from(parent.context).inflate(R.layout.azu_item_comic_page, parent, false) as ImageView
            return Holder(image)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val file = pages[position]
            holder.strip?.let { strip ->
                val size = pageSizes[file.path] ?: measurePage(file) ?: return
                strip.setSource(file, size.first, size.second)
                return
            }
            val image = holder.image ?: return
            pageZoom?.ensureNormal(image)
            if (scrollMode) {
                image.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                image.adjustViewBounds = true
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                // 還沒載入前先照圖的比例把高度留好（往回捲才不會跳）；
                // 量不到寬高的圖先佔一個螢幕高，避免一次載入太多張
                val size = pageSizes[file.path] ?: measurePage(file)
                image.minimumHeight = if (size == null) resources.displayMetrics.heightPixels else 0
                Glide.with(image)
                    .load(file)
                    .override(resources.displayMetrics.widthPixels, Target.SIZE_ORIGINAL)
                    .downsample(AzuStripDownsample)
                    .dontTransform()
                    .placeholder(size?.let { AzuSizeDrawable(it.first, it.second) })
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean
                        ) = false

                        override fun onResourceReady(
                            resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean
                        ): Boolean {
                            image.minimumHeight = 0
                            if (resource.intrinsicWidth > 0 && resource.intrinsicHeight > 0) {
                                pageSizes[file.path] = resource.intrinsicWidth to resource.intrinsicHeight
                            }
                            return false
                        }
                    })
                    .into(image)
            } else {
                image.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                image.adjustViewBounds = false
                image.minimumHeight = 0
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                // 載入到螢幕的兩倍大（不超過原圖），放大時才不會糊
                val metrics = resources.displayMetrics
                Glide.with(image)
                    .load(file)
                    .override(metrics.widthPixels * 2, metrics.heightPixels * 2)
                    .downsample(DownsampleStrategy.CENTER_INSIDE)
                    .dontTransform()
                    .into(image)
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.strip?.release()
            holder.image?.let { Glide.with(it).clear(it) }
        }
    }
}

/**
 * 捲動模式的縮圖規則：寬度縮到螢幕寬（不放大）；單張圖太長時再縮小，整張不超過約 2200 萬像素。
 * （超過的長圖正常會走 AzuStripView 分段載入，不會到這裡；這裡是分段載入不能用時的保底。）
 * 系統一次能畫的圖有大小上限（常見是 100 MB，約 2600 萬像素），超過會直接閃退
 * （實測 720×60000 的長圖會閃退：Canvas: trying to draw too large bitmap）。
 */
private object AzuStripDownsample : DownsampleStrategy() {
    const val MAX_PIXELS = 22_000_000f

    override fun getScaleFactor(sourceWidth: Int, sourceHeight: Int, requestedWidth: Int, requestedHeight: Int): Float {
        val fit = min(1f, requestedWidth / sourceWidth.toFloat())
        val pixels = sourceWidth * fit * sourceHeight * fit
        return if (pixels > MAX_PIXELS) fit * sqrt(MAX_PIXELS / pixels) else fit
    }

    override fun getSampleSizeRounding(sourceWidth: Int, sourceHeight: Int, requestedWidth: Int, requestedHeight: Int) =
        SampleSizeRounding.QUALITY
}

/** 看不見、只有寬高的佔位圖：讓還沒載入的頁先佔好跟圖一樣比例的位置 */
private class AzuSizeDrawable(private val w: Int, private val h: Int) : Drawable() {
    override fun draw(canvas: Canvas) {}
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSPARENT
    override fun getIntrinsicWidth() = w
    override fun getIntrinsicHeight() = h
}

/** 從資料夾選單或資料夾內選單打開看本模式（上鎖的資料夾要先解鎖）。 */
fun Activity.openComicReader(folder: String) {
    handleLockedFolderOpening(folder) { success ->
        if (success) {
            startActivity(Intent(this, ComicReaderActivity::class.java).putExtra(ComicReaderActivity.EXTRA_PATH, folder))
        }
    }
}
