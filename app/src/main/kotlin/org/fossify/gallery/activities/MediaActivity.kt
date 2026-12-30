package org.fossify.gallery.activities

import org.fossify.gallery.azu.openComicReader
import android.app.WallpaperManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.view.ViewGroup
import android.widget.RelativeLayout
import androidx.core.net.toUri
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.SimpleTarget
import com.bumptech.glide.request.transition.Transition
import org.fossify.commons.dialogs.CreateNewFolderDialog
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.appLockManager
import org.fossify.commons.extensions.areSystemAnimationsEnabled
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.deleteFiles
import org.fossify.commons.extensions.getDoesFilePathExist
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getIsPathDirectory
import org.fossify.commons.extensions.getLatestMediaByDateId
import org.fossify.commons.extensions.getLatestMediaId
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getTimeFormat
import org.fossify.commons.extensions.handleHiddenFolderPasswordProtection
import org.fossify.commons.extensions.handleLockedFolderOpening
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.isExternalStorageManager
import org.fossify.commons.extensions.isGone
import org.fossify.commons.extensions.isMediaFile
import org.fossify.commons.extensions.isVideoFast
import org.fossify.commons.extensions.isVisible
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.FAVORITES
import org.fossify.commons.helpers.IS_FROM_GALLERY
import org.fossify.commons.helpers.REQUEST_EDIT_IMAGE
import org.fossify.commons.helpers.SORT_BY_RANDOM
import org.fossify.commons.helpers.VIEW_TYPE_GRID
import org.fossify.commons.helpers.VIEW_TYPE_LIST
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isRPlus
import org.fossify.commons.models.FileDirItem
import org.fossify.commons.models.RadioItem
import org.fossify.commons.views.MyGridLayoutManager
import org.fossify.commons.views.MyRecyclerView
import org.fossify.gallery.R
import org.fossify.gallery.azu.AzuPinchColumns
import org.fossify.gallery.azu.VIDEO_PLAYER_AZU_APP
import org.fossify.gallery.azu.azuOpenVideoWithApp
import org.fossify.gallery.adapters.MediaAdapter
import org.fossify.gallery.asynctasks.GetMediaAsynctask
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.databinding.ActivityMediaBinding
import org.fossify.gallery.dialogs.ChangeGroupingDialog
import org.fossify.gallery.dialogs.ChangeSortingDialog
import org.fossify.gallery.dialogs.ChangeViewTypeDialog
import org.fossify.gallery.dialogs.FilterMediaDialog
import org.fossify.gallery.dialogs.GrantAllFilesDialog
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.deleteDBPath
import org.fossify.gallery.extensions.directoryDB
import org.fossify.gallery.extensions.emptyAndDisableTheRecycleBin
import org.fossify.gallery.extensions.emptyTheRecycleBin
import org.fossify.gallery.extensions.favoritesDB
import org.fossify.gallery.extensions.getCachedMedia
import org.fossify.gallery.extensions.getHumanizedFilename
import org.fossify.gallery.extensions.isDownloadsFolder
import org.fossify.gallery.extensions.launchAbout
import org.fossify.gallery.extensions.launchCamera
import org.fossify.gallery.extensions.launchSettings
import org.fossify.gallery.extensions.launchGesturePlayer
import org.fossify.gallery.extensions.mediaDB
import org.fossify.gallery.extensions.azuTrashPaths
import org.fossify.gallery.extensions.azuForgetAppDatesOfGone
import org.fossify.gallery.extensions.openPath
import org.fossify.gallery.extensions.openRecycleBin
import org.fossify.gallery.extensions.azuRestoreRecycleBinPaths
import org.fossify.gallery.extensions.showRecycleBinEmptyingDialog
import org.fossify.gallery.extensions.showRestoreConfirmationDialog
import org.fossify.gallery.extensions.tryDeleteFileDirItem
import org.fossify.gallery.extensions.updateWidgets
import org.fossify.gallery.helpers.DIRECTORY
import org.fossify.gallery.helpers.getDefaultFileFilter
import org.fossify.gallery.helpers.GET_ANY_INTENT
import org.fossify.gallery.helpers.GET_IMAGE_INTENT
import org.fossify.gallery.helpers.GET_VIDEO_INTENT
import org.fossify.gallery.helpers.GridSpacingItemDecoration
import org.fossify.gallery.helpers.IS_IN_RECYCLE_BIN
import org.fossify.gallery.helpers.MAX_COLUMN_COUNT
import org.fossify.gallery.helpers.MediaFetcher
import org.fossify.gallery.helpers.PATH
import org.fossify.gallery.helpers.PICKED_PATHS
import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.helpers.SET_WALLPAPER_INTENT
import org.fossify.gallery.helpers.SHOW_ALL
import org.fossify.gallery.helpers.SHOW_FAVORITES
import org.fossify.gallery.helpers.SHOW_RECYCLE_BIN
import org.fossify.gallery.helpers.SHOW_TEMP_HIDDEN_DURATION
import org.fossify.gallery.helpers.SKIP_AUTHENTICATION
import org.fossify.gallery.helpers.SLIDESHOW_START_ON_ENTER
import org.fossify.gallery.helpers.VIDEO_PLAYER_APP
import org.fossify.gallery.helpers.VIDEO_PLAYER_SYSTEM
import org.fossify.gallery.interfaces.MediaOperationsListener
import org.fossify.gallery.models.Medium
import org.fossify.gallery.models.ThumbnailItem
import org.fossify.gallery.models.ThumbnailSection
import java.io.File
import java.io.IOException

class MediaActivity : SimpleActivity(), MediaOperationsListener {
    override var isSearchBarEnabled = true
    
    private val LAST_MEDIA_CHECK_PERIOD = 3000L

    private var mPath = ""
    private var mIsGetImageIntent = false
    private var mIsGetVideoIntent = false
    private var mIsGetAnyIntent = false
    private var mIsGettingMedia = false
    private var mAllowPickingMultiple = false
    private var mShowAll = false
    private var mLoadedInitialPhotos = false
    private var mShowLoadingIndicator = true
    private var mWasFullscreenViewOpen = false
    private var mLastSearchedText = ""
    private var mLatestMediaId = 0L
    private var mLatestMediaDateId = 0L
    private var mLastMediaHandler = Handler()
    private var mTempShowHiddenHandler = Handler()
    private var mCurrAsyncTask: GetMediaAsynctask? = null
    private var mZoomListener: MyRecyclerView.MyZoomListener? = null
    private var azuPinch: AzuPinchColumns? = null // Azu 相簿
    private var azuPendingViewed: String? = null // Azu 相簿：返回時要捲過去的那一張
    private var azuFavoritesOnly = false // Azu 相簿：只看這個資料夾裡加到最愛的（離開資料夾就恢復）

    private var mStoredAnimateGifs = true
    private var mStoredCropThumbnails = true
    private var mStoredScrollHorizontally = true
    private var mStoredShowFileTypes = true
    private var mStoredRoundedCorners = false
    private var mStoredMarkFavoriteItems = true
    private var mStoredTextColor = 0
    private var mStoredPrimaryColor = 0
    private var mStoredThumbnailSpacing = 0

