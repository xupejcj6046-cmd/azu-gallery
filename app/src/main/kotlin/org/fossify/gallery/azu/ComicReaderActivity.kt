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
import android.view.ContextThemeWrapper
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.SeekBar
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
import android.net.Uri
import org.fossify.commons.extensions.beGone
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.extensions.shareMediumPath
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getPopupMenuTheme
import org.fossify.commons.extensions.handleLockedFolderOpening
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updatePaddingWithBase
import org.fossify.commons.extensions.viewBinding
import org.fossify.gallery.R
import org.fossify.gallery.activities.SimpleActivity
import org.fossify.gallery.databinding.AzuActivityComicReaderBinding
import org.fossify.gallery.extensions.config
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.recyclerview.widget.GridLayoutManager
import android.widget.FrameLayout
import android.widget.TextView
import android.graphics.Color
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.getProperPrimaryColor

/**
 * Azu 相簿：看本模式。把一個資料夾當成一本書看。
 * - 捲動模式：圖片由上往下接成一長條（適合條漫）。
 * - 翻頁模式：一次一頁，可以設成「右翻左」（日漫）或「左翻右」。
 * - 每個資料夾各自記住：看到第幾頁（捲動模式連那一頁看到哪裡也記）、用哪個模式、翻頁方向。
 * - 翻頁模式可以雙指放大、點兩下放大（AzuPageZoom）；捲動模式也可以（AzuScrollZoom）。
 * - 捲動模式裡單張超長的圖用 AzuStripView 分段載入（整張載入會超過系統上限）。
 * - 下方工具列：拖曳跳到指定頁；「更多選項」裡有音量鍵翻頁、螢幕恆亮、上一本／下一本。
 * - 看到最後一頁會出現「下一本」：同一層資料夾裡，照名稱排在後面、裡面有圖片的那一個。
 */
class ComicReaderActivity : SimpleActivity() {

    companion object {
        const val EXTRA_PATH = "azu_comic_path"

        /** 要看的是一個漫畫壓縮檔（zip／rar／7z，完整路徑）。從別的 App 或選檔畫面來的則是放在 intent.data */
        const val EXTRA_ARCHIVE = "azu_comic_archive"
        /** azu23：從「最近看過」長按「換封面」打開：一開就是頁面總覽，點一頁設為封面後關掉 */
        const val EXTRA_PICK_COVER = "azu_comic_pick_cover"
        private const val PREFS = "azu_comic"
        private val IMAGE_EXTENSIONS = AzuBookArchive.IMAGE_EXTENSIONS
        private val STRIP_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
        private const val TYPE_IMAGE = 0
        private const val TYPE_STRIP = 1
        private const val MENU_VOLUME_KEYS = 1
        private const val MENU_KEEP_SCREEN_ON = 2
        private const val MENU_PREV_BOOK = 3
        private const val MENU_NEXT_BOOK = 4
        private const val MENU_OVERVIEW = 5
        private const val MENU_SET_COVER = 6
        private const val MENU_RESET_COVER = 7
        private const val MAX_SIBLINGS_CHECKED = 200

        private fun isPage(file: File) =
            file.isFile && !file.name.startsWith('.') && file.extension.lowercase() in IMAGE_EXTENSIONS

        /** 看本記過進度的鍵（「page:<資料夾或壓縮檔>」），相似照片拿來排除看過的漫畫資料夾 */
        fun progressKeys(context: Context): Set<String> =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.keys.filterTo(HashSet()) { it.startsWith("page:") }

        /** 資料夾改名：這個資料夾（和底下的資料夾）記的頁數、模式、方向跟著走 */
        fun moveFolderPrefs(context: Context, oldDir: String, newDir: String) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            var changed = false
            for ((key, value) in prefs.all) {
                for (kind in listOf("page:", "pos:", "mode:", "rtl:")) {
                    val head = kind + oldDir
                    if (!key.startsWith(head)) continue
                    val rest = key.substring(head.length)
                    if (rest.isNotEmpty() && !rest.startsWith("/")) continue
                    val newKey = kind + newDir + rest
                    when (value) {
                        is Int -> editor.putInt(newKey, value)
                        is Float -> editor.putFloat(newKey, value)
                        is Boolean -> editor.putBoolean(newKey, value)
                        else -> continue
                    }
                    editor.remove(key)
                    changed = true
                }
            }
            if (changed) editor.apply()
        }

