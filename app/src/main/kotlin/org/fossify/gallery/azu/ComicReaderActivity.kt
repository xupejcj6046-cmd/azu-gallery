package org.fossify.gallery.azu

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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

/**
 * Azu 相簿：看本模式。把一個資料夾當成一本書看。
 * - 捲動模式：圖片由上往下接成一長條（適合條漫）。
 * - 翻頁模式：一次一頁，可以設成「右翻左」（日漫）或「左翻右」。
 * - 每個資料夾各自記住：看到第幾頁、用哪個模式、翻頁方向。
 * - 翻頁模式可以雙指放大、點兩下放大（AzuPageZoom）；捲動模式也可以（AzuScrollZoom）。
 */
class ComicReaderActivity : SimpleActivity() {

    companion object {
        const val EXTRA_PATH = "azu_comic_path"
        private const val PREFS = "azu_comic"
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif")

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

        binding.comicTitle.text = folder.getFilenameFromPath()
        binding.comicBack.setOnClickListener { finish() }
        binding.comicMode.setOnClickListener {
            scrollMode = !scrollMode
            prefs.edit().putBoolean("mode:$folder", scrollMode).putBoolean("mode_default", scrollMode).apply()
            setupList()
        }
        binding.comicDirection.setOnClickListener {
            rightToLeft = !rightToLeft
            prefs.edit().putBoolean("rtl:$folder", rightToLeft).putBoolean("rtl_default", rightToLeft).apply()
            setupList()
        }

        setupEdgeToEdge(padTopSystem = listOf(binding.comicTopBar), padBottomSystem = listOf(binding.comicPageNumber))
        setupTapHandling()
        pageZoom = AzuPageZoom(binding.comicList, isEnabled = { !scrollMode }, onZoomEnd = ::snapToCurrentPage)
        scrollZoom = AzuScrollZoom(binding.comicList, isEnabled = { scrollMode })
        setupList()
    }

    override fun onPause() {
        super.onPause()
        if (pages.isNotEmpty()) {
            prefs.edit().putInt("page:$folder", currentPage).apply()
        }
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
        inner class Holder(val image: ImageView) : RecyclerView.ViewHolder(image)

        override fun getItemCount() = pages.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val image = LayoutInflater.from(parent.context).inflate(R.layout.azu_item_comic_page, parent, false) as ImageView
            return Holder(image)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val image = holder.image
            val file = pages[position]
            pageZoom?.ensureNormal(image)
            if (scrollMode) {
                image.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                image.adjustViewBounds = true
                image.scaleType = ImageView.ScaleType.FIT_CENTER
                // 還沒載入前先佔一個螢幕高，避免一次載入太多張
                image.minimumHeight = resources.displayMetrics.heightPixels
                Glide.with(image)
                    .load(file)
                    .override(resources.displayMetrics.widthPixels, Target.SIZE_ORIGINAL)
                    .downsample(DownsampleStrategy.FIT_CENTER)
                    .dontTransform()
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean
                        ) = false

                        override fun onResourceReady(
                            resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean
                        ): Boolean {
                            image.minimumHeight = 0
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
            Glide.with(holder.image).clear(holder.image)
        }
    }
}

/** 從資料夾選單或資料夾內選單打開看本模式（上鎖的資料夾要先解鎖）。 */
fun Activity.openComicReader(folder: String) {
    handleLockedFolderOpening(folder) { success ->
        if (success) {
            startActivity(Intent(this, ComicReaderActivity::class.java).putExtra(ComicReaderActivity.EXTRA_PATH, folder))
        }
    }
}