    private val binding by viewBinding(ActivityMediaBinding::inflate)

    companion object {
        var mMedia = ArrayList<ThumbnailItem>()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        intent.apply {
            mIsGetImageIntent = getBooleanExtra(GET_IMAGE_INTENT, false)
            mIsGetVideoIntent = getBooleanExtra(GET_VIDEO_INTENT, false)
            mIsGetAnyIntent = getBooleanExtra(GET_ANY_INTENT, false)
            mAllowPickingMultiple = getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        }

        binding.mediaRefreshLayout.setOnRefreshListener { getMedia() }
        try {
            mPath = intent.getStringExtra(DIRECTORY) ?: ""
        } catch (e: Exception) {
            showErrorToast(e)
            finish()
            return
        }

        setupOptionsMenu()
        refreshMenuItems()
        storeStateVariables()
        setupEdgeToEdge(
            padTopSystem = listOf(binding.mediaMenu),
            padBottomImeAndSystem = listOf(binding.mediaGrid)
        )

        if (mShowAll) {
            registerFileUpdateListener()
        }

        binding.mediaEmptyTextPlaceholder2.setOnClickListener {
            showFilterMediaDialog()
        }

        updateWidgets()
    }

    override fun onStart() {
        super.onStart()
        mTempShowHiddenHandler.removeCallbacksAndMessages(null)
    }

    override fun onResume() {
        super.onResume()
        updateMenuColors()
        org.fossify.gallery.azu.AzuOcr.startIndexing(this) // Azu 相簿：在資料夾裡切回 App 時，停下來的讀字接著讀（有打開才會動）
        azuLoadComicsStrip() // azu23
        // Azu 相簿：「顯示全部」模式的照片牆就是主畫面，在這裡跳出更新說明、查新版
        if (mPath.isEmpty() && config.showAll && !mIsGetImageIntent && !mIsGetVideoIntent && !mIsGetAnyIntent) {
            binding.root.post { org.fossify.gallery.azu.AzuUpdates.onMainScreenResumed(this) }
        }
        if (mStoredAnimateGifs != config.animateGifs) {
            getMediaAdapter()?.updateAnimateGifs(config.animateGifs)
        }

        if (mStoredCropThumbnails != config.cropThumbnails) {
            getMediaAdapter()?.updateCropThumbnails(config.cropThumbnails)
        }

        if (mStoredScrollHorizontally != config.scrollHorizontally) {
            mLoadedInitialPhotos = false
            binding.mediaGrid.adapter = null
            getMedia()
        }

        if (mStoredShowFileTypes != config.showThumbnailFileTypes) {
            getMediaAdapter()?.updateShowFileTypes(config.showThumbnailFileTypes)
        }

        if (mStoredTextColor != getProperTextColor()) {
            getMediaAdapter()?.updateTextColor(getProperTextColor())
        }

        val primaryColor = getProperPrimaryColor()
        if (mStoredPrimaryColor != primaryColor) {
            getMediaAdapter()?.updatePrimaryColor()
        }

        if (
            mStoredThumbnailSpacing != config.thumbnailSpacing
            || mStoredRoundedCorners != config.fileRoundedCorners
            || mStoredMarkFavoriteItems != config.markFavoriteItems
        ) {
            binding.mediaGrid.adapter = null
            setupAdapter()
        }

        refreshMenuItems()

        binding.mediaFastscroller.updateColors(primaryColor)
        binding.mediaRefreshLayout.isEnabled = config.enablePullToRefresh
        getMediaAdapter()?.apply {
            dateFormat = config.dateFormat
            timeFormat = getTimeFormat()
        }

        binding.loadingIndicator.setIndicatorColor(getProperPrimaryColor())
        binding.mediaEmptyTextPlaceholder.setTextColor(getProperTextColor())
        binding.mediaEmptyTextPlaceholder2.setTextColor(getProperPrimaryColor())
        binding.mediaEmptyTextPlaceholder2.bringToFront()

        azuScrollToLastViewed() // Azu 相簿

        // do not refresh Random sorted files after opening a fullscreen image and going Back
        val isRandomSorting = config.getFolderSorting(mPath) and SORT_BY_RANDOM != 0
        if (mMedia.isEmpty() || !isRandomSorting || (isRandomSorting && !mWasFullscreenViewOpen)) {
            if (shouldSkipAuthentication()) {
                tryLoadGallery()
            } else {
                handleLockedFolderOpening(mPath) { success ->
                    if (success) {
                        tryLoadGallery()
                    } else {
                        finish()
                    }
                }
            }
        } else {
            // Azu 相簿：隨機排序不重新讀清單，但在看圖頁覆蓋編輯過的照片要換上新縮圖
            getMediaAdapter()?.azuRedrawIfKeysChanged()
        }
    }

    override fun onPause() {
        super.onPause()
        mIsGettingMedia = false
        binding.mediaRefreshLayout.isRefreshing = false
        storeStateVariables()
        mLastMediaHandler.removeCallbacksAndMessages(null)

        if (!mMedia.isEmpty()) {
            mCurrAsyncTask?.stopFetching()
        }
    }

