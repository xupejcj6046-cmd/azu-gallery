package org.fossify.gallery.activities

import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.RelativeLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.VIEW_TYPE_GRID
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.FileDirItem
import org.fossify.commons.views.MyGridLayoutManager
import org.fossify.gallery.R
import org.fossify.gallery.adapters.MediaAdapter
import org.fossify.gallery.asynctasks.GetMediaAsynctask
import org.fossify.gallery.databinding.ActivitySearchBinding
import org.fossify.gallery.extensions.*
import org.fossify.gallery.helpers.GridSpacingItemDecoration
import org.fossify.gallery.helpers.MediaFetcher
import org.fossify.gallery.helpers.PATH
import org.fossify.gallery.helpers.SHOW_ALL
import org.fossify.gallery.azu.VIDEO_PLAYER_AZU_APP
import org.fossify.gallery.azu.azuOpenVideoWithApp
import org.fossify.gallery.helpers.VIDEO_PLAYER_APP
import org.fossify.gallery.helpers.VIDEO_PLAYER_SYSTEM
import org.fossify.gallery.interfaces.MediaOperationsListener
import org.fossify.gallery.models.Medium
import org.fossify.gallery.models.ThumbnailItem
import java.io.File

class SearchActivity : SimpleActivity(), MediaOperationsListener {
    override var isSearchBarEnabled = true
    
    private var mLastSearchedText = ""

    private var mCurrAsyncTask: GetMediaAsynctask? = null
    // Azu 相簿：背景執行緒會讀（搜尋）、畫面執行緒會換（背景抓完），換的時候要讓搜尋馬上看到新的
    @Volatile
    private var mAllMedia = ArrayList<ThumbnailItem>()

    private val binding by viewBinding(ActivitySearchBinding::inflate)

    companion object {
        /** Azu 相簿：統計頁點某一年 → 只列那一年拍的（Int）；不是文字搜尋，檔名、資料夾名稱有那個數字的不算 */
        const val AZU_EXTRA_YEAR = "azu_search_year"
    }

    // Azu 相簿：0＝一般搜尋；不是 0＝只在這一年拍的照片裡找（打字的話再從裡面篩）
    private var azuYear = 0