        /** 只看檔名（副檔名），不對每個檔案問一次檔案系統：幾千張的資料夾問 isFile 會慢（點子 12/25 A6） */
        fun listPages(folder: String): List<File> {
            val dir = File(folder)
            return dir.list()
                ?.filter { name -> !name.startsWith('.') && name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS }
                ?.sortedWith(NaturalOrder)
                ?.map { File(dir, it) }
                .orEmpty()
        }
    }

    private val binding by viewBinding(AzuActivityComicReaderBinding::inflate)
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private var folder = ""

    // 記「看到哪一頁、翻頁方式」用的名字：資料夾就是資料夾路徑，壓縮檔是壓縮檔的路徑
    private var bookKey = ""
    private var bookTitle = ""

    // 現在看的是漫畫壓縮檔時，那個檔案的路徑（從別的 App 開、對不回路徑的話是 null）
    private var archivePath: String? = null

    // 對不回路徑、只能透過網址讀的壓縮檔：那個網址（記到「最近看過」用）
    private var sourceUri: Uri? = null
    private var pages: List<File> = emptyList()
    private var pickCoverShown = false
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

    // 更多選項（所有的書共用）
    private var volumeKeys = false
    private var keepScreenOn = true

    // 同一層資料夾裡的上一本／下一本（背景找，找到才有值）
    private var prevBook: String? = null
    private var nextBook: String? = null

    // 已經翻到底還想往後翻（這時就算工具列收起來也顯示「下一本」）
    private var endReached = false
    private var seeking = false
    private var lastPageToastAt = 0L

    // 翻頁模式：預先載入的下一頁（翻過去時不用等解碼）
    private var preloadTarget: Target<Drawable>? = null
    private var preloadedPage = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        holdKeyFocus()

        binding.comicBack.setOnClickListener { finish() }
        setupEdgeToEdge(padTopSystem = listOf(binding.comicTopBar), moveBottomSystem = listOf(binding.comicNextBook))

        // 從別的 App「用 Azu 相簿打開」進來的（走 manifest 裡的別名）：只收它給的檔案網址，
        // 不收路徑參數——不然別的 App 可以叫這個畫面去開上鎖的資料夾。
        val fromOutside = intent.component?.className != ComicReaderActivity::class.java.name
        val archive = if (fromOutside) null else intent.getStringExtra(EXTRA_ARCHIVE)
        val uri = intent.data
        // 紅隊 12/25 第 5 項：從別名進來又沒帶網址的（指名元件、只帶 azu_comic_path）直接結束，不准開資料夾
        if (fromOutside && uri == null) {
            finish()
            return
        }
        if (fromOutside && uri != null) {
            // 別的 App 給的網址指到上鎖資料夾裡的壓縮檔（file://、相簿自己的分享網址、媒體庫網址），先問密碼。
            // Codex 審查 12/25 第 3 項：網址只解析一次，查上鎖跟開檔用同一份來源（提供者兩次回不同路徑也繞不過）
            val source = AzuBookArchive.fromOutsideUri(this, uri, "${org.fossify.gallery.BuildConfig.APPLICATION_ID}.provider")
            if (source == null) {
                azuShowFailedAndFinish(getString(R.string.azu_book_open_failed))
                return
            }
            AzuIntentGuard.checkLocked(this, listOfNotNull(source.file?.path)) { ok ->
                if (ok) openArchive(null, uri, true, source) else finish()
            }
            return
        }
        if (archive != null || uri != null) {
            openArchive(archive, uri, fromOutside)
            return
        }

        folder = if (fromOutside) "" else intent.getStringExtra(EXTRA_PATH).orEmpty()
        bookKey = folder
        bookTitle = folder.getFilenameFromPath()
        // 點子 12/25 A6：幾千張的資料夾列檔、排序要一陣子，先顯示「正在打開」，在背景列好再開始看（原本畫面會停住）
        binding.comicTitle.text = bookTitle
        binding.comicBottomBar.beGone()
        binding.comicMode.beGone()
        binding.comicDirection.beGone()
        binding.comicLoading.beVisible()
        binding.comicLoading.text = getString(R.string.azu_book_opening)
        val folderToList = folder
        Thread {
            val listed = listPages(folderToList)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (listed.isEmpty()) {
                    toast(R.string.azu_no_images_in_folder)
                    finish()
                    return@runOnUiThread
                }
                pages = listed
                binding.comicLoading.beGone()
                binding.comicBottomBar.beVisible()
                binding.comicMode.beVisible()
                binding.comicDirection.beVisible()
                startReading()
            }
        }.start()
    }

    /** 壓縮檔：背景把裡面的圖解到暫存區，解好再開始看 */
    private fun openArchive(path: String?, uri: Uri?, fromOutside: Boolean, prepared: AzuBookArchive.Source? = null) {
        binding.comicBottomBar.beGone()
        binding.comicMode.beGone()
        binding.comicDirection.beGone()
        binding.comicLoading.beVisible()
        binding.comicLoading.text = getString(R.string.azu_book_opening)
        val appContext = applicationContext
        Thread {
            val source = prepared ?: if (path != null) AzuBookArchive.fromFile(File(path)) else AzuBookArchive.fromUri(appContext, uri!!)
            runOnUiThread { if (!isDestroyed) binding.comicTitle.text = source.title }
            var lastShown = 0L
            val result = AzuBookArchive.prepare(appContext, source, isCancelled = { isDestroyed }) { done, total ->
                val now = System.currentTimeMillis()
                if (now - lastShown > 120 || done == total) {
                    lastShown = now
                    // rar／7z 要從頭讀到尾才知道總共幾頁，這時 total 是 0，只顯示解好幾頁
                    val text = if (total > 0) getString(R.string.azu_book_opening_progress, done, total) else getString(R.string.azu_book_opening_count, done)
                    runOnUiThread { if (!isDestroyed) binding.comicLoading.text = text }
                }
            }
            // 選檔時拿的「之後還能讀」權限：只有打開成功、而且只能用網址讀的才用得到（離開時記到「最近看過」），其他的還給系統。
            // 從別的 App 開的不還任何權限（那種網址是別人給的，不是這裡拿的）
            if (uri != null && !fromOutside && !(result is AzuBookArchive.Result.Ok && source.file == null)) {
                AzuRecentBooks.releaseUnlessListed(appContext, uri)
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                when (result) {
                    is AzuBookArchive.Result.Ok -> {
                        folder = result.dir.path
                        bookKey = source.key
                        bookTitle = source.title
                        archivePath = source.file?.path
                        sourceUri = if (source.file == null) source.uri else null
                        pages = listPages(folder)
                        if (pages.isEmpty()) {
                            toast(R.string.azu_book_no_images)
                            if (!fromOutside) uri?.let { ensureBackgroundThread { AzuRecentBooks.releaseUnlessListed(appContext, it) } }
                            finish()
                            return@runOnUiThread
                        }
                        binding.comicLoading.beGone()
                        binding.comicBottomBar.beVisible()
                        binding.comicMode.beVisible()
                        binding.comicDirection.beVisible()
                        startReading()
                    }

                    is AzuBookArchive.Result.Failed -> azuShowFailedAndFinish(result.message)

                    AzuBookArchive.Result.Cancelled -> finish()
                }
            }
        }.start()
    }

    /**
     * 12/30 走查：打不開的原因（「可能已損壞、有密碼、是分卷壓縮的其中一個…」）原本用 toast 顯示，
     * Android 12 以上 toast 最多兩行，後面被切掉（realme 看到「…或不是漫畫壓…」）。改成對話框，看完再關掉這個畫面
     */
    private fun azuShowFailedAndFinish(message: String) {
        if (isFinishing || isDestroyed) return
        getAlertDialogBuilder()
            .setMessage(message)
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .setOnDismissListener { if (!isFinishing) finish() }
            .show()
    }

    /** 頁面清單準備好之後才做的事 */
    private fun startReading() {
        if (intent.getBooleanExtra(EXTRA_PICK_COVER, false) && !pickCoverShown) {
            pickCoverShown = true
            binding.comicList.post { if (!isFinishing && !isDestroyed) showOverview(pickCover = true) }
        }
        scrollMode = prefs.getBoolean("mode:$bookKey", prefs.getBoolean("mode_default", false))
        rightToLeft = prefs.getBoolean("rtl:$bookKey", prefs.getBoolean("rtl_default", true))
        currentPage = prefs.getInt("page:$bookKey", 0).coerceIn(0, pages.lastIndex)
        restoreFraction = prefs.getFloat("pos:$bookKey", -1f)
        measurePagesInBackground()

        binding.comicTitle.text = bookTitle
        binding.comicMode.setOnClickListener {
            scrollMode = !scrollMode
            restoreFraction = -1f
            prefs.edit().putBoolean("mode:$bookKey", scrollMode).putBoolean("mode_default", scrollMode).apply()
            setupList()
        }
        binding.comicDirection.setOnClickListener {
            rightToLeft = !rightToLeft
            restoreFraction = -1f
            prefs.edit().putBoolean("rtl:$bookKey", rightToLeft).putBoolean("rtl_default", rightToLeft).apply()
            setupList()
        }

        volumeKeys = prefs.getBoolean("volume_keys", false)
        keepScreenOn = prefs.getBoolean("keep_screen_on", true)
        applyKeepScreenOn()
        binding.comicMore.setOnClickListener { showMoreMenu() }
        binding.comicPageNumber.setOnClickListener { if (pages.size > 1) showOverview() } // azu23：點頁碼打開頁面總覽
        binding.comicNextBook.setOnClickListener { nextBook?.let { openBook(it) } }
        setupSeekBar()
        findSiblingBooks()

        // 下方工具列要讓開系統的手勢區：螢幕最底下那一條是「上滑回主畫面／左右滑切換 App」，
        // 拖曳條放在裡面的話，拖到一半會被系統搶走（實測過）。
        // 有些手機不回報手勢區的大小，所以最少也墊高 16dp。
        val minBottom = (16 * resources.displayMetrics.density).roundToInt()
        binding.comicBottomBar.updatePaddingWithBase(bottom = minBottom) // 舊系統不一定會通知下面那一段，先墊好
        ViewCompat.setOnApplyWindowInsetsListener(binding.comicBottomBar) { view, insets ->
            val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars()).bottom
            val gestures = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures()).bottom
            view.updatePaddingWithBase(bottom = maxOf(bars, gestures, minBottom))
            insets
        }
        setupTapHandling()
        pageZoom = AzuPageZoom(binding.comicList, isEnabled = { !scrollMode }, onZoomEnd = ::snapToCurrentPage)
        scrollZoom = AzuScrollZoom(binding.comicList, isEnabled = { scrollMode })
        setupList()
    }

    override fun onPause() {
        super.onPause()
        if (pages.isNotEmpty()) {
            val editor = prefs.edit().putInt("page:$bookKey", currentPage)
            val fraction = if (scrollMode) currentScrollFraction() else null
            if (fraction != null) editor.putFloat("pos:$bookKey", fraction) else editor.remove("pos:$bookKey")
            editor.apply()
            // 從「最近看過」打開來換封面的：不算看過（清單順序不變）
            if (!intent.getBooleanExtra(EXTRA_PICK_COVER, false)) recordRecent()
        }
    }

    /** 記到「最近看過的漫畫」（主畫面選單「打開漫畫檔」會列出來） */
    /** 這本書在「最近看過」和封面設定裡用的種類和位置；暫存區裡的書（沒有來源）回傳 null */
    private fun bookTarget(): Pair<String, String>? {
        val archive = archivePath
        val uri = sourceUri
        return when {
            archive != null -> AzuRecentBooks.KIND_FILE to archive
            bookKey == folder -> AzuRecentBooks.KIND_FOLDER to folder
            uri != null -> AzuRecentBooks.KIND_URI to uri.toString()
            else -> null
        }
    }

    private fun recordRecent() {
        val uri = sourceUri
        val (kind, target) = bookTarget() ?: return
        val book = AzuRecentBooks.Book(kind, target, bookTitle, currentPage, pages.size, System.currentTimeMillis())
        val appContext = applicationContext
        val firstPage = pages.firstOrNull()
        val archive = archivePath?.let { File(it) }
        ensureBackgroundThread {
            // 只能透過網址讀的：要有「之後還能讀」的權限才記，不然清單裡點了也打不開
            if (kind == AzuRecentBooks.KIND_URI && !AzuRecentBooks.hasPersistedRead(appContext, uri!!)) return@ensureBackgroundThread
            AzuRecentBooks.record(appContext, book)
            // azu23：壓縮檔順便用已經解好的第一頁做自動封面（從選檔畫面開的書只有這個機會）
            if (kind != AzuRecentBooks.KIND_FOLDER && firstPage != null) AzuBookCovers.rememberFromPage(appContext, target, archive, firstPage)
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
            if ((opts.outWidth <= 0 || opts.outHeight <= 0) && file.extension.equals("jxl", true)) {
                // 系統讀不出 .jxl 的寬高，改用 JXL 解碼器讀（只讀檔頭資訊）
                com.awxkee.jxlcoder.JxlCoder.getSize(file.readBytes())?.let { opts.outWidth = it.width; opts.outHeight = it.height }
            }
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
        // 捲出畫面的頁只多留一頁在記憶體（清單元件預設留兩頁）。看本的每一頁都是一整張大圖，
        // 條漫一頁可能幾十 MB；往回翻時多半還在圖片快取裡，不夠再重新讀。
        list.setItemViewCacheSize(1)
        if (!scrollMode) {
            snapHelper = PagerSnapHelper().also { it.attachToRecyclerView(list) }
        }
        list.clearOnScrollListeners()
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = updateCurrentPage()
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                updateCurrentPage()
                // 捲動模式捲到最底：顯示「下一本」
                if (scrollMode && newState == RecyclerView.SCROLL_STATE_IDLE && !recyclerView.canScrollVertically(1)) {
                    onEndReached(showToast = false)
                }
            }
        })
        list.scrollToPosition(currentPage)
        restoreScrollFraction()

        // 畫面窄（不到 360dp）或字體調大時，「模式：翻頁」縮成「翻頁」，不然標題會被擠到只剩兩三個字
        val screen = resources.configuration
        val tight = screen.screenWidthDp < 360 || screen.fontScale > 1.15f
        binding.comicMode.setText(
            when {
                scrollMode && tight -> R.string.azu_mode_scroll_short
                scrollMode -> R.string.azu_mode_scroll
                tight -> R.string.azu_mode_page_short
                else -> R.string.azu_mode_page
            }
        )
        binding.comicDirection.setText(if (rightToLeft) R.string.azu_direction_rtl else R.string.azu_direction_ltr)
        binding.comicDirection.beVisibleIf(!scrollMode)
        // 「右翻左」時拖曳條也反過來（第 1 頁在右邊），跟翻頁方向一致
        binding.comicSeek.layoutDirection = if (!scrollMode && rightToLeft) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        endReached = false
        preloadedPage = -1 // 換模式、換方向後重新預載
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
        // 手指正在拖的時候不去動拖曳條（不然會跟手指搶）
        if (!seeking && binding.comicSeek.progress != currentPage) binding.comicSeek.progress = currentPage
        updateNextBook()
        preloadNextPage()
    }

    /** 翻頁模式載入一頁的方式：載到螢幕的兩倍大（不超過原圖），放大時才不會糊。顯示和預先載入要用同一套，快取才對得上 */
    private fun pageRequest(file: File) = resources.displayMetrics.let { metrics ->
        Glide.with(this)
            .load(file)
            .override(metrics.widthPixels * 2, metrics.heightPixels * 2)
            .downsample(DownsampleStrategy.CENTER_INSIDE)
            .dontTransform()
    }

    /**
     * 翻頁模式：先在背景把下一頁解好放著。原本是翻過去那一下才開始讀檔，大張的頁面會先看到黑畫面再跳出來。
     * 只預載一頁（往後翻的那一頁）；前一頁剛看過，本來就還留在記憶體裡。拖曳跳頁時不預載。
     */
    private fun preloadNextPage() {
        val next = currentPage + 1
        if (scrollMode || seeking || isDestroyed || next == preloadedPage) return
        preloadTarget?.let { Glide.with(this).clear(it) }
        preloadTarget = null
        preloadedPage = next
        val file = pages.getOrNull(next) ?: return
        preloadTarget = pageRequest(file).preload()
    }

    private fun goToPage(page: Int) {
        if (page !in pages.indices) return
        pageZoom?.reset()
        currentPage = page
        binding.comicList.smoothScrollToPosition(page)
        updatePageNumber()
    }

    /** 往後／往前翻一頁（點畫面兩側、音量鍵）。捲動模式是捲大約一個畫面。 */
    private fun turnPage(forward: Boolean) {
        val list = binding.comicList
        if (scrollMode) {
            if (forward && !list.canScrollVertically(1)) {
                onEndReached(showToast = true)
                return
            }
            list.smoothScrollBy(0, ((if (forward) 0.8f else -0.8f) * list.height).roundToInt())
        } else {
            if (forward && currentPage >= pages.lastIndex) {
                onEndReached(showToast = true)
                return
            }
            goToPage(if (forward) currentPage + 1 else currentPage - 1)
        }
    }

    /** 拖曳條：直接跳到那一頁（不用動畫，拖的時候才跟得上） */
    private fun jumpToPage(page: Int) {
        if (page !in pages.indices || page == currentPage) return
        val list = binding.comicList
        val manager = list.layoutManager as? LinearLayoutManager ?: return
        pageZoom?.reset()
        scrollZoom?.reset()
        restoreFraction = -1f
        currentPage = page
        list.stopScroll()
        manager.scrollToPositionWithOffset(page, 0)
        updatePageNumber()
    }

    private fun setupSeekBar() {
        val seek = binding.comicSeek
        seek.max = pages.lastIndex.coerceAtLeast(0)
        seek.progress = currentPage
        // 頁碼的寬度固定成最寬的樣子（例如 120 / 120），拖的時候拖曳條才不會跟著忽長忽短
        val label = binding.comicPageNumber
        val widest = label.paint.measureText(getString(R.string.azu_page_number, pages.size, pages.size))
        label.minWidth = (widest + label.paddingStart + label.paddingEnd).roundToInt() + 1
        // 只有一頁就不用拖（留著位置，頁碼才不會跑到左邊）
        seek.visibility = if (pages.size > 1) View.VISIBLE else View.INVISIBLE
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) jumpToPage(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                seeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                seeking = false
                // 放開後對齊實際停在的那一頁（捲動模式遇到很短的頁，實際可能差一頁）
                seekBar.post { if (!isDestroyed) updatePageNumber() }
            }
        })
    }

    // ---- 更多選項：音量鍵翻頁、螢幕恆亮、上一本／下一本 ----

    private fun applyKeepScreenOn() {
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun showMoreMenu() {
        PopupMenu(ContextThemeWrapper(this, getPopupMenuTheme()), binding.comicMore, Gravity.START).apply {
            menu.add(0, MENU_VOLUME_KEYS, 0, R.string.azu_comic_volume_keys).setCheckable(true).isChecked = volumeKeys
            menu.add(0, MENU_KEEP_SCREEN_ON, 1, R.string.azu_comic_keep_screen_on).setCheckable(true).isChecked = keepScreenOn
            prevBook?.let { menu.add(0, MENU_PREV_BOOK, 2, getString(R.string.azu_comic_prev_book, bookName(it))) }
            nextBook?.let { menu.add(0, MENU_NEXT_BOOK, 3, getString(R.string.azu_comic_next_book, bookName(it))) }
            // azu23：頁面總覽、自訂封面
            if (pages.size > 1) menu.add(0, MENU_OVERVIEW, 4, R.string.azu_comic_overview)
            bookTarget()?.let { (kind, target) ->
                menu.add(0, MENU_SET_COVER, 5, R.string.azu_comic_set_cover)
                if (AzuBookCovers.hasCustom(this@ComicReaderActivity, kind, target)) menu.add(0, MENU_RESET_COVER, 6, R.string.azu_comic_reset_cover)
            }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_VOLUME_KEYS -> {
                        volumeKeys = !volumeKeys
                        prefs.edit().putBoolean("volume_keys", volumeKeys).apply()
                    }

                    MENU_KEEP_SCREEN_ON -> {
                        keepScreenOn = !keepScreenOn
                        prefs.edit().putBoolean("keep_screen_on", keepScreenOn).apply()
                        applyKeepScreenOn()
                    }

                    MENU_PREV_BOOK -> prevBook?.let { openBook(it) }
                    MENU_NEXT_BOOK -> nextBook?.let { openBook(it) }
                    MENU_OVERVIEW -> showOverview()
                    MENU_SET_COVER -> confirmSetCover(currentPage)
                    MENU_RESET_COVER -> resetCover()
                }
                true
            }
            show()
        }
    }

    // ---- azu23：頁面總覽、自訂封面 ----

    /** 頁面總覽：直放 3 欄、橫放 5 欄的縮圖，現在這頁有框，點一下跳過去。縮圖只放記憶體（Glide），不另外存檔 */
    private fun showOverview(pickCover: Boolean = false) {
        if (pages.isEmpty()) return
        val density = resources.displayMetrics.density
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val span = if (landscape) 5 else 3
        val gap = (6 * density).roundToInt()
        val cellWidth = ((resources.displayMetrics.widthPixels * 0.9f) / span).roundToInt()
        val cellHeight = (cellWidth * 1.45f).roundToInt()
        val primary = getProperPrimaryColor()
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val list = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@ComicReaderActivity, span)
            setPadding(gap, gap, gap, gap)
            clipToPadding = false
        }
        list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = pages.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val cell = FrameLayout(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellHeight)
                    setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
                    addView(ImageView(parent.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    addView(TextView(parent.context).apply {
                        setTextColor(Color.WHITE)
                        textSize = 12f
                        setShadowLayer(4f, 0f, 0f, Color.BLACK)
                        setPadding(gap, gap / 2, gap, gap / 2)
                    }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
                }
                return object : RecyclerView.ViewHolder(cell) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val cell = holder.itemView as FrameLayout
                val image = cell.getChildAt(0) as ImageView
                val label = cell.getChildAt(1) as TextView
                label.text = (position + 1).toString()
                cell.background = if (position == currentPage) {
                    android.graphics.drawable.GradientDrawable().apply { setStroke((3 * density).roundToInt(), primary) }
                } else {
                    null
                }
                Glide.with(image).load(pages[position]).override(cellWidth, cellHeight).centerCrop().into(image)
                cell.contentDescription = getString(R.string.azu_page_number, position + 1, pages.size)
                cell.setOnClickListener {
                    if (pickCover) {
                        confirmSetCover(position) {
                            dialog?.dismiss()
                            finish()
                        }
                        return@setOnClickListener
                    }
                    dialog?.dismiss()
                    jumpToPage(position)
                }
            }
        }
        (list.layoutManager as GridLayoutManager).scrollToPositionWithOffset(currentPage, cellHeight)
        getAlertDialogBuilder()
            .setNegativeButton(org.fossify.commons.R.string.cancel) { _, _ -> if (pickCover) finish() }
            .apply {
                setCancelable(!pickCover)
                val title = getString(if (pickCover) R.string.azu_cover_pick_title else R.string.azu_comic_overview)
                setupDialogStuff(list, this, titleText = title) { dialog = it }
            }
    }

    /** 設為封面前先問一句（設錯了也能「恢復預設封面」，但還是先確認）；[onDone] 在設好之後呼叫 */
    private fun confirmSetCover(index: Int, onDone: () -> Unit = {}) {
        if (bookTarget() == null || pages.getOrNull(index) == null) return
        getAlertDialogBuilder()
            .setMessage(getString(R.string.azu_cover_confirm, index + 1))
            .setPositiveButton(R.string.azu_comic_set_cover) { _, _ -> setPageAsCover(index, onDone) }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    /** 把第 index 頁設成這本的封面（資料夾：跟主畫面「更換封面」同一份設定；壓縮檔：縮成小圖存起來） */
    private fun setPageAsCover(index: Int, onDone: () -> Unit = {}) {
        val (kind, target) = bookTarget() ?: return
        val page = pages.getOrNull(index) ?: return
        val appContext = applicationContext
        ensureBackgroundThread {
            val ok = try {
                AzuBookCovers.setCustom(appContext, kind, target, page)
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                toast(if (ok) R.string.azu_comic_cover_set else R.string.azu_comic_cover_failed)
                if (ok) onDone()
            }
        }
    }

    /** azu23：長按頁面的選單（學 Mihon 的操作）：設為封面、分享這頁、儲存這頁（只有壓縮檔的書，資料夾的頁面本來就是照片） */
    private fun showPageActions(index: Int) {
        val page = pages.getOrNull(index) ?: return
        val actions = ArrayList<Pair<String, () -> Unit>>()
        if (bookTarget() != null) actions.add(getString(R.string.azu_comic_set_cover) to { confirmSetCover(index) })
        actions.add(getString(R.string.azu_page_share) to { shareMediumPath(page.path) })
        if (archivePath != null || sourceUri != null) actions.add(getString(R.string.azu_page_save) to { savePage(index) })
        getAlertDialogBuilder()
            .setTitle(getString(R.string.azu_page_actions_title, index + 1))
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    private fun savePage(index: Int) {
        val page = pages.getOrNull(index) ?: return
        val appContext = applicationContext
        val title = bookTitle
        val total = pages.size
        ensureBackgroundThread {
            val where = AzuPageActions.savePage(appContext, page, title, index, total)
            runOnUiThread { toast(if (where != null) getString(R.string.azu_page_saved, where) else getString(R.string.azu_page_save_failed)) }
        }
    }

    private fun resetCover() {
        val (kind, target) = bookTarget() ?: return
        val appContext = applicationContext
        ensureBackgroundThread {
            AzuBookCovers.clearCustom(appContext, kind, target)
            runOnUiThread { toast(R.string.azu_comic_cover_reset) }
        }
    }

    /**
     * azu27-test1（平板走查）：進來之後第一次按翻頁鍵（← →、PageUp／PageDown、空白鍵）不會翻，第二次才翻。
     * 畫面還在「觸控模式」、又沒有任何元件拿著焦點時，系統會把第一個方向鍵拿去「離開觸控模式、找一個元件給焦點」，
     * 這一下根本不會送到 [dispatchKeyEvent]。讓最外層自己先拿著焦點（觸控模式下也拿得到、而且排在裡面的元件前面），
     * 系統就不會吃掉那一下。焦點框不畫（整個畫面會蓋一層淡色）。
     */
    private fun holdKeyFocus() {
        val root = binding.root
        root.isFocusableInTouchMode = true
        if (root is ViewGroup) root.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) root.defaultFocusHighlightEnabled = false
        if (currentFocus == null) root.requestFocus()
    }

    /** 對話框、選單關掉回來時焦點可能沒人拿：補回來，不然下一次按鍵又會被系統吃掉 */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) holdKeyFocus()
    }

    /** 音量鍵翻頁（有打開才攔；沒打開就照常調音量）。下 = 往後，上 = 往前。 */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (volumeKeys && pages.isNotEmpty() && (code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP)) {
            if (event.action == KeyEvent.ACTION_DOWN) turnPage(forward = code == KeyEvent.KEYCODE_VOLUME_DOWN)
            return true
        }
        // 點子 12/25 B4：鍵盤、藍牙翻頁器（← →、PageUp／PageDown、空白鍵），左右照「右翻左」設定
        val forward = if (pages.isNotEmpty()) AzuPageKeys.direction(code, event.isShiftPressed, rightToLeft) else null
        if (forward != null) {
            if (event.action == KeyEvent.ACTION_DOWN) turnPage(forward)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * 背景找同一層資料夾裡的上一本／下一本：照名稱自然排序，往前後找第一個裡面有圖片的資料夾。
     * 隱藏的（名稱開頭是點、裡面有 .nomedia）和「排除的資料夾」不算，除非相簿現在有開「顯示隱藏的項目」。
     */
    private fun findSiblingBooks() {
        val archive = archivePath
        if (archive != null) {
            // 壓縮檔：上一本／下一本是同一個資料夾裡的其他漫畫壓縮檔
            Thread {
                try {
                    val current = File(archive)
                    val siblings = current.parentFile
                        ?.listFiles { file -> AzuBookArchive.isArchive(file) }
                        ?.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
                        ?: return@Thread
                    val index = siblings.indexOfFirst { it.name == current.name }
                    if (index < 0) return@Thread
                    runOnUiThread {
                        if (isDestroyed) return@runOnUiThread
                        nextBook = siblings.getOrNull(index + 1)?.path
                        prevBook = siblings.getOrNull(index - 1)?.path
                        updateNextBook()
                    }
                } catch (ignored: Exception) {
                }
            }.start()
            return
        }
        if (bookKey != folder) return // 從別的 App 開、對不回路徑的壓縮檔：不知道旁邊有什麼
        val current = File(folder)
        val showHidden = config.shouldShowHidden
        val excluded = config.excludedFolders.toList()
        Thread {
            try {
                val siblings = current.parentFile
                    ?.listFiles { file -> file.isDirectory && (showHidden || !file.name.startsWith('.')) }
                    ?.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
                    ?: return@Thread
                val index = siblings.indexOfFirst { it.name == current.name }
                if (index < 0) return@Thread

                fun isBook(dir: File): Boolean {
                    if (!showHidden && File(dir, ".nomedia").exists()) return false
                    if (excluded.any { dir.path == it || dir.path.startsWith("$it/") }) return false
                    return dir.listFiles()?.any { isPage(it) } == true
                }

                val next = (index + 1..siblings.lastIndex).asSequence().take(MAX_SIBLINGS_CHECKED)
                    .map { siblings[it] }.firstOrNull { isBook(it) }
                val prev = (index - 1 downTo 0).asSequence().take(MAX_SIBLINGS_CHECKED)
                    .map { siblings[it] }.firstOrNull { isBook(it) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    nextBook = next?.path
                    prevBook = prev?.path
                    updateNextBook()
                }
            } catch (ignored: Exception) {
            }
        }.start()
    }

    /** 翻到底還想往後翻：有下一本就顯示「下一本」，沒有就說已經是最後一頁 */
    private fun onEndReached(showToast: Boolean) {
        if (nextBook != null) {
            endReached = true
            updateNextBook()
        } else if (showToast) {
            val now = System.currentTimeMillis()
            if (now - lastPageToastAt > 2500) {
                lastPageToastAt = now
                toast(R.string.azu_comic_last_page)
            }
        }
    }

    /** 「下一本」只在最後一頁出現：工具列開著時，或已經翻到底還想往後翻時 */
    private fun updateNextBook() {
        val next = nextBook
        val atEnd = currentPage == pages.lastIndex
        if (!atEnd) endReached = false
        val barsVisible = binding.comicTopBar.visibility == View.VISIBLE
        if (next != null) binding.comicNextBook.text = getString(R.string.azu_comic_next_book, bookName(next))
        binding.comicNextBook.beVisibleIf(next != null && atEnd && (barsVisible || endReached))
    }

    /** 上一本／下一本顯示的名字：資料夾名，或去掉副檔名（.zip、.cbr…）的檔名 */
    private fun bookName(path: String): String {
        val name = path.getFilenameFromPath()
        return if (archivePath != null) name.substringBeforeLast('.', name) else name
    }

    /** 換成另一本（上鎖的資料夾要先解鎖）；這一本關掉，按返回會直接回相簿 */
    private fun openBook(path: String) {
        if (archivePath != null) {
            if (!isFinishing) {
                startActivity(Intent(this, ComicReaderActivity::class.java).putExtra(EXTRA_ARCHIVE, path))
                finish()
            }
            return
        }
        handleLockedFolderOpening(path) { success ->
            if (success && !isFinishing) {
                startActivity(Intent(this, ComicReaderActivity::class.java).putExtra(EXTRA_PATH, path))
                finish()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTapHandling() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                if (pages.isEmpty()) return
                // 捲動模式一次看得到好幾頁：用手指下面那頁
                val list = binding.comicList
                val index = list.findChildViewUnder(e.x, e.y)?.let { list.getChildAdapterPosition(it) }?.takeIf { it >= 0 } ?: currentPage
                list.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                showPageActions(index)
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val width = binding.comicList.width
                if (!scrollMode && width > 0) {
                    // 翻頁模式：點左右兩側翻頁，點中間顯示／隱藏上方工具列
                    val leftSide = e.x < width / 3f
                    val rightSide = e.x > width * 2 / 3f
                    if (leftSide || rightSide) {
                        val forward = if (rightToLeft) leftSide else rightSide
                        turnPage(forward)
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
        binding.comicBottomBar.beVisibleIf(show)
        if (!show) endReached = false
        updateNextBook()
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
                pageRequest(file).into(image)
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

/** 打開系統的選檔畫面選好漫畫壓縮檔之後，或別的畫面要直接開一個壓縮檔時用 */
fun Activity.openComicArchive(uri: Uri) {
    startActivity(
        Intent(this, ComicReaderActivity::class.java)
            .setData(uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    )
}

/** 從資料夾選單或資料夾內選單打開看本模式（上鎖的資料夾要先解鎖）。 */
fun Activity.openComicReader(folder: String, pickCover: Boolean = false) {
    handleLockedFolderOpening(folder) { success ->
        if (success) {
            startActivity(
                Intent(this, ComicReaderActivity::class.java).putExtra(ComicReaderActivity.EXTRA_PATH, folder)
                    .putExtra(ComicReaderActivity.EXTRA_PICK_COVER, pickCover)
            )
        }
    }
}