    override fun onStop() {
        super.onStop()

        if (config.temporarilyShowHidden || config.tempSkipDeleteConfirmation) {
            mTempShowHiddenHandler.postDelayed({
                config.temporarilyShowHidden = false
                config.tempSkipDeleteConfirmation = false
                config.tempSkipRecycleBin = false
            }, SHOW_TEMP_HIDDEN_DURATION)
        } else {
            mTempShowHiddenHandler.removeCallbacksAndMessages(null)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (config.showAll && !isChangingConfigurations) {
            config.temporarilyShowHidden = false
            config.tempSkipDeleteConfirmation = false
            config.tempSkipRecycleBin = false
            unregisterFileUpdateListener()
            GalleryDatabase.destroyInstance()
        }

        mTempShowHiddenHandler.removeCallbacksAndMessages(null)
    }

    override fun onBackPressedCompat(): Boolean {
        return if (binding.mediaMenu.isSearchOpen) {
            binding.mediaMenu.closeSearch()
            true
        } else {
            if (config.showAll) {
                appLockManager.lock()
            }

            false
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        if (requestCode == REQUEST_EDIT_IMAGE) {
            if (resultCode == RESULT_OK && resultData != null) {
                mMedia.clear()
                refreshItems()
            }
        }
        super.onActivityResult(requestCode, resultCode, resultData)
    }

    private fun refreshMenuItems() {
        val isDefaultFolder = !config.defaultFolder.isEmpty()
                && File(config.defaultFolder).compareTo(File(mPath)) == 0

        binding.mediaMenu.requireToolbar().menu.apply {
            // azu24：「最近編輯」固定照編輯時間排、不分組，排序和分組選了都不會變，不給這兩個鈕
            val azuCanSort = org.fossify.gallery.azu.AzuSortGrouping.canSort(mPath)
            findItem(R.id.group).isVisible = !config.scrollHorizontally && azuCanSort
            findItem(R.id.sort).isVisible = azuCanSort

            findItem(R.id.empty_recycle_bin).isVisible = mPath == RECYCLE_BIN
            findItem(R.id.empty_disable_recycle_bin).isVisible = mPath == RECYCLE_BIN
            findItem(R.id.restore_all_files).isVisible = mPath == RECYCLE_BIN

            findItem(R.id.folder_view).isVisible = mShowAll
            findItem(R.id.open_camera).isVisible = mShowAll
            findItem(R.id.about).isVisible = mShowAll
            findItem(R.id.create_new_folder).isVisible =
                !mShowAll && mPath != RECYCLE_BIN && mPath != FAVORITES && !org.fossify.gallery.azu.AzuVirtualFolders.isVirtual(mPath)
            findItem(R.id.open_recycle_bin).isVisible = config.useRecycleBin && mPath != RECYCLE_BIN
            findItem(R.id.azu_tags).isVisible = mShowAll // Azu 相簿
            findItem(R.id.azu_favorites_only).apply { // Azu 相簿
                isVisible = mPath != RECYCLE_BIN && mPath != FAVORITES
                isChecked = azuFavoritesOnly
            }

            findItem(R.id.temporarily_show_hidden).isVisible = !config.shouldShowHidden
            findItem(R.id.stop_showing_hidden).isVisible =
                (!isRPlus() || isExternalStorageManager()) && config.temporarilyShowHidden

            findItem(R.id.set_as_default_folder).isVisible = !isDefaultFolder
            findItem(R.id.unset_as_default_folder).isVisible = isDefaultFolder

            val viewType = config.getFolderViewType(if (mShowAll) SHOW_ALL else mPath)
            findItem(R.id.column_count).isVisible = viewType == VIEW_TYPE_GRID
            findItem(R.id.toggle_filename).isVisible = viewType == VIEW_TYPE_GRID
        }
    }

    private fun setupOptionsMenu() {
        binding.mediaMenu.requireToolbar().inflateMenu(R.menu.menu_media)
        binding.mediaMenu.toggleHideOnScroll(!config.scrollHorizontally)
        binding.mediaMenu.setupMenu()

        binding.mediaMenu.onSearchTextChangedListener = { text ->
            mLastSearchedText = text
            searchQueryChanged(text)
            binding.mediaRefreshLayout.isEnabled = text.isEmpty() && config.enablePullToRefresh
        }

        binding.mediaMenu.requireToolbar().setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.sort -> showSortingDialog()
                R.id.filter -> showFilterMediaDialog()
                R.id.empty_recycle_bin -> emptyRecycleBin()
                R.id.empty_disable_recycle_bin -> emptyAndDisableRecycleBin()
                R.id.restore_all_files -> restoreAllFiles()
                R.id.toggle_filename -> toggleFilenameVisibility()
                R.id.open_camera -> launchCamera()
                R.id.folder_view -> switchToFolderView()
                R.id.change_view_type -> changeViewType()
                R.id.group -> showGroupByDialog()
                R.id.create_new_folder -> createNewFolder()
                R.id.open_recycle_bin -> openRecycleBin()
                R.id.azu_read_as_book -> openComicReader(mPath) // Azu 相簿
                R.id.azu_favorites_only -> azuToggleFavoritesOnly(menuItem) // Azu 相簿
                R.id.azu_tags -> org.fossify.gallery.azu.AzuTags.showBrowseDialog(this) // Azu 相簿
                R.id.temporarily_show_hidden -> tryToggleTemporarilyShowHidden()
                R.id.stop_showing_hidden -> tryToggleTemporarilyShowHidden()
                R.id.column_count -> changeColumnCount()
                R.id.set_as_default_folder -> setAsDefaultFolder()
                R.id.unset_as_default_folder -> unsetAsDefaultFolder()
                R.id.slideshow -> startSlideshow()
                R.id.settings -> launchSettings()
                R.id.about -> launchAbout()
                else -> return@setOnMenuItemClickListener false
            }
            return@setOnMenuItemClickListener true
        }
    }