    // Azu 相簿 12/30 走查第 7 項、審查（Codex 5、6，Opus 1）：要搜的那一份照片。
    // 「這張算哪一年」跟統計頁同一套（AzuMediaYear）；資料庫裡是 0 的時間補成真的，補完照「全部照片」的排序重排；
    // 每換一份清單（背景抓完）重查一次媒體庫的拍攝日期；檔案時間每張只讀一次。都在背景執行緒做
    private val azuPool = org.fossify.gallery.azu.AzuSearchPool(
        dateTakens = { MediaFetcher(applicationContext).getDateTakens() },
        fileModified = { File(it).lastModified() },
        sorting = { config.getFolderSorting(SHOW_ALL) },
        sort = { media, sorting -> MediaFetcher(applicationContext).sortMedia(media, sorting) },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        // Azu 相簿：從標籤清單點進來時，直接搜尋那個標籤，不跳鍵盤
        val azuQuery = intent.getStringExtra(org.fossify.gallery.azu.AzuTags.EXTRA_QUERY).orEmpty()
        azuYear = intent.getIntExtra(AZU_EXTRA_YEAR, 0)
        if (azuQuery.isNotEmpty() || azuYear > 0) {
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        setupOptionsMenu()
        if (azuQuery.isNotEmpty()) {
            binding.searchMenu.binding.topToolbarSearch.setText(azuQuery)
            binding.searchMenu.binding.topToolbarSearch.setSelection(azuQuery.length)
        }
        setupEdgeToEdge(
            padTopSystem = listOf(binding.searchMenu),
            padBottomImeAndSystem = listOf(binding.searchGrid)
        )
        binding.searchEmptyTextPlaceholder.setTextColor(getProperTextColor())
        getAllMedia()
        binding.searchFastscroller.updateColors(getProperPrimaryColor())
    }

    override fun onResume() {
        super.onResume()
        updateMenuColors()
    }

    override fun onDestroy() {
        super.onDestroy()
        mCurrAsyncTask?.stopFetching()
    }

    private fun setupOptionsMenu() {
        binding.searchMenu.requireToolbar().inflateMenu(R.menu.menu_search)
        binding.searchMenu.toggleHideOnScroll(true)
        binding.searchMenu.setupMenu()
        binding.searchMenu.toggleForceArrowBackIcon(true)
        binding.searchMenu.focusView()
        binding.searchMenu.updateHintText(
            if (azuYear > 0) getString(R.string.azu_search_in_year, azuYear) else getString(org.fossify.commons.R.string.search_files)
        )

        binding.searchMenu.onNavigateBackClickListener = {
            if (binding.searchMenu.getCurrentQuery().isEmpty()) {
                finish()
            } else {
                binding.searchMenu.closeSearch()
            }
        }

        binding.searchMenu.onSearchTextChangedListener = { text ->
            mLastSearchedText = text
            textChanged(text)
        }

        binding.searchMenu.requireToolbar().setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.toggle_filename -> toggleFilenameVisibility()
                else -> return@setOnMenuItemClickListener false
            }
            return@setOnMenuItemClickListener true
        }
    }

    private fun updateMenuColors() {
        binding.searchMenu.updateColors()
    }

    // Azu 相簿：打字很快時，比較早、比較慢的那次搜尋可能最後才跑完，把新的結果蓋掉；只留最後一次的
    private val azuSearchSeq = java.util.concurrent.atomic.AtomicInteger()

    private fun textChanged(text: String) {
        val seq = azuSearchSeq.incrementAndGet()
        ensureBackgroundThread {
            try {
                val azuT0 = android.os.SystemClock.elapsedRealtime()
                // Azu 相簿：多個關鍵字、資料夾名稱、日期、類型都可以搜（AzuSearch）
                val query = org.fossify.gallery.azu.AzuSearch.parse(applicationContext, text)
                // 從統計頁點年份進來：先只留那一年拍的，打的字再從裡面找（年份照補好的拍攝時間，打字時不讀檔案）
                val pool = azuPool.media(mAllMedia, azuYear)
                // 排序：檔名開頭的最前面，再來是圖上的字佔比較多的（AzuSearch.rank）
                val filtered = ArrayList(
                    org.fossify.gallery.azu.AzuSearch.rank(
                        query,
                        pool.filter { org.fossify.gallery.azu.AzuSearch.matches(query, it, includeFolder = true) },
                    )
                )
                val grouped = MediaFetcher(applicationContext).groupMedia(filtered, "")
                // Azu 相簿：每張結果是「圖上的字」還是「AI 看圖」找到的
                val sources = org.fossify.gallery.azu.AzuSearch.sourcesOf(query, filtered)
                android.util.Log.i("AzuPerf", "search text=${text.length} year=$azuYear pool=${pool.size} results=${filtered.size} ms=${android.os.SystemClock.elapsedRealtime() - azuT0}")
                runOnUiThread {
                    if (seq != azuSearchSeq.get()) return@runOnUiThread
                    if (grouped.isEmpty()) {
                        binding.searchEmptyTextPlaceholder.text = getString(R.string.azu_search_no_results)
                        binding.searchEmptyTextPlaceholder.beVisible()
                    } else {
                        binding.searchEmptyTextPlaceholder.beGone()
                    }

                    handleGridSpacing(grouped)
                    getMediaAdapter()?.updateSources(sources)
                    getMediaAdapter()?.updateMedia(grouped)
                }
            } catch (ignored: Exception) {
            }
        }
    }

    private fun setupAdapter() {
        val currAdapter = binding.searchGrid.adapter
        if (currAdapter == null) {
            // 只看某一年的：篩好之前先不顯示（不然會先閃一下全部的照片）
            MediaAdapter(this, if (azuYear > 0) ArrayList() else mAllMedia, this, false, false, "", binding.searchGrid) {
                if (it is Medium) {
                    itemClicked(it.path)
                }
            }.apply {
                binding.searchGrid.adapter = this
            }
            setupLayoutManager()
            handleGridSpacing(mAllMedia)
            // Azu 相簿：清單載入前就已經有搜尋字（帶著標籤打開）的話，載入後套用一次
            if (mLastSearchedText.isNotEmpty() || azuYear > 0) textChanged(mLastSearchedText)
        } else if (mLastSearchedText.isEmpty() && azuYear == 0) {
            (currAdapter as MediaAdapter).updateSources(emptyMap())
            (currAdapter as MediaAdapter).updateMedia(mAllMedia)
            handleGridSpacing(mAllMedia)
        } else {
            textChanged(mLastSearchedText)
        }

        setupScrollDirection()
    }

    private fun handleGridSpacing(media: ArrayList<ThumbnailItem>) {
        val viewType = config.getFolderViewType(SHOW_ALL)
        if (viewType == VIEW_TYPE_GRID) {
            if (binding.searchGrid.itemDecorationCount > 0) {
                binding.searchGrid.removeItemDecorationAt(0)
            }

            val spanCount = config.mediaColumnCnt
            val spacing = config.thumbnailSpacing
            val decoration = GridSpacingItemDecoration(spanCount, spacing, config.scrollHorizontally, config.fileRoundedCorners, media, true)
            binding.searchGrid.addItemDecoration(decoration)
        }
    }

    private fun getMediaAdapter() = binding.searchGrid.adapter as? MediaAdapter

    private fun toggleFilenameVisibility() {
        config.displayFileNames = !config.displayFileNames
        getMediaAdapter()?.updateDisplayFilenames(config.displayFileNames)
    }

    private fun itemClicked(path: String) {
        if (!path.isVideoFast()) {
            openInViewPager(path)
            return
        }

        when (config.videoPlayerType) {
            VIDEO_PLAYER_SYSTEM -> openPath(path = path, forceChooser = false)
            VIDEO_PLAYER_AZU_APP -> azuOpenVideoWithApp(path) // Azu 相簿：指定的影片 App
            VIDEO_PLAYER_APP -> if (config.gestureVideoPlayer) launchGesturePlayer(path) else openInViewPager(path)
            else -> openInViewPager(path) // unreachable by design
        }
    }

    private fun openInViewPager(path: String) {
        Intent(this, ViewPagerActivity::class.java).apply {
            putExtra(PATH, path)
            putExtra(SHOW_ALL, false)
            startActivity(this)
        }
    }

    private fun setupLayoutManager() {
        val viewType = config.getFolderViewType(SHOW_ALL)
        if (viewType == VIEW_TYPE_GRID) {
            setupGridLayoutManager()
        } else {
            setupListLayoutManager()
        }
    }

    private fun setupGridLayoutManager() {
        val layoutManager = binding.searchGrid.layoutManager as MyGridLayoutManager
        if (config.scrollHorizontally) {
            layoutManager.orientation = RecyclerView.HORIZONTAL
            binding.searchGrid.layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        } else {
            layoutManager.orientation = RecyclerView.VERTICAL
            binding.searchGrid.layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        layoutManager.spanCount = config.mediaColumnCnt
        val adapter = getMediaAdapter()
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                return if (adapter?.isASectionTitle(position) == true) {
                    layoutManager.spanCount
                } else {
                    1
                }
            }
        }
    }

    private fun setupListLayoutManager() {
        val layoutManager = binding.searchGrid.layoutManager as MyGridLayoutManager
        layoutManager.spanCount = 1
        layoutManager.orientation = RecyclerView.VERTICAL
    }

    private fun setupScrollDirection() {
        val viewType = config.getFolderViewType(SHOW_ALL)
        val scrollHorizontally = config.scrollHorizontally && viewType == VIEW_TYPE_GRID
        binding.searchFastscroller.setScrollVertically(!scrollHorizontally)
    }

    private fun getAllMedia() {
        getCachedMedia("") {
            if (it.isNotEmpty()) {
                mAllMedia = it.clone() as ArrayList<ThumbnailItem>
            }
            runOnUiThread {
                setupAdapter()
            }
            startAsyncTask(false)
        }
    }

    private fun startAsyncTask(updateItems: Boolean) {
        mCurrAsyncTask?.stopFetching()
        mCurrAsyncTask = GetMediaAsynctask(applicationContext, "", showAll = true) {
            mAllMedia = it.clone() as ArrayList<ThumbnailItem>
            // Azu 相簿 12/30 審查（Codex 6）：畫面上是篩過的（年份、打了字）也要用新清單重篩，不然停在舊清單的結果
            if (org.fossify.gallery.azu.AzuSearchPool.refilterAfterFetch(updateItems, azuYear, mLastSearchedText)) {
                textChanged(mLastSearchedText)
            }
        }

        mCurrAsyncTask!!.execute()
    }

    override fun refreshItems() {
        // 刪除、編輯之後：檔案時間重讀
        azuPool.forget()
        startAsyncTask(true)
    }

    override fun tryDeleteFiles(fileDirItems: ArrayList<FileDirItem>, skipRecycleBin: Boolean) {
        val filtered = fileDirItems.filter { File(it.path).isFile && it.path.isMediaFile() } as ArrayList
        if (filtered.isEmpty()) {
            return
        }

        if (config.useRecycleBin && !skipRecycleBin && !filtered.first().path.startsWith(recycleBinPath)) {
            val movingItems = resources.getQuantityString(org.fossify.commons.R.plurals.moving_items_into_bin, filtered.size, filtered.size)
            toast(movingItems)

            // azu27 第五輪（Codex 第 5 項，Claude 第 1 項）：丟回收桶、刪原檔、結算一次做完；只拿掉原檔確定刪掉的，留在原處的放回畫面
            azuTrashPaths(filtered.map { it.path }) { gone, kept ->
                azuAfterDeleted(gone, kept)
            }
        } else {
            val deletingItems = resources.getQuantityString(org.fossify.commons.R.plurals.deleting_items, filtered.size, filtered.size)
            toast(deletingItems)
            deleteFilteredFiles(filtered)
        }
    }

    private fun deleteFilteredFiles(filtered: ArrayList<FileDirItem>) {
        deleteFiles(filtered) {
            // azu27 第五輪（Codex 第 18 項）：逐張看檔案還在不在，只拿掉真的刪掉的
            ensureBackgroundThread {
                val gone = filtered.map { it.path }.filter { p -> !getDoesFilePathExist(p) }
                val useRecycleBin = config.useRecycleBin
                gone.forEach { p ->
                    if (p.startsWith(recycleBinPath) || !useRecycleBin) {
                        deleteDBPath(p)
                    }
                }
                // 真的刪掉了的照片，App 日期表那筆一起清（刪不掉、按取消的不清）
                azuForgetAppDatesOfGone(gone)
                val goneSet = gone.toHashSet()
                val kept = filtered.map { it.path }.filter { it !in goneSet }
                runOnUiThread {
                    if (kept.isNotEmpty()) toast(org.fossify.commons.R.string.unknown_error_occurred)
                    azuAfterDeleted(gone, kept)
                }
            }
        }
    }

    /** 刪除結算完（主執行緒）：真的不在了的從清單拿掉；有留在原處的重新整理放回畫面 */
    private fun azuAfterDeleted(gone: List<String>, kept: List<String>) {
        if (isDestroyed) return
        if (gone.isNotEmpty()) {
            val goneSet = gone.toHashSet()
            mAllMedia.removeAll { (it as? Medium)?.path in goneSet }
        }
        if (kept.isNotEmpty() || gone.isEmpty()) refreshItems()
    }

    override fun selectedPaths(paths: ArrayList<String>) {}

    override fun updateMediaGridDecoration(media: ArrayList<ThumbnailItem>) {}
}