    private fun startSlideshow() {
        if (mMedia.isNotEmpty()) {
            hideKeyboard()
            Intent(this, ViewPagerActivity::class.java).apply {
                val item = mMedia.firstOrNull { it is Medium } as? Medium ?: return
                putExtra(SKIP_AUTHENTICATION, shouldSkipAuthentication())
                putExtra(PATH, item.path)
                putExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA, org.fossify.commons.helpers.AzuInternalPass.issue(item.path)) // 阿梓相簿：證明是相簿自己開的
                putExtra(SHOW_ALL, mShowAll)
                putExtra(SLIDESHOW_START_ON_ENTER, true)
                startActivity(this)
            }
        }
    }

    private fun updateMenuColors() {
        binding.mediaMenu.updateColors()
    }

    private fun storeStateVariables() {
        mStoredTextColor = getProperTextColor()
        mStoredPrimaryColor = getProperPrimaryColor()
        config.apply {
            mStoredAnimateGifs = animateGifs
            mStoredCropThumbnails = cropThumbnails
            mStoredScrollHorizontally = scrollHorizontally
            mStoredShowFileTypes = showThumbnailFileTypes
            mStoredMarkFavoriteItems = markFavoriteItems
            mStoredThumbnailSpacing = thumbnailSpacing
            mStoredRoundedCorners = fileRoundedCorners
            mShowAll = showAll && mPath != RECYCLE_BIN
        }
    }

    // Azu 相簿：打字很快時，比較早、比較慢的那次搜尋可能最後才跑完，把新的結果蓋掉；只留最後一次的
    private val azuSearchSeq = java.util.concurrent.atomic.AtomicInteger()

    private fun searchQueryChanged(text: String) {
        val seq = azuSearchSeq.incrementAndGet()
        ensureBackgroundThread {
            try {
                // Azu 相簿：多個關鍵字、日期、類型都可以搜（AzuSearch）
                val query = org.fossify.gallery.azu.AzuSearch.parse(applicationContext, text)
                val favoritesOnly = azuFavoritesOnly
                // 排序：檔名開頭的最前面，再來是圖上的字佔比較多的（AzuSearch.rank）
                val filtered = ArrayList(
                    org.fossify.gallery.azu.AzuSearch.rank(
                        query,
                        mMedia.filterIsInstance<Medium>().filter {
                            (!favoritesOnly || it.isFavorite) && org.fossify.gallery.azu.AzuSearch.matches(query, it, includeFolder = false)
                        },
                    )
                )
                val grouped = MediaFetcher(applicationContext).groupMedia(
                    media = filtered, path = mPath
                )
                // Azu 相簿：每張結果是「圖上的字」還是「AI 看圖」找到的
                val sources = org.fossify.gallery.azu.AzuSearch.sourcesOf(query, filtered)
                runOnUiThread {
                    if (seq != azuSearchSeq.get()) return@runOnUiThread
                    if (grouped.isEmpty()) {
                        binding.mediaEmptyTextPlaceholder.text = getString(
                            if (favoritesOnly && text.isBlank()) R.string.azu_favorites_only_empty else R.string.azu_search_no_results
                        )
                        binding.mediaEmptyTextPlaceholder.beVisible()
                        binding.mediaFastscroller.beGone()
                    } else {
                        binding.mediaEmptyTextPlaceholder.beGone()
                        binding.mediaFastscroller.beVisible()
                    }

                    handleGridSpacing(grouped)
                    getMediaAdapter()?.updateSources(sources)
                    getMediaAdapter()?.updateMedia(grouped)
                }
            } catch (ignored: Exception) {
            }
        }
    }

    /** Azu 相簿：切換「只看最愛」。用跟搜尋同一套篩選，所以可以跟搜尋一起用。 */
    private fun azuToggleFavoritesOnly(item: android.view.MenuItem) {
        azuFavoritesOnly = !azuFavoritesOnly
        item.isChecked = azuFavoritesOnly
        toast(if (azuFavoritesOnly) R.string.azu_favorites_only_on else R.string.azu_favorites_only_off)
        searchQueryChanged(mLastSearchedText)
    }

    private fun tryLoadGallery() {
        requestMediaPermissions {
            val dirName = when (mPath) {
                FAVORITES -> getString(org.fossify.commons.R.string.favorites)
                RECYCLE_BIN -> getString(org.fossify.commons.R.string.recycle_bin)
                config.OTGPath -> getString(org.fossify.commons.R.string.usb)
                else -> org.fossify.gallery.azu.AzuVirtualFolders.name(this, mPath) ?: getHumanizedFilename(mPath)
            }

            val searchHint = if (mShowAll) {
                getString(org.fossify.commons.R.string.search_files)
            } else {
                getString(org.fossify.commons.R.string.search_in_placeholder, dirName)
            }

            binding.mediaMenu.updateHintText(searchHint)
            if (!mShowAll) {
                binding.mediaMenu.toggleForceArrowBackIcon(true)
                binding.mediaMenu.onNavigateBackClickListener = {
                    performDefaultBack()
                }
            }

            if (mShowLoadingIndicator) {
                binding.loadingIndicator.show()
                mShowLoadingIndicator = false
            }

            getMedia()
            setupLayoutManager()
        }
    }

    private fun getMediaAdapter() = binding.mediaGrid.adapter as? MediaAdapter

    private fun setupAdapter() {
        if (!mShowAll && isDirEmpty()) {
            return
        }

        val currAdapter = binding.mediaGrid.adapter
        if (currAdapter == null) {
            initZoomListener()
            MediaAdapter(
                activity = this,
                media = mMedia.clone() as ArrayList<ThumbnailItem>,
                listener = this,
                isAGetIntent = mIsGetImageIntent || mIsGetVideoIntent || mIsGetAnyIntent,
                allowMultiplePicks = mAllowPickingMultiple,
                path = mPath,
                recyclerView = binding.mediaGrid
            ) {
                if (it is Medium && !isFinishing) {
                    itemClicked(it.path)
                }
            }.apply {
                setupZoomListener(mZoomListener)
                binding.mediaGrid.adapter = this
            }

            val viewType = config.getFolderViewType(if (mShowAll) SHOW_ALL else mPath)
            if (viewType == VIEW_TYPE_LIST && areSystemAnimationsEnabled) {
                binding.mediaGrid.scheduleLayoutAnimation()
            }

            setupLayoutManager()
            handleGridSpacing()
        } else if (mLastSearchedText.isEmpty() && !azuFavoritesOnly) { // Azu 相簿：只看最愛時走下面的篩選
            (currAdapter as MediaAdapter).updateSources(emptyMap())
            (currAdapter as MediaAdapter).updateMedia(mMedia)
            handleGridSpacing()
        } else {
            searchQueryChanged(mLastSearchedText)
        }

        setupScrollDirection()
        azuScrollToLastViewed(lastChance = true) // Azu 相簿
    }

    private fun setupScrollDirection() {
        val viewType = config.getFolderViewType(if (mShowAll) SHOW_ALL else mPath)
        val scrollHorizontally = config.scrollHorizontally && viewType == VIEW_TYPE_GRID
        binding.mediaFastscroller.setScrollVertically(!scrollHorizontally)
    }

    private fun checkLastMediaChanged() {
        if (isDestroyed || config.getFolderSorting(mPath) and SORT_BY_RANDOM != 0) {
            return
        }

        mLastMediaHandler.removeCallbacksAndMessages(null)
        mLastMediaHandler.postDelayed({
            ensureBackgroundThread {
                val mediaId = getLatestMediaId()
                val mediaDateId = getLatestMediaByDateId()
                if (mLatestMediaId != mediaId || mLatestMediaDateId != mediaDateId) {
                    mLatestMediaId = mediaId
                    mLatestMediaDateId = mediaDateId
                    runOnUiThread {
                        getMedia()
                    }
                } else {
                    checkLastMediaChanged()
                }
            }
        }, LAST_MEDIA_CHECK_PERIOD)
    }

    private fun showSortingDialog() {
        ChangeSortingDialog(this, false, true, mPath) {
            mLoadedInitialPhotos = false
            binding.mediaGrid.adapter = null
            getMedia()
        }
    }

    private fun showFilterMediaDialog() {
        FilterMediaDialog(this) {
            mLoadedInitialPhotos = false
            binding.mediaRefreshLayout.isRefreshing = true
            binding.mediaGrid.adapter = null
            getMedia()
        }
    }

    // azu27 第五輪（Codex 第 16 項、Claude 第 10 項）：有刪不掉的就留在回收桶畫面、重新載入（看得到剩下哪些、可以再試），
    // 全部清掉才關掉
    private fun emptyRecycleBin() {
        showRecycleBinEmptyingDialog {
            emptyTheRecycleBin { left ->
                runOnUiThread { if (left == 0) finish() else refreshItems() }
            }
        }
    }

    private fun emptyAndDisableRecycleBin() {
        showRecycleBinEmptyingDialog {
            emptyAndDisableTheRecycleBin { left ->
                runOnUiThread { if (left == 0) finish() else refreshItems() }
            }
        }
    }

    private fun restoreAllFiles() {
        val paths = mMedia.filter { it is Medium }.map { (it as Medium).path } as ArrayList<String>
        showRestoreConfirmationDialog(paths.size) {
            // azu27 審查（Codex 第 21 項）：有沒放回去的，回收桶資料夾不能拿掉（不然主畫面看不到回收桶、剩下的救不回來）
            azuRestoreRecycleBinPaths(paths) { failed ->
                if (failed > 0) {
                    toast(getString(R.string.azu_restore_partial, failed))
                    // azu27 第五輪：留在回收桶畫面，看得到哪些沒放回去
                    refreshItems()
                } else {
                    ensureBackgroundThread {
                        directoryDB.deleteDirPath(RECYCLE_BIN)
                    }
                    finish()
                }
            }
        }
    }

    private fun toggleFilenameVisibility() {
        config.displayFileNames = !config.displayFileNames
        getMediaAdapter()?.updateDisplayFilenames(config.displayFileNames)
    }

    private fun switchToFolderView() {
        hideKeyboard()
        config.showAll = false
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun changeViewType() {
        ChangeViewTypeDialog(this, false, mPath) {
            refreshMenuItems()
            setupLayoutManager()
            binding.mediaGrid.adapter = null
            setupAdapter()
        }
    }

    private fun showGroupByDialog() {
        ChangeGroupingDialog(this, mPath) {
            mLoadedInitialPhotos = false
            binding.mediaGrid.adapter = null
            getMedia()
        }
    }

    private fun deleteDirectoryIfEmpty() {
        if (config.deleteEmptyFolders) {
            val fileDirItem = FileDirItem(mPath, mPath.getFilenameFromPath(), true)
            if (!fileDirItem.isDownloadsFolder() && fileDirItem.isDirectory) {
                ensureBackgroundThread {
                    if (fileDirItem.getProperFileCount(this, true) == 0) {
                        tryDeleteFileDirItem(fileDirItem, true, true)
                    }
                }
            }
        }
    }

    // ---- Azu 相簿 azu23：資料夾上方的漫畫封面橫列 ----
    private var azuStripLoading = false

    private fun azuLoadComicsStrip() {
        val strip = binding.azuComicsStrip
        val folder = mPath
        val isRealFolder = folder.isNotEmpty() && folder != FAVORITES && folder != RECYCLE_BIN &&
            !org.fossify.gallery.azu.AzuVirtualFolders.isVirtual(folder) && !mShowAll
        if (!isRealFolder || mIsGetImageIntent || mIsGetVideoIntent || mIsGetAnyIntent || azuStripLoading) {
            if (!isRealFolder) strip.visibility = android.view.View.GONE
            return
        }
        azuStripLoading = true
        val app = applicationContext
        ensureBackgroundThread {
            val files = org.fossify.gallery.azu.AzuComics.inFolder(app, folder)
            val recent = org.fossify.gallery.azu.AzuRecentBooks.load(app).associateBy { it.target }
            // 先用快取裡有的封面馬上顯示（還沒做的先用書本圖示），再一本一本補做封面、做完更新一次
            val cached = org.fossify.gallery.azu.AzuComics.books(app, files)
            runOnUiThread { azuShowComicsStrip(folder, cached, recent) }
            if (cached.any { it.pending }) {
                cached.filter { it.pending }.forEach {
                    if (isDestroyed || isFinishing) return@ensureBackgroundThread
                    org.fossify.gallery.azu.AzuBookCovers.autoForArchive(app, it.file)
                }
                val done = org.fossify.gallery.azu.AzuComics.books(app, files)
                runOnUiThread { azuShowComicsStrip(folder, done, recent) }
            }
            runOnUiThread { azuStripLoading = false }
        }
    }

    private fun azuShowComicsStrip(
        folder: String,
        books: List<org.fossify.gallery.azu.AzuComics.Book>,
        recent: Map<String, org.fossify.gallery.azu.AzuRecentBooks.Book>,
    ) {
        val strip = binding.azuComicsStrip
        if (isDestroyed || isFinishing || mPath != folder) return
        if (books.isEmpty()) {
            strip.visibility = android.view.View.GONE
            return
        }
        val width = (96 * resources.displayMetrics.density).toInt()
        if (strip.layoutManager == null) {
            strip.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false)
        }
        strip.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            override fun getItemCount() = books.size

            override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                val cell = org.fossify.gallery.azu.AzuComics.makeCell(parent.context, width)
                cell.root.layoutParams = androidx.recyclerview.widget.RecyclerView.LayoutParams(width + cell.root.paddingStart + cell.root.paddingEnd, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                cell.root.tag = cell
                return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(cell.root) {}
            }

            override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
                val book = books[position]
                val cell = holder.itemView.tag as org.fossify.gallery.azu.AzuComics.Cell
                cell.title.text = book.file.nameWithoutExtension
                val progress = org.fossify.gallery.azu.AzuComics.progressText(this@MediaActivity, recent, book.file)
                cell.progress.text = progress
                cell.progress.visibility = if (progress.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                org.fossify.gallery.azu.AzuComics.bindCover(cell.cover, book.cover, width)
                cell.root.contentDescription = book.file.nameWithoutExtension
                cell.root.setOnClickListener { org.fossify.gallery.azu.AzuComics.open(this@MediaActivity, book.file) }
            }
        }
        strip.visibility = android.view.View.VISIBLE
    }

    private fun getMedia() {
        if (mIsGettingMedia) {
            return
        }

        mIsGettingMedia = true
        if (mLoadedInitialPhotos) {
            startAsyncTask()
        } else {
            getCachedMedia(
                mPath,
                mIsGetVideoIntent && !mIsGetImageIntent,
                mIsGetImageIntent && !mIsGetVideoIntent
            ) {
                if (it.isEmpty()) {
                    runOnUiThread {
                        binding.mediaRefreshLayout.isRefreshing = true
                    }
                } else {
                    gotMedia(it, true)
                }
                startAsyncTask()
            }
        }

        mLoadedInitialPhotos = true
    }

    private fun startAsyncTask() {
        mCurrAsyncTask?.stopFetching()
        mCurrAsyncTask = GetMediaAsynctask(
            context = applicationContext,
            mPath = mPath,
            isPickImage = mIsGetImageIntent && !mIsGetVideoIntent,
            isPickVideo = mIsGetVideoIntent && !mIsGetImageIntent,
            showAll = mShowAll
        ) {
            ensureBackgroundThread {
                val oldMedia = mMedia.clone() as ArrayList<ThumbnailItem>
                val newMedia = it
                try {
                    gotMedia(newMedia, false)

                    // remove cached files that are no longer valid for whatever reason
                    val newPaths = newMedia.mapNotNull { it as? Medium }.map { it.path }
                    // Azu 相簿：開 App 的改名修復做完才清（暫時檔名的紀錄要先搬到新名字），等不到這次就不清
                    if (!org.fossify.gallery.azu.AzuRecoveryGate.renameRecovery.await()) return@ensureBackgroundThread
                    oldMedia
                        .mapNotNull { it as? Medium }
                        .filter { !newPaths.contains(it.path) }
                        .forEach {
                            if (mPath == FAVORITES && org.fossify.gallery.azu.AzuLock.inLockedFolder(it.path) { p -> config.isFolderProtected(p) }) {
                                // Azu 相簿：上鎖資料夾裡的最愛只是不列出來，不能因此被取消最愛
                            } else if (mPath == FAVORITES && getDoesFilePathExist(it.path)) {
                                favoritesDB.deleteFavoritePath(it.path)
                                mediaDB.updateFavorite(it.path, false)
                            } else if (org.fossify.gallery.azu.AzuVirtualFolders.isVirtual(mPath)) {
                                // Azu 相簿：只是不在最近編輯／去年今天清單裡了，照片本身還在
                            } else {
                                mediaDB.deleteMediumPath(it.path)
                            }
                        }
                } catch (e: Exception) {
                }
            }
        }

        mCurrAsyncTask!!.execute()
    }

    /**
     * Azu 相簿：回收桶沒東西可顯示時的文字。篩選有關掉某些類型（例如影片）時，回收桶裡可能還有被濾掉的檔，
     * 不能說「回收桶是空的」，要照原本寫「沒有符合篩選條件的檔案」並留著改篩選的連結。
     */
    private fun azuShowRecycleBinEmptyText() {
        val showsAllTypes = (config.filterMedia and getDefaultFileFilter()) == getDefaultFileFilter()
        if (showsAllTypes) {
            binding.mediaEmptyTextPlaceholder.setText(R.string.azu_recycle_bin_empty)
            binding.mediaEmptyTextPlaceholder2.beGone()
        } else {
            binding.mediaEmptyTextPlaceholder.setText(R.string.no_media_with_filters)
            binding.mediaEmptyTextPlaceholder2.beVisible()
        }
    }

    private fun isDirEmpty(): Boolean {
        return if (mMedia.isEmpty() && config.filterMedia > 0) {
            if (mPath != FAVORITES && mPath != RECYCLE_BIN && !org.fossify.gallery.azu.AzuVirtualFolders.isVirtual(mPath)) {
                deleteDirectoryIfEmpty()
                deleteDBDirectory()
            }

            if (org.fossify.gallery.azu.AzuVirtualFolders.isVirtual(mPath)) {
                ensureBackgroundThread {
                    directoryDB.deleteDirPath(mPath)
                }
            }

            if (mPath == FAVORITES) {
                ensureBackgroundThread {
                    directoryDB.deleteDirPath(FAVORITES)
                }
            }

            if (mPath == RECYCLE_BIN) {
                azuShowRecycleBinEmptyText()
                binding.mediaEmptyTextPlaceholder.beVisible()
            } else {
                finish()
            }

            true
        } else {
            false
        }
    }

    private fun deleteDBDirectory() {
        ensureBackgroundThread {
            try {
                directoryDB.deleteDirPath(mPath)
            } catch (ignored: Exception) {
            }
        }
    }

    private fun createNewFolder() {
        CreateNewFolderDialog(this, mPath) {
            config.tempFolderPath = it
        }
    }

    private fun tryToggleTemporarilyShowHidden() {
        if (config.temporarilyShowHidden) {
            toggleTemporarilyShowHidden(false)
        } else {
            if (isRPlus() && !isExternalStorageManager()) {
                GrantAllFilesDialog(this)
            } else {
                handleHiddenFolderPasswordProtection {
                    toggleTemporarilyShowHidden(true)
                }
            }
        }
    }

    private fun toggleTemporarilyShowHidden(show: Boolean) {
        mLoadedInitialPhotos = false
        config.temporarilyShowHidden = show
        getMedia()
        refreshMenuItems()
    }

    private fun setupLayoutManager() {
        val viewType = config.getFolderViewType(if (mShowAll) SHOW_ALL else mPath)
        if (viewType == VIEW_TYPE_GRID) {
            setupGridLayoutManager()
        } else {
            setupListLayoutManager()
        }
    }

    /** Azu 相簿 azu23：照片格子一律排在漫畫封面橫列下面（這裡重設版面參數時，xml 裡的 layout_below 會被蓋掉） */
    private fun azuBelowStrip(width: Int, height: Int) = RelativeLayout.LayoutParams(width, height).apply {
        addRule(RelativeLayout.BELOW, R.id.azu_comics_strip)
    }

    private fun setupGridLayoutManager() {
        val layoutManager = binding.mediaGrid.layoutManager as MyGridLayoutManager
        if (config.scrollHorizontally) {
            layoutManager.orientation = RecyclerView.HORIZONTAL
            binding.mediaRefreshLayout.layoutParams = azuBelowStrip(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        } else {
            layoutManager.orientation = RecyclerView.VERTICAL
            binding.mediaRefreshLayout.layoutParams = azuBelowStrip(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        layoutManager.spanCount = config.mediaColumnCnt
        // Azu 相簿：捲出畫面的格子多留兩排不回收（預設只留 2 格），小幅來回捲動時不用重新綁定、重新載入縮圖
        binding.mediaGrid.setItemViewCacheSize((config.mediaColumnCnt * 2).coerceIn(4, 16))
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
        val layoutManager = binding.mediaGrid.layoutManager as MyGridLayoutManager
        layoutManager.spanCount = 1
        layoutManager.orientation = RecyclerView.VERTICAL
        binding.mediaRefreshLayout.layoutParams = azuBelowStrip(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        mZoomListener = null
    }

    private fun handleGridSpacing(media: ArrayList<ThumbnailItem> = mMedia) {
        val viewType = config.getFolderViewType(if (mShowAll) SHOW_ALL else mPath)
        if (viewType == VIEW_TYPE_GRID) {
            val spanCount = config.mediaColumnCnt
            val spacing = config.thumbnailSpacing
            val useGridPosition = media.firstOrNull() is ThumbnailSection

            var currentGridDecoration: GridSpacingItemDecoration? = null
            if (binding.mediaGrid.itemDecorationCount > 0) {
                currentGridDecoration =
                    binding.mediaGrid.getItemDecorationAt(0) as GridSpacingItemDecoration
                currentGridDecoration.items = media
            }

            val newGridDecoration = GridSpacingItemDecoration(
                spanCount = spanCount,
                spacing = spacing,
                isScrollingHorizontally = config.scrollHorizontally,
                addSideSpacing = config.fileRoundedCorners,
                items = media,
                useGridPosition = useGridPosition
            )
            if (currentGridDecoration.toString() != newGridDecoration.toString()) {
                if (currentGridDecoration != null) {
                    binding.mediaGrid.removeItemDecoration(currentGridDecoration)
                }
                binding.mediaGrid.addItemDecoration(newGridDecoration)
            }
        }
    }

    private fun initZoomListener() {
        val viewType = config.getFolderViewType(if (mShowAll) SHOW_ALL else mPath)
        if (viewType == VIEW_TYPE_GRID) {
            val layoutManager = binding.mediaGrid.layoutManager as MyGridLayoutManager
            mZoomListener = object : MyRecyclerView.MyZoomListener {
                override fun zoomIn() {
                    if (layoutManager.spanCount > 1) {
                        reduceColumnCount()
                        getMediaAdapter()?.finishActMode()
                    }
                }

                override fun zoomOut() {
                    if (layoutManager.spanCount < MAX_COLUMN_COUNT) {
                        increaseColumnCount()
                        getMediaAdapter()?.finishActMode()
                    }
                }
            }
        } else {
            mZoomListener = null
        }
        // Azu 相簿：改用跟著手指走、有動畫的雙指縮放，取代上面一次跳一格的做法
        // 這裡可能在背景執行緒被呼叫（載入資料夾後），建立手勢偵測一定要在畫面執行緒
        runOnUiThread {
        if (azuPinch == null) {
            azuPinch = AzuPinchColumns(
                recycler = binding.mediaGrid,
                maxColumns = MAX_COLUMN_COUNT,
                applyColumns = { columns ->
                    config.mediaColumnCnt = columns
                    (binding.mediaGrid.layoutManager as MyGridLayoutManager).spanCount = columns
                    handleGridSpacing()
                    refreshMenuItems()
                },
                onSettled = { start, end ->
                    getMediaAdapter()?.apply {
                        finishActMode()
                        // 格子變大才需要重新載入縮圖（不然會糊）；帶 payload 避免閃爍的換頁動畫
                        // 12/30 審查：格子變窄時也要重算影片長度的字級（只重算字級，不重載縮圖）
                        org.fossify.gallery.azu.AzuDurationFit.settledPayload(start, end)?.let { notifyItemRangeChanged(0, media.size, it) }
                    }
                }
            )
        }
        azuPinch?.enabled = mZoomListener != null
        }
        mZoomListener = null
    }

    private fun changeColumnCount() {
        val items = ArrayList<RadioItem>()
        for (i in 1..MAX_COLUMN_COUNT) {
            items.add(
                RadioItem(
                    id = i,
                    title = resources.getQuantityString(
                        org.fossify.commons.R.plurals.column_counts, i, i
                    )
                )
            )
        }

        val currentColumnCount = (binding.mediaGrid.layoutManager as MyGridLayoutManager).spanCount
        RadioGroupDialog(this, items, currentColumnCount) {
            val newColumnCount = it as Int
            if (currentColumnCount != newColumnCount) {
                config.mediaColumnCnt = newColumnCount
                columnCountChanged()
            }
        }
    }

    private fun increaseColumnCount() {
        config.mediaColumnCnt += 1
        columnCountChanged()
    }

    private fun reduceColumnCount() {
        config.mediaColumnCnt -= 1
        columnCountChanged()
    }

    private fun columnCountChanged() {
        (binding.mediaGrid.layoutManager as MyGridLayoutManager).spanCount = config.mediaColumnCnt
        handleGridSpacing()
        refreshMenuItems()
        getMediaAdapter()?.apply {
            notifyItemRangeChanged(0, media.size)
        }
    }

    private fun isSetWallpaperIntent() = intent.getBooleanExtra(SET_WALLPAPER_INTENT, false)

    private fun itemClicked(path: String) {
        hideKeyboard()
        if (isSetWallpaperIntent()) {
            toast(R.string.setting_wallpaper)

            val wantedWidth = wallpaperDesiredMinimumWidth
            val wantedHeight = wallpaperDesiredMinimumHeight
            val ratio = wantedWidth.toFloat() / wantedHeight

            val options = RequestOptions()
                .override((wantedWidth * ratio).toInt(), wantedHeight)
                .fitCenter()

            Glide.with(this)
                .asBitmap()
                .load(File(path))
                .apply(options)
                .into(object : SimpleTarget<Bitmap>() {
                    override fun onResourceReady(
                        resource: Bitmap,
                        transition: Transition<in Bitmap>?
                    ) {
                        try {
                            WallpaperManager.getInstance(applicationContext).setBitmap(resource)
                            setResult(RESULT_OK)
                        } catch (ignored: IOException) {
                        }

                        finish()
                    }
                })
        } else if (mIsGetImageIntent || mIsGetVideoIntent || mIsGetAnyIntent) {
            Intent().apply {
                data = path.toUri()
                setResult(RESULT_OK, this)
            }
            finish()
        } else {
            mWasFullscreenViewOpen = true
            if (!path.isVideoFast()) {
                openInViewPager(path)
                return
            }

            when (config.videoPlayerType) {
                VIDEO_PLAYER_SYSTEM -> openSystemDefaultPlayer(path)
                VIDEO_PLAYER_AZU_APP -> azuOpenVideoWithApp(path) // Azu 相簿：指定的影片 App
                VIDEO_PLAYER_APP -> if (config.gestureVideoPlayer) launchGesturePlayer(path) else openInViewPager(path)
                else -> openInViewPager(path) // unreachable by design
            }
        }
    }

    /**
     * Azu 相簿：從看圖頁返回時，如果最後看的那一張不在畫面上（在看圖頁滑了很多張），就捲到它。
     * 還看得到就不動，免得畫面無故跳一下。
     */
    private fun azuScrollToLastViewed(lastChance: Boolean = false) {
        org.fossify.gallery.azu.AzuLastViewed.take()?.let { azuPendingViewed = it }
        val path = azuPendingViewed ?: return
        // 清單還沒載入時（例如在看圖頁轉過螢幕，相簿畫面被系統重建）先留著，載入完再試一次就不留了
        if (lastChance) azuPendingViewed = null
        binding.mediaGrid.post {
            if (isDestroyed) return@post
            val index = getMediaAdapter()?.media?.indexOfFirst { it is Medium && it.path == path } ?: -1
            if (index < 0) return@post
            azuPendingViewed = null
            val manager = binding.mediaGrid.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return@post
            val first = manager.findFirstCompletelyVisibleItemPosition()
            val last = manager.findLastCompletelyVisibleItemPosition()
            if (first != RecyclerView.NO_POSITION && index in first..last) return@post
            val horizontal = manager.orientation == RecyclerView.HORIZONTAL
            val extent = if (horizontal) binding.mediaGrid.width else binding.mediaGrid.height
            binding.mediaGrid.stopScroll()
            manager.scrollToPositionWithOffset(index, extent / 3)
        }
    }

    private fun openInViewPager(path: String) {
        Intent(this, ViewPagerActivity::class.java).apply {
            putExtra(SKIP_AUTHENTICATION, shouldSkipAuthentication())
            putExtra(PATH, path)
            putExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA, org.fossify.commons.helpers.AzuInternalPass.issue(path)) // 阿梓相簿：證明是相簿自己開的
            putExtra(SHOW_ALL, mShowAll)
            putExtra(SHOW_FAVORITES, mPath == FAVORITES)
            putExtra(SHOW_RECYCLE_BIN, mPath == RECYCLE_BIN)
            if (org.fossify.gallery.azu.AzuVirtualFolders.isVirtual(mPath)) putExtra(org.fossify.gallery.azu.AzuVirtualFolders.EXTRA_DIRECTORY, mPath) // Azu 相簿
            putExtra(IS_FROM_GALLERY, true)
            startActivity(this)
        }
    }

    private fun openSystemDefaultPlayer(path: String) {
        openPath(
            path = path,
            forceChooser = false,
            extras = hashMapOf(SHOW_FAVORITES to (mPath == FAVORITES)).apply {
                if (path.startsWith(recycleBinPath)) put(IS_IN_RECYCLE_BIN, true)
                if (shouldSkipAuthentication()) put(SKIP_AUTHENTICATION, true)
            }
        )
    }

    private fun gotMedia(media: ArrayList<ThumbnailItem>, isFromCache: Boolean) {
        mIsGettingMedia = false
        checkLastMediaChanged()
        mMedia = media

        runOnUiThread {
            binding.loadingIndicator.hide()
            binding.mediaRefreshLayout.isRefreshing = false
            binding.mediaEmptyTextPlaceholder.beVisibleIf(media.isEmpty() && !isFromCache)
            binding.mediaEmptyTextPlaceholder2.beVisibleIf(media.isEmpty() && !isFromCache)

            if (binding.mediaEmptyTextPlaceholder.isVisible()) {
                // Azu 相簿：回收桶空的時候原本寫「未發現符合篩選條件的媒體檔案」，還叫人改篩選條件
                if (mPath == RECYCLE_BIN) {
                    azuShowRecycleBinEmptyText()
                } else {
                    binding.mediaEmptyTextPlaceholder.text = getString(R.string.no_media_with_filters)
                }
            }
            binding.mediaFastscroller.beVisibleIf(binding.mediaEmptyTextPlaceholder.isGone())
            setupAdapter()
        }

        mLatestMediaId = getLatestMediaId()
        mLatestMediaDateId = getLatestMediaByDateId()
        if (!isFromCache) {
            val mediaToInsert = mMedia
                .filter { it is Medium && it.deletedTS == 0L }.map { it as Medium }
            Thread {
                try {
                    mediaDB.insertAll(mediaToInsert)
                } catch (e: Exception) {
                }
                // Azu 相簿：改名、搬過來的照片，把「編輯過」的紀錄接上，縮圖的小筆才會出現
                try {
                    if (org.fossify.gallery.azu.AzuOriginals.relinkAll(applicationContext, mediaToInsert.map { it.path })) {
                        runOnUiThread { if (!isDestroyed) binding.mediaGrid.adapter?.notifyDataSetChanged() }
                    }
                } catch (e: Exception) {
                }
            }.start()
        }
    }

    override fun tryDeleteFiles(fileDirItems: ArrayList<FileDirItem>, skipRecycleBin: Boolean) {
        val filtered = fileDirItems
            .filter { !getIsPathDirectory(it.path) && it.path.isMediaFile() } as ArrayList
        if (filtered.isEmpty()) {
            return
        }

        if (
            config.useRecycleBin
            && !skipRecycleBin
            && !filtered.first().path.startsWith(recycleBinPath)
        ) {
            val movingItems = resources.getQuantityString(
                org.fossify.commons.R.plurals.moving_items_into_bin,
                filtered.size,
                filtered.size
            )
            toast(movingItems)

            // azu27 第五輪（Codex 第 5、14 項，Claude 第 1 項）：丟回收桶、刪原檔、結算一次做完（azuTrashPaths）；
            // 只有原檔確定刪掉的才從畫面拿掉、給「復原」，留在原處的（被擋下、按取消）放回畫面
            azuTrashPaths(filtered.map { it.path }) { gone, kept ->
                azuAfterDeleted(gone, kept) {
                    // 點子 12/25 B3：丟進回收桶後幾秒內可以按「復原」
                    org.fossify.gallery.azu.AzuUndoBin.offer(this, binding.root, gone) { refreshItems() }
                }
            }
        } else {
            val deletingItems = resources.getQuantityString(
                org.fossify.commons.R.plurals.deleting_items,
                filtered.size,
                filtered.size
            )
            toast(deletingItems)
            // azu27 第五輪（Codex 第 3 項）：回收桶裡剛抄進來、原檔還在等刪的那幾份不能在這裡永久刪掉
            // azu27 第七輪（Claude 小問題 5）：被跳過的講一聲（原本直接略過，看起來像沒反應）
            // azu27 第八輪（Codex 第 28 項、Claude 建議修 1）：照每一張實際的原因講（要等、要重新開機、要給權限、整個暫停），用對話框
            val azuBusy = filtered.filter { org.fossify.gallery.azu.AzuTrashLock.isPending(it.path) }.map { it.path }
            if (azuBusy.isNotEmpty()) ensureBackgroundThread { org.fossify.gallery.azu.AzuTrashWhy.tell(applicationContext, azuBusy) }
            deleteFilteredFiles(filtered.filter { !org.fossify.gallery.azu.AzuTrashLock.isPending(it.path) } as ArrayList<FileDirItem>)
        }
    }

    private fun shouldSkipAuthentication(): Boolean {
        return intent.getBooleanExtra(SKIP_AUTHENTICATION, false)
    }

    private fun deleteFilteredFiles(filtered: ArrayList<FileDirItem>) {
        if (filtered.isEmpty()) {
            refreshItems()
            return
        }
        deleteFiles(filtered) {
            // azu27 第五輪（Codex 第 18 項）：不看整批一個成功與否，逐張看檔案還在不在（只拿掉真的刪掉的，刪不掉的放回畫面）
            ensureBackgroundThread {
                val OTGPath = config.OTGPath
                val gone = filtered.map { it.path }.filter { p -> !getDoesFilePathExist(p, OTGPath) }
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
                    azuAfterDeleted(gone, kept, null)
                }
            }
        }
    }

    /**
     * 刪除（丟回收桶或永久刪除）結算完之後（主執行緒）：真的不在了的從清單拿掉，全部拿光了就關掉這個資料夾；
     * 留在原處的重新整理放回畫面（選取刪除時畫面已經先拿掉了）。[onDeleted] 有刪掉、畫面還開著的時候叫。
     */
    private fun azuAfterDeleted(gone: List<String>, kept: List<String>, onDeleted: (() -> Unit)?) {
        if (isDestroyed) return
        if (gone.isNotEmpty()) {
            val goneSet = gone.toHashSet()
            mMedia.removeAll { (it as? Medium)?.path in goneSet }
        }
        if (gone.isNotEmpty() && kept.isEmpty() && mMedia.isEmpty()) {
            deleteDirectoryIfEmpty()
            deleteDBDirectory()
            finish()
            return
        }
        if (kept.isNotEmpty() || gone.isEmpty()) refreshItems()
        if (gone.isNotEmpty()) onDeleted?.invoke()
    }

    override fun refreshItems() {
        getMedia()
    }

    override fun selectedPaths(paths: ArrayList<String>) {
        Intent().apply {
            putExtra(PICKED_PATHS, paths)
            setResult(RESULT_OK, this)
        }
        finish()
    }

    override fun updateMediaGridDecoration(media: ArrayList<ThumbnailItem>) {
        var currentGridPosition = 0
        media.forEach {
            if (it is Medium) {
                it.gridPosition = currentGridPosition++
            } else if (it is ThumbnailSection) {
                currentGridPosition = 0
            }
        }

        if (binding.mediaGrid.itemDecorationCount > 0) {
            val currentGridDecoration =
                binding.mediaGrid.getItemDecorationAt(0) as GridSpacingItemDecoration
            currentGridDecoration.items = media
        }
    }

    private fun setAsDefaultFolder() {
        config.defaultFolder = mPath
        refreshMenuItems()
    }

    private fun unsetAsDefaultFolder() {
        config.defaultFolder = ""
        refreshMenuItems()
    }
}
