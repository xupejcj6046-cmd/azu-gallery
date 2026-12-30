package org.fossify.gallery.activities

import android.animation.Animator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
import android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.provider.MediaStore
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.core.graphics.drawable.toDrawable
import androidx.exifinterface.media.ExifInterface
import androidx.print.PrintHelper
import androidx.viewpager.widget.ViewPager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import com.google.android.material.appbar.AppBarLayout
import org.fossify.commons.dialogs.PropertiesDialog
import org.fossify.commons.dialogs.RenameItemDialog
import org.fossify.commons.extensions.isJpg
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.convertToBitmap
import org.fossify.commons.extensions.formatSize
import org.fossify.commons.extensions.getColoredDrawableWithColor
import org.fossify.commons.extensions.getDataColumn
import org.fossify.commons.extensions.getDoesFilePathExist
import org.fossify.commons.extensions.getDuration
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getFileInputStreamSync
import org.fossify.commons.extensions.getFileOutputStreamSync
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.getFileOutputStream
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.gallery.azu.AzuDateTakenKeep
import org.fossify.gallery.azu.AzuOriginals
import org.fossify.commons.extensions.getFinalUriFromPath
import org.fossify.commons.extensions.getImageResolution
import org.fossify.commons.extensions.getIsPathDirectory
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getResolution
import org.fossify.commons.extensions.getUriMimeType
import org.fossify.commons.extensions.handleDeletePasswordProtection
import org.fossify.commons.extensions.azuHandleLockedFilePath
import org.fossify.commons.extensions.azuStampInternal
import org.fossify.commons.extensions.handleLockedFolderOpening
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.internalStoragePath
import org.fossify.commons.extensions.isAStorageRootFolder
import org.fossify.commons.extensions.isExternalStorageManager
import org.fossify.commons.extensions.isGif
import org.fossify.commons.extensions.isMediaFile
import org.fossify.commons.extensions.isPortrait
import org.fossify.commons.extensions.isRawFast
import org.fossify.commons.extensions.isSvg
import org.fossify.commons.extensions.isVideoFast
import org.fossify.commons.extensions.needsStupidWritePermissions
import org.fossify.commons.extensions.onGlobalLayout
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.scanPathRecursively
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.tryGenericMimeType
import org.fossify.commons.extensions.updateBrightness
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.FAVORITES
import org.fossify.commons.helpers.IS_FROM_GALLERY
import org.fossify.commons.helpers.NOMEDIA
import org.fossify.commons.helpers.REAL_FILE_PATH
import org.fossify.commons.helpers.REQUEST_EDIT_IMAGE
import org.fossify.commons.helpers.REQUEST_SET_AS
import org.fossify.commons.helpers.SORT_BY_RANDOM
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isRPlus
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import org.fossify.gallery.adapters.MyPagerAdapter
import org.fossify.gallery.asynctasks.GetMediaAsynctask
import org.fossify.gallery.databinding.ActivityMediumBinding
import org.fossify.gallery.dialogs.DeleteWithRememberDialog
import org.fossify.gallery.dialogs.SaveAsDialog
import org.fossify.gallery.dialogs.SlideshowDialog
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.favoritesDB
import org.fossify.gallery.extensions.getFavoritePaths
import org.fossify.gallery.extensions.getShortcutImage
import org.fossify.gallery.extensions.handleMediaManagementPrompt
import org.fossify.gallery.extensions.hideSystemUI
import org.fossify.gallery.extensions.isDownloadsFolder
import org.fossify.gallery.extensions.launchResizeImageDialog
import org.fossify.gallery.extensions.launchSettings
import org.fossify.gallery.extensions.mediaDB
import org.fossify.gallery.extensions.azuTrashPaths
import org.fossify.gallery.extensions.azuDirectFailMessage
import org.fossify.gallery.extensions.azuDirectWrite
import org.fossify.gallery.extensions.azuReplaceFailMessage
import org.fossify.gallery.extensions.azuSavedMessage
import org.fossify.gallery.extensions.openEditor
import org.fossify.gallery.extensions.openPath
import org.fossify.gallery.extensions.restoreRecycleBinPath
import org.fossify.gallery.extensions.saveRotatedImageToFile
import org.fossify.gallery.extensions.setAs
import org.fossify.gallery.extensions.launchGesturePlayer
import org.fossify.gallery.extensions.shareMediumPath
import org.fossify.gallery.extensions.showFileOnMap
import org.fossify.gallery.extensions.showSystemUI
import org.fossify.gallery.extensions.toggleFileVisibility
import org.fossify.gallery.extensions.tryCopyMoveFilesTo
import org.fossify.gallery.extensions.tryDeleteFileDirItem
import org.fossify.gallery.extensions.dateTakensDB
import org.fossify.gallery.extensions.getFileDateTaken
import org.fossify.gallery.extensions.updateDBMediaPath
import org.fossify.gallery.extensions.updateFavorite
import org.fossify.gallery.fragments.PhotoFragment
import org.fossify.gallery.fragments.VideoFragment
import org.fossify.gallery.fragments.ViewPagerFragment
import org.fossify.gallery.helpers.BOTTOM_ACTION_CHANGE_ORIENTATION
import org.fossify.gallery.helpers.BOTTOM_ACTION_COPY
import org.fossify.gallery.helpers.BOTTOM_ACTION_DELETE
import org.fossify.gallery.helpers.BOTTOM_ACTION_EDIT
import org.fossify.gallery.helpers.BOTTOM_ACTION_MOVE
import org.fossify.gallery.helpers.BOTTOM_ACTION_PROPERTIES
import org.fossify.gallery.helpers.BOTTOM_ACTION_RENAME
import org.fossify.gallery.helpers.BOTTOM_ACTION_RESIZE
import org.fossify.gallery.helpers.BOTTOM_ACTION_ROTATE
import org.fossify.gallery.helpers.BOTTOM_ACTION_SET_AS
import org.fossify.gallery.helpers.BOTTOM_ACTION_SHARE
import org.fossify.gallery.helpers.BOTTOM_ACTION_SHOW_ON_MAP
import org.fossify.gallery.helpers.BOTTOM_ACTION_SLIDESHOW
import org.fossify.gallery.helpers.BOTTOM_ACTION_TOGGLE_FAVORITE
import org.fossify.gallery.helpers.BOTTOM_ACTION_TOGGLE_VISIBILITY
import org.fossify.gallery.helpers.ColorModeHelper
import org.fossify.gallery.helpers.DefaultPageTransformer
import org.fossify.gallery.helpers.FadePageTransformer
import org.fossify.gallery.helpers.GO_TO_NEXT_ITEM
import org.fossify.gallery.helpers.GO_TO_PREV_ITEM
import org.fossify.gallery.helpers.HIDE_SYSTEM_UI_DELAY
import org.fossify.gallery.helpers.IS_VIEW_INTENT
import org.fossify.gallery.helpers.MAX_PRINT_SIDE_SIZE
import org.fossify.gallery.helpers.PATH
import org.fossify.gallery.helpers.PORTRAIT_PATH
import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.helpers.ROTATE_BY_ASPECT_RATIO
import org.fossify.gallery.helpers.ROTATE_BY_DEVICE_ROTATION
import org.fossify.gallery.helpers.ROTATE_BY_SYSTEM_SETTING
import org.fossify.gallery.helpers.SHOW_ALL
import org.fossify.gallery.helpers.SHOW_FAVORITES
import org.fossify.gallery.helpers.SHOW_NEXT_ITEM
import org.fossify.gallery.helpers.SHOW_PREV_ITEM
import org.fossify.gallery.helpers.SHOW_RECYCLE_BIN
import org.fossify.gallery.helpers.SKIP_AUTHENTICATION
import org.fossify.gallery.helpers.SLIDESHOW_ANIMATION_FADE
import org.fossify.gallery.helpers.SLIDESHOW_ANIMATION_NONE
import org.fossify.gallery.helpers.SLIDESHOW_ANIMATION_SLIDE
import org.fossify.gallery.helpers.SLIDESHOW_DEFAULT_INTERVAL
import org.fossify.gallery.helpers.SLIDESHOW_FADE_DURATION
import org.fossify.gallery.helpers.SLIDESHOW_SLIDE_DURATION
import org.fossify.gallery.helpers.SLIDESHOW_START_ON_ENTER
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_PORTRAITS
import org.fossify.gallery.helpers.TYPE_RAWS
import org.fossify.gallery.helpers.TYPE_SVGS
import org.fossify.gallery.helpers.TYPE_VIDEOS
import org.fossify.gallery.helpers.getPermissionToRequest
import org.fossify.gallery.models.Medium
import org.fossify.gallery.models.ThumbnailItem
import java.io.File
import kotlin.math.min

@Suppress("UNCHECKED_CAST")
class ViewPagerActivity : BaseViewerActivity(), ViewPager.OnPageChangeListener, ViewPagerFragment.FragmentListener {
    companion object {
        private const val REQUEST_VIEW_VIDEO = 1
        private const val SAVED_PATH = "current_path"
        private const val AZU_SAVED_AUTHORIZED = "azu_authorized"
        private const val AZU_SAVED_INTERNAL = "azu_internal"
    }

    private var mPath = ""
    private var azuAuthorized = false // 阿梓相簿：這個畫面已經過上鎖檢查（或是相簿自己開的）
    private var azuInternalIntent = false // 阿梓相簿：相簿自己開的（代號核對過，見 AzuInternalPass）
    private var azuInternalPath: String? = null // 代號綁的那個檔
    private var mDirectory = ""
    private var mIsFullScreen = false
    private var mPos = -1
    private var mShowAll = false
    private var mIsSlideshowActive = false
    private var mPrevHashcode = 0
    private var azuThumbKeysGen = org.fossify.gallery.azu.AzuThumbKeys.generation

    private var mSlideshowHandler = Handler()
    private var mSlideshowInterval = SLIDESHOW_DEFAULT_INTERVAL
    private var mSlideshowMoveBackwards = false
    private var mSlideshowMedia = mutableListOf<Medium>()
    private var mAreSlideShowMediaVisible = false
    private var mRandomSlideshowStopped = false

    private var mIsOrientationLocked = false

    private var mMediaFiles = ArrayList<Medium>()
    private var mFavoritePaths = ArrayList<String>()
    private var mIgnoredPaths = ArrayList<String>()
    private var mOriginalBrightness: Float? = null

    private val binding by viewBinding(ActivityMediumBinding::inflate)

    override val contentHolder: View
        get() = binding.fragmentHolder

    override val appBarLayout: AppBarLayout
        get() = binding.mediumViewerAppbar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupEdgeToEdge(
            padBottomSystem = listOf(binding.bottomActions.bottomActionsWrapper),
        )

        setupOptionsMenu()
        refreshMenuItems()

        window.decorView.setBackgroundColor(getProperBackgroundColor())
        // 阿梓相簿（Codex 審查 12/25 第 1、2 項）：代號只核對一次（核對完就作廢）；轉向、被系統收掉再回來用自己存的狀態
        azuInternalIntent = if (savedInstanceState != null) {
            savedInstanceState.getBoolean(AZU_SAVED_INTERNAL, false)
        } else {
            val claimed = intent.getStringExtra(REAL_FILE_PATH) ?: intent.getStringExtra(PATH)
            org.fossify.commons.helpers.AzuInternalPass.consume(intent.getStringExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA), claimed)
                .also { if (it) azuInternalPath = claimed }
        }
        // 相簿資料夾畫面留下的清單（可能是上一個上鎖資料夾的）只給相簿自己開的看圖頁用；外面進來的一律從空清單開始
        if (azuInternalIntent) {
            (MediaActivity.mMedia.clone() as ArrayList<ThumbnailItem>).filterIsInstanceTo(mMediaFiles, Medium::class.java)
        }
        // Azu 相簿：從「我的最愛」進來時，上鎖資料夾裡的照片不能靠左右滑看到（清單可能是上鎖前載入的）
        if (intent.getBooleanExtra(SHOW_FAVORITES, false)) {
            mMediaFiles.removeAll { org.fossify.gallery.azu.AzuLock.inLockedFolder(it.path) { p -> config.isFolderProtected(p) } }
        }

        azuAuthorized = savedInstanceState?.getBoolean(AZU_SAVED_AUTHORIZED, false) == true
        requestMediaPermissions {
            initViewPager(
                savedPath = savedInstanceState?.getString(SAVED_PATH).orEmpty()
            )
        }

        initFavorites()
    }

    override fun onResume() {
        super.onResume()
        if (!hasPermission(getPermissionToRequest())) {
            finish()
            return
        }

        initBottomActions()
        mOriginalBrightness = window.updateBrightness(config.maxBrightness, mOriginalBrightness)
        setupOrientation()
        refreshMenuItems()

        val filename = getCurrentMedium()?.name ?: mPath.getFilenameFromPath()
        binding.mediumViewerToolbar.title = filename

        // Azu 相簿：編輯器是用 NEW_TASK 開的，onActivityResult 收不到「存好了」，看圖頁不會重整，
        // 覆蓋存檔後回來一直顯示編輯前的圖。照片內容換過（縮圖鍵換了）就重新載入這一頁
        if (azuThumbKeysGen != org.fossify.gallery.azu.AzuThumbKeys.generation && mMediaFiles.isNotEmpty()) {
            azuThumbKeysGen = org.fossify.gallery.azu.AzuThumbKeys.generation
            mPrevHashcode = 0
            // 隨機排序時 refreshViewPager 不重新讀清單（順序會被洗掉）：照現在的清單重建這幾頁，讀到新內容
            val isRandomSorting = config.getFolderSorting(mDirectory) and SORT_BY_RANDOM != 0
            if (isRandomSorting && !isExternalIntent()) refreshUI(ArrayList(mMediaFiles), false) else refreshViewPager()
        }
    }

    override fun onPause() {
        super.onPause()
        // Azu 相簿：記下最後看的那一張，返回相簿時捲到它
        if (intent.getBooleanExtra(IS_FROM_GALLERY, false)) {
            org.fossify.gallery.azu.AzuLastViewed.set(getCurrentPath())
        }
        stopSlideshow(showHint = !isFinishing)
    }

    override fun onDestroy() {
        super.onDestroy()
        ColorModeHelper.resetColorMode(this)

        if (intent.extras?.containsKey(IS_VIEW_INTENT) == true) {
            config.temporarilyShowHidden = false
        }

        if (config.isThirdPartyIntent) {
            config.isThirdPartyIntent = false

            if (intent.extras == null || isExternalIntent()) {
                mMediaFiles.clear()
            }
        }
    }

    fun refreshMenuItems() {
        val currentMedium = getCurrentMedium() ?: return
        currentMedium.isFavorite = mFavoritePaths.contains(currentMedium.path)
        val visibleBottomActions = if (config.bottomActions) config.visibleBottomActions else 0
        // Azu 相簿：回收桶裡的檔不給編輯、旋轉、調整尺寸、設為桌布、建捷徑（會改到回收桶裡的檔，或捷徑還原後就失效）
        val inRecycleBin = currentMedium.getIsInRecycleBin()

        runOnUiThread {
            val rotationDegrees = getCurrentPhotoFragment()?.mCurrentRotationDegrees ?: 0
            binding.mediumViewerToolbar.menu.apply {
                findItem(R.id.menu_show_on_map).isVisible = visibleBottomActions and BOTTOM_ACTION_SHOW_ON_MAP == 0
                findItem(R.id.menu_slideshow).isVisible = visibleBottomActions and BOTTOM_ACTION_SLIDESHOW == 0
                findItem(R.id.menu_properties).isVisible = visibleBottomActions and BOTTOM_ACTION_PROPERTIES == 0
                findItem(R.id.menu_delete).isVisible = visibleBottomActions and BOTTOM_ACTION_DELETE == 0
                findItem(R.id.menu_share).isVisible = visibleBottomActions and BOTTOM_ACTION_SHARE == 0
                findItem(R.id.menu_edit).isVisible = visibleBottomActions and BOTTOM_ACTION_EDIT == 0 && !currentMedium.isSVG() && !inRecycleBin
                findItem(R.id.menu_rename).isVisible = visibleBottomActions and BOTTOM_ACTION_RENAME == 0 && !currentMedium.getIsInRecycleBin()
                findItem(R.id.menu_rotate).isVisible = currentMedium.isImage() && visibleBottomActions and BOTTOM_ACTION_ROTATE == 0 && !inRecycleBin
                findItem(R.id.menu_set_as).isVisible = visibleBottomActions and BOTTOM_ACTION_SET_AS == 0 && !inRecycleBin
                findItem(R.id.menu_copy_to_clipboard).isVisible = currentMedium.isImage()
                findItem(R.id.menu_copy_to).isVisible = visibleBottomActions and BOTTOM_ACTION_COPY == 0
                findItem(R.id.menu_move_to).isVisible = visibleBottomActions and BOTTOM_ACTION_MOVE == 0
                // Azu 相簿：回收桶裡用兩指轉圖也不給「另存為」（預設路徑就是回收桶裡的檔，會被改掉）
                findItem(R.id.menu_save_as).isVisible = rotationDegrees != 0 && !inRecycleBin
                findItem(R.id.menu_print).isVisible = currentMedium.isImage() || currentMedium.isRaw()
                findItem(R.id.menu_resize).isVisible = visibleBottomActions and BOTTOM_ACTION_RESIZE == 0 && currentMedium.isImage() && !inRecycleBin
                findItem(R.id.menu_hide).isVisible =
                    (!isRPlus() || isExternalStorageManager()) && !currentMedium.isHidden() && visibleBottomActions and BOTTOM_ACTION_TOGGLE_VISIBILITY == 0 && !currentMedium.getIsInRecycleBin()

                findItem(R.id.menu_unhide).isVisible =
                    (!isRPlus() || isExternalStorageManager()) && currentMedium.isHidden() && visibleBottomActions and BOTTOM_ACTION_TOGGLE_VISIBILITY == 0 && !currentMedium.getIsInRecycleBin()

                findItem(R.id.menu_add_to_favorites).isVisible =
                    !currentMedium.isFavorite && visibleBottomActions and BOTTOM_ACTION_TOGGLE_FAVORITE == 0 && !currentMedium.getIsInRecycleBin()

                findItem(R.id.menu_remove_from_favorites).isVisible =
                    currentMedium.isFavorite && visibleBottomActions and BOTTOM_ACTION_TOGGLE_FAVORITE == 0 && !currentMedium.getIsInRecycleBin()

                findItem(R.id.menu_restore_file).isVisible = currentMedium.path.startsWith(recycleBinPath)
                // Azu 相簿：下排已經有標籤鈕就不用在「⋮」裡再放一次
                findItem(R.id.menu_azu_tags).isVisible = !currentMedium.getIsInRecycleBin() &&
                    visibleBottomActions and org.fossify.gallery.helpers.BOTTOM_ACTION_AZU_TAGS == 0
                // Azu 相簿 azu24：上傳到圖床（設定裡開了才有；回收桶裡的不傳）
                findItem(R.id.menu_azu_imgbed).isVisible = org.fossify.gallery.azu.AzuImgbedAdd.isAvailable(this@ViewPagerActivity) &&
                    !currentMedium.getIsInRecycleBin()
                // Azu 相簿：動態相片多一顆「播放」。還沒查過的先不顯示，背景查完再更新一次
                val motionPath = currentMedium.path
                val isMotion = org.fossify.gallery.azu.AzuMotionPhoto.known(motionPath)
                findItem(R.id.menu_azu_motion).isVisible = isMotion == true && !currentMedium.getIsInRecycleBin()
                if (isMotion == null && org.fossify.gallery.azu.AzuMotionPhoto.mayBe(motionPath)) {
                    org.fossify.gallery.azu.AzuMotionPhoto.check(motionPath) { found ->
                        if (found && !isDestroyed && getCurrentPath() == motionPath) refreshMenuItems()
                    }
                }
                // Azu 相簿：編輯「儲存」過的照片可以復原成原圖
                findItem(R.id.menu_azu_revert).isVisible = currentMedium.isImage() && !currentMedium.getIsInRecycleBin() &&
                        AzuOriginals.has(this@ViewPagerActivity, currentMedium.path)
                findItem(R.id.menu_create_shortcut).isVisible = !inRecycleBin
                findItem(R.id.menu_change_orientation).isVisible = rotationDegrees == 0 && visibleBottomActions and BOTTOM_ACTION_CHANGE_ORIENTATION == 0
                findItem(R.id.menu_rotate).setShowAsAction(
                    if (rotationDegrees != 0) {
                        MenuItem.SHOW_AS_ACTION_ALWAYS
                    } else {
                        MenuItem.SHOW_AS_ACTION_IF_ROOM
                    }
                )
            }

            if (visibleBottomActions != 0) {
                updateBottomActionIcons(currentMedium)
            }
        }
    }

    private fun setupOptionsMenu() {
        binding.mediumViewerToolbar.apply {
            setTitleTextColor(Color.WHITE)
            overflowIcon = resources.getColoredDrawableWithColor(org.fossify.commons.R.drawable.ic_three_dots_vector, Color.WHITE)
            navigationIcon = resources.getColoredDrawableWithColor(org.fossify.commons.R.drawable.ic_arrow_left_vector, Color.WHITE)
        }

        updateMenuItemColors(binding.mediumViewerToolbar.menu, forceWhiteIcons = true)
        binding.mediumViewerToolbar.setOnMenuItemClickListener { menuItem ->
            if (getCurrentMedium() == null) {
                return@setOnMenuItemClickListener true
            }

            when (menuItem.itemId) {
                R.id.menu_set_as -> setAs(getCurrentPath())
                R.id.menu_slideshow -> initSlideshow()
                R.id.menu_copy_to -> checkMediaManagementAndCopy(true)
                R.id.menu_move_to -> moveFileTo()
                R.id.menu_open_with -> openPath(getCurrentPath(), true)
                R.id.menu_hide -> toggleFileVisibility(true)
                R.id.menu_unhide -> toggleFileVisibility(false)
                R.id.menu_share -> shareMediumPath(getCurrentPath())
                R.id.menu_delete -> checkDeleteConfirmation()
                R.id.menu_rename -> checkMediaManagementAndRename()
                R.id.menu_print -> printFile()
                R.id.menu_edit -> openEditor(getCurrentPath())
                R.id.menu_properties -> showProperties()
                R.id.menu_show_on_map -> showFileOnMap(getCurrentPath())
                R.id.menu_rotate_right -> rotateImage(90)
                R.id.menu_rotate_left -> rotateImage(-90)
                R.id.menu_rotate_one_eighty -> rotateImage(180)
                R.id.menu_add_to_favorites -> toggleFavorite()
                R.id.menu_remove_from_favorites -> toggleFavorite()
                R.id.menu_restore_file -> restoreFile()
                R.id.menu_force_portrait -> toggleOrientation(SCREEN_ORIENTATION_PORTRAIT)
                R.id.menu_force_landscape -> toggleOrientation(SCREEN_ORIENTATION_LANDSCAPE)
                R.id.menu_force_landscape_reverse -> toggleOrientation(SCREEN_ORIENTATION_REVERSE_LANDSCAPE)
                R.id.menu_default_orientation -> toggleOrientation(SCREEN_ORIENTATION_UNSPECIFIED)
                R.id.menu_save_as -> saveImageAs()
                R.id.menu_create_shortcut -> createShortcut()
                R.id.menu_resize -> resizeImage()
                R.id.menu_settings -> launchSettings()
                R.id.menu_copy_to_clipboard -> copyImageToClipboard()
                R.id.menu_azu_revert -> azuRevertOriginal()
                R.id.menu_azu_motion -> azuPlayMotionPhoto() // Azu 相簿
                R.id.menu_azu_tags -> org.fossify.gallery.azu.AzuTags.showEditDialog(this, listOf(getCurrentPath())) // Azu 相簿
                R.id.menu_azu_imgbed -> org.fossify.gallery.azu.AzuImgbedAdd.start(this, listOf(getCurrentPath()), single = true) // Azu 相簿 azu24
                else -> return@setOnMenuItemClickListener false
            }
            return@setOnMenuItemClickListener true
        }

        binding.mediumViewerToolbar.setNavigationOnClickListener {
            finish()
        }
    }

    // Azu 相簿：把照片復原成編輯前留著的原圖
    private fun azuRevertOriginal() {
        val path = getCurrentPath()
        // azu27 第七輪（Codex 第 11 項）：先核對再問。證明得了現在這張就是 App 照留著的原圖編輯、最後寫進去的那一份
        // （比內容雜湊，見 AzuOriginals.planRevert；原本看拍攝日期接不接近），才問「要不要復原」；
        // 證明不了（舊版留下的備份、之後被別的程式改過、被別張蓋過）改問「要不要把原圖另存一份」——現在這張不動、不動任何日期
        ensureBackgroundThread {
            val backup = AzuOriginals.originalFor(this, path)
            if (backup == null) {
                toast(org.fossify.commons.R.string.unknown_error_occurred)
                runOnUiThread { refreshMenuItems() }
                return@ensureBackgroundThread
            }
            val plan = AzuOriginals.planRevert(AzuOriginals.marksFor(this, backup), AzuOriginals.hashOf(backup), AzuOriginals.hashOf(File(path)))
            when (plan) {
                AzuOriginals.Revert.BackupDamaged -> toast(R.string.azu_revert_backup_damaged, Toast.LENGTH_LONG)
                // 已經是原圖了：沒有東西要寫，不用問
                AzuOriginals.Revert.AlreadyOriginal -> azuRevertConfirmed(path, plan)
                else -> runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val message = when ((plan as? AzuOriginals.Revert.SaveCopy)?.why) {
                        AzuOriginals.Unproven.OLD_BACKUP -> getString(R.string.azu_revert_copy_confirm_old, org.fossify.gallery.azu.AzuRescueExport.shownPath)
                        AzuOriginals.Unproven.CHANGED -> getString(R.string.azu_revert_copy_confirm_changed, org.fossify.gallery.azu.AzuRescueExport.shownPath)
                        null -> getString(R.string.azu_revert_confirm)
                    }
                    ConfirmationDialog(
                        activity = this,
                        message = message,
                        positive = org.fossify.commons.R.string.yes,
                        negative = org.fossify.commons.R.string.no
                    ) {
                        ensureBackgroundThread { azuRevertConfirmed(path, plan) }
                    }
                }
            }
        }
    }

    /**
     * 使用者確認之後（背景執行緒）。azu27 第七輪（Codex 第 11、16 項）：整個復原（核對、登記拍攝時間、寫回、提交、另存）
     * 在這張的操作鎖裡做，流程在 AzuOriginals.revert（不碰畫面，單元測試照情境跑得到）：進了鎖重新核對一次，
     * 做法跟使用者確認時看到的（[confirmed]）一樣才動手，不一樣就不做、請使用者再按一次。
     * 這裡只給它真的讀寫（偏好設定、媒體庫、匯出、記憶卡），照結果提示和收尾
     */
    private fun azuRevertConfirmed(path: String, confirmed: AzuOriginals.Revert) = org.fossify.gallery.azu.AzuPhotoOp.run(path) {
        val backup = AzuOriginals.originalFor(this, path)
        if (backup == null) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            runOnUiThread { refreshMenuItems() }
            return@run
        }
        val io = AzuOriginals.RevertIo(
            marks = { AzuOriginals.marksFor(this, backup) },
            dates = { AzuOriginals.datesFor(this, backup) },
            takenNow = { org.fossify.commons.helpers.AzuTakenKeep.before(this, path) },
            export = { request -> org.fossify.gallery.azu.AzuRescueExport.export(this, request) },
            // 記憶卡（Android 8～10 走 SAF）：一樣先寫暫存檔再用 renameDocument 換上，換不上才直接寫
            viaSaf = { stamp, expect ->
                org.fossify.gallery.azu.AzuSafeWrite.replaceViaSaf(this, File(path), stamp = stamp, expect = expect) { o ->
                    backup.inputStream().use { it.copyTo(o) }
                    true
                }
            },
            restoreAppDate = { dates -> AzuOriginals.restoreAppDate(this, path, dates) },
            settleExported = { AzuOriginals.settleExported(this, path) },
            forgetBackup = { AzuOriginals.forget(this, path) },
        )
        when (val r = AzuOriginals.revert(path, backup, confirmed, io)) {
            is AzuOriginals.Reverted.Restored -> azuAfterReverted(path, r.stamp)
            is AzuOriginals.Reverted.NeedsDirect ->
                azuRevertDirect(path, backup, r.stamp, r.takenOp, r.dates, r.seen, r.expect) { azuAfterReverted(path, r.stamp) }
            // 照原因說（寫進既有檔那條的原因記在 stamp.direct）
            is AzuOriginals.Reverted.WriteFailed -> toast(azuReplaceFailMessage(path, r.stamp), Toast.LENGTH_LONG)
            // azu27 第十六輪（Codex 抽查第十五輪 A1）：待確認——不收尾、留著的原圖備份不拿掉（不走 azuAfterReverted）
            AzuOriginals.Reverted.WritePending -> toast(R.string.azu_save_pending, Toast.LENGTH_LONG)
            AzuOriginals.Reverted.DateUnsure -> azuOfferOriginalCopy(path)
            AzuOriginals.Reverted.Already -> {
                toast(R.string.azu_revert_already)
                runOnUiThread { refreshMenuItems() }
            }
            is AzuOriginals.Reverted.CopySaved -> {
                val lines = arrayListOf(getString(R.string.azu_revert_copy_done, r.saved.to, r.saved.name))
                if (!r.saved.timeKept) lines.add(getString(R.string.azu_direct_export_time_lost, 1))
                if (!r.saved.takenKept) lines.add(getString(R.string.azu_direct_export_taken_differs, 1))
                // 提示一閃就過了，這件事要讓使用者確實看到：用存檔的重要通知（按確定才算看過）
                org.fossify.gallery.azu.AzuNotice.postImportant(lines.joinToString("\n"))
                runOnUiThread { refreshMenuItems() }
            }
            AzuOriginals.Reverted.CopyFailed ->
                toast(getString(R.string.azu_revert_copy_failed, org.fossify.gallery.azu.AzuRescueExport.shownPath), Toast.LENGTH_LONG)
            AzuOriginals.Reverted.BackupDamaged -> toast(R.string.azu_revert_backup_damaged, Toast.LENGTH_LONG)
            AzuOriginals.Reverted.Changed -> toast(R.string.azu_direct_changed, Toast.LENGTH_LONG)
        }
    }

    /**
     * 復原停手之後（背景執行緒；azu27 第十一輪，Codex 抽查 (a)）：原因照樣說（原本只跳一句提示就結束，留著的原圖拿不出來），
     * 接著問要不要改成把原圖另存一份。另存的那一份放在一般的資料夾、拍攝日期由系統判斷——這兩件事按下去之前就講
     * （照片放在隱藏位置的多提醒一句：另存的那一份別的 App 看得到）。使用者按了「是」才存
     */
    private fun azuOfferOriginalCopy(path: String) {
        val lines = arrayListOf(
            getString(R.string.azu_revert_date_unsure),
            getString(R.string.azu_revert_keep_copy_ask, org.fossify.gallery.azu.AzuRescueExport.shownPath),
        )
        if (AzuOriginals.inHiddenPlace(path)) lines.add(getString(R.string.azu_revert_keep_copy_hidden))
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                // 畫面已經關了，問不了：停手的原因還是要說（跟原本一樣跳提示）
                toast(R.string.azu_revert_date_unsure, Toast.LENGTH_LONG)
                return@runOnUiThread
            }
            ConfirmationDialog(
                activity = this,
                message = lines.joinToString("\n\n"),
                positive = org.fossify.commons.R.string.yes,
                negative = org.fossify.commons.R.string.no
            ) {
                ensureBackgroundThread { azuSaveOriginalCopy(path) }
            }
        }
    }

    /**
     * 使用者確認要把原圖另存一份之後（背景執行緒）。流程在 AzuOriginals.saveOriginalCopy（在這張的操作鎖裡核對留著的原圖、另存；
     * 不帶拍攝時間，留著的原圖和現在這張都不動），這裡給它真的讀寫、照結果說
     */
    private fun azuSaveOriginalCopy(path: String) {
        val backup = AzuOriginals.originalFor(this, path)
        if (backup == null) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            runOnUiThread { refreshMenuItems() }
            return
        }
        val r = AzuOriginals.saveOriginalCopy(
            path, backup,
            marks = { AzuOriginals.marksFor(this, backup) },
            export = { request -> org.fossify.gallery.azu.AzuRescueExport.export(this, request) },
        )
        when (r) {
            is AzuOriginals.ExtraCopy.Saved -> {
                val lines = arrayListOf(getString(R.string.azu_revert_keep_copy_done, r.saved.to, r.saved.name))
                if (!r.saved.timeKept) lines.add(getString(R.string.azu_direct_export_time_lost, 1))
                // 跟證明不了時的另存一樣：用存檔的重要通知（按確定才算看過）
                org.fossify.gallery.azu.AzuNotice.postImportant(lines.joinToString("\n"))
            }
            AzuOriginals.ExtraCopy.Failed ->
                toast(getString(R.string.azu_revert_copy_failed, org.fossify.gallery.azu.AzuRescueExport.shownPath), Toast.LENGTH_LONG)
            AzuOriginals.ExtraCopy.BackupDamaged -> toast(R.string.azu_revert_keep_copy_damaged, Toast.LENGTH_LONG)
        }
    }

    /**
     * 原圖寫回原位之後的收尾（背景執行緒，還在這張的操作鎖裡）。
     * 復原後的修改時間：復原前這個檔的時間 + 1 秒（見 AzuOriginals.writeBack）。azu27 第五輪（Codex 第 10 項）：
     * 由 AzuSafeWrite 在寫入鎖裡讀、算、改，[stamp] 記下實際用的（原本在這裡先算好、寫完再改一次，跟別的寫入撞在一起會寫回舊的時間）
     */
    private fun azuAfterReverted(path: String, stamp: org.fossify.gallery.azu.AzuSafeWrite.Stamp) {
        // 記憶卡（replaceViaSaf）換上的檔案時間改不了：媒體庫的改成一樣（這張之後又被寫過就不改）
        org.fossify.gallery.azu.AzuSafeWrite.restamp(path, stamp) { t -> org.fossify.gallery.azu.AzuKeepDates.restore(this, path, t) }
        AzuOriginals.forget(this, path)
        rescanPaths(arrayListOf(path)) {
            // 掃描會照檔案時間重寫媒體庫的修改時間：檔案時間改不了時掃完再改一次
            org.fossify.gallery.azu.AzuSafeWrite.restamp(path, stamp) { t -> org.fossify.gallery.azu.AzuKeepDates.afterRescan(this, path, t) }
            runOnUiThread {
                // azu27 第六輪（Codex 第 9 項）：修改時間沒改成要照實說
                toast(azuSavedMessage(stamp, R.string.azu_reverted))
                mPath = getCurrentPath().ifEmpty { mPath } // Azu 相簿：回到正在看的那張（滑過之後 mPath 還是一開始點的那張）
                mPos = -1
                mPrevHashcode = 0
                refreshViewPager()
            }
        }
    }

    /**
     * 換不上暫存檔（檔案系統不支援改名）：只能直接打開照片寫回原圖。
     * azu27 第六輪（原則 4、5）：跟編輯、縮小、旋轉走同一個入口（azuDirectWrite → AzuSafeWrite.direct）：先排隊問寫入授權
     * （拒絕也會回來），拿到了才在這張的寫入鎖裡讀寫入前的時間、存一份現在的（編輯後的）版本、記處理中紀錄、打開、寫、
     * 讀回逐位元組比對原圖、改時間。原圖備份本身拿來寫（keepStage），不管怎樣都不刪，確認成功才由 [done] 之後的流程忘掉它。
     * 原本先存現在的版本才問授權（按取消那份就留在 App 裡），打開輸出也在寫入鎖外面。
     * azu27 第七輪（Codex 第 11、16 項）：等授權回來重新拿操作鎖、核對這張還是等之前那一份（[seen]）、登記的拍攝時間還在；
     * 打開之前存下來的寫入前版本要就是證明過的那一份（[expect]）
     */
    private fun azuRevertDirect(
        path: String, backup: File, stamp: org.fossify.gallery.azu.AzuSafeWrite.Stamp, takenOp: Long, dates: AzuOriginals.Dates?,
        seen: org.fossify.gallery.azu.AzuPhotoOp.Version, expect: org.fossify.commons.helpers.AzuHash.Copied?, done: () -> Unit
    ) {
        // azu27 審查（Codex 第 4 項同類）：直接寫會先清空目前的照片，所以打開之前先確認留著的原圖是完整、解得開的
        if (!backup.isFile || backup.length() <= 0L || !org.fossify.gallery.azu.AzuSafeWrite.decodes(backup)) {
            org.fossify.commons.helpers.AzuTakenKeep.forget(path, takenOp)
            toast(R.string.image_editing_failed)
            return
        }
        azuDirectWrite(path, 0L, stamp, staged = backup, keepStage = true, seen = seen, takenOp = takenOp, expect = expect) { r ->
            if (!r.ok) {
                org.fossify.commons.helpers.AzuTakenKeep.forget(path, takenOp)
                toast(azuDirectFailMessage(r), Toast.LENGTH_LONG)
                return@azuDirectWrite
            }
            org.fossify.commons.helpers.AzuTakenKeep.commit(path, takenOp)
            AzuOriginals.restoreAppDate(this, path, dates)
            done()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        if (requestCode == REQUEST_EDIT_IMAGE && resultCode == Activity.RESULT_OK && resultData != null) {
            mPath = getCurrentPath().ifEmpty { mPath }
            mPos = -1
            mPrevHashcode = 0
            refreshViewPager()
        } else if (requestCode == REQUEST_SET_AS && resultCode == Activity.RESULT_OK) {
            toast(R.string.wallpaper_set_successfully)
        } else if (requestCode == REQUEST_VIEW_VIDEO && resultCode == Activity.RESULT_OK && resultData != null) {
            if (resultData.getBooleanExtra(GO_TO_NEXT_ITEM, false)) {
                goToNextItem()
            } else if (resultData.getBooleanExtra(GO_TO_PREV_ITEM, false)) {
                goToPrevItem()
            }
        }
        super.onActivityResult(requestCode, resultCode, resultData)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        initBottomActionsLayout()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SAVED_PATH, getCurrentPath())
        // 阿梓相簿：已經過了上鎖檢查（或是相簿自己開的），轉向、被系統收掉再回來不要重問（別的 App 改不到這份存檔）
        outState.putBoolean(AZU_SAVED_AUTHORIZED, azuAuthorized)
        outState.putBoolean(AZU_SAVED_INTERNAL, azuInternalIntent)
    }

    private fun initViewPager(savedPath: String) {
        val uri = intent.data
        if (uri != null) {
            mPath = savedPath.ifEmpty { getDataColumn(uri).orEmpty() }
        } else {
            try {
                mPath = savedPath.ifEmpty { intent.getStringExtra(PATH).orEmpty() }

                // make sure "Open Recycle Bin" works well with "Show all folders content"
                mShowAll = config.showAll && (mPath.isNotEmpty() && !mPath.startsWith(recycleBinPath))
            } catch (e: Exception) {
                showErrorToast(e)
                finish()
                return
            }
        }

        if (savedPath.isEmpty() && intent.extras?.containsKey(REAL_FILE_PATH) == true) {
            mPath = intent.extras!!.getString(REAL_FILE_PATH)!!
        }

        if (mPath.isEmpty()) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            finish()
            return
        }

        // 阿梓相簿（Codex 審查 12/25 第 2 項）：留下的清單裡沒有要看的這張，就不是這個資料夾的清單，不用（不然會先顯示第 0 張）
        // azu27 審查（Claude 第 3 項）：先用字串直接比，比不到才正規化（原本每一張都跑正規化，上萬張在主執行緒會卡）
        if (mMediaFiles.isNotEmpty() && !org.fossify.commons.helpers.AzuInternalPass.containsSamePath(mMediaFiles.map { it.path }, mPath)) {
            mMediaFiles.clear()
        }

        if (mPath.isPortrait() && getPortraitPath() == "") {
            val newIntent = Intent(this, ViewPagerActivity::class.java)
            newIntent.putExtras(intent!!.extras!!)
            newIntent.putExtra(PORTRAIT_PATH, mPath)
            val portraitTarget = "${mPath.getParentPath().getParentPath()}/${mPath.getFilenameFromPath()}"
            newIntent.putExtra(PATH, portraitTarget)
            // 阿梓相簿：代號綁的是原本的檔；自己人才換一張綁新路徑的，外面來的照樣拿不到
            newIntent.removeExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA)
            if (azuIsInternal()) {
                newIntent.putExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA, org.fossify.commons.helpers.AzuInternalPass.issue(portraitTarget))
            }

            startActivity(newIntent)
            finish()
            return
        }

        if (!getDoesFilePathExist(mPath) && getPortraitPath() == "") {
            finish()
            return
        }

        showSystemUI()

        // 阿梓相簿（紅隊 12/25 第 1、4 項）：skip_authentication 只有相簿自己開的才算數（代號見 AzuInternalPass）；
        // 別的 App、桌面捷徑、相簿裡沒帶代號的入口，一律照路徑查上鎖：正規化後一路往上查，任何一層上鎖都要密碼
        if (azuAuthorized || (intent.getBooleanExtra(SKIP_AUTHENTICATION, false) && azuIsInternal())) {
            azuAuthorized = true
            initContinue()
        } else {
            azuCheckLocked(mPath) { success ->
                if (success) {
                    azuAuthorized = true
                    initContinue()
                } else {
                    finish()
                }
            }
        }
    }

    /** 這個 Intent 是相簿自己開的（帶了綁定這個檔的代號；轉向後照存下來的狀態） */
    private fun azuIsInternal(): Boolean =
        azuInternalIntent && (azuInternalPath == null || org.fossify.commons.helpers.AzuInternalPass.samePath(azuInternalPath, mPath))

    /** 上鎖資料夾（含上層、含換寫法的路徑）和上鎖的回收桶都要先過密碼 */
    private fun azuCheckLocked(path: String, callback: (Boolean) -> Unit) {
        azuHandleLockedFilePath(path) { ok ->
            when {
                !ok -> callback(false)
                path.startsWith(recycleBinPath) || org.fossify.commons.helpers.AzuPathKey.isInside(path, recycleBinPath) ||
                    intent.getBooleanExtra(SHOW_RECYCLE_BIN, false) -> handleLockedFolderOpening(RECYCLE_BIN, callback)
                else -> callback(true)
            }
        }
    }

    private fun initContinue() {
        if (intent.extras?.containsKey(IS_VIEW_INTENT) == true) {
            if (isShowHiddenFlagNeeded()) {
                if (!config.isHiddenPasswordProtectionOn) {
                    config.temporarilyShowHidden = true
                }
            }

            config.isThirdPartyIntent = true
        }

        val isShowingFavorites = intent.getBooleanExtra(SHOW_FAVORITES, false)
        val isShowingRecycleBin = intent.getBooleanExtra(SHOW_RECYCLE_BIN, false)
        val azuVirtual = intent.getStringExtra(org.fossify.gallery.azu.AzuVirtualFolders.EXTRA_DIRECTORY) // Azu 相簿：最近編輯、去年今天
        mDirectory = when {
            isShowingFavorites -> FAVORITES
            isShowingRecycleBin -> RECYCLE_BIN
            org.fossify.gallery.azu.AzuVirtualFolders.isVirtual(azuVirtual) -> azuVirtual!!
            else -> mPath.getParentPath()
        }
        binding.mediumViewerToolbar.title = mPath.getFilenameFromPath()

        binding.viewPager.onGlobalLayout {
            if (!isDestroyed) {
                if (mMediaFiles.isNotEmpty()) {
                    gotMedia(mMediaFiles as ArrayList<ThumbnailItem>, refetchViewPagerPosition = true)
                    checkSlideshowOnEnter()
                }
            }
        }

        // show the selected image asap, while loading the rest in the background to allow swiping between them. Might be needed at third party intents
        if (mMediaFiles.isEmpty() && mPath.isNotEmpty() && mDirectory != FAVORITES) {
            val filename = mPath.getFilenameFromPath()
            val folder = mPath.getParentPath()
            val type = getTypeFromPath(mPath)
            val medium = Medium(null, filename, mPath, folder, 0, 0, 0, type, 0, false, 0L, 0L)
            mMediaFiles.add(medium)
            gotMedia(mMediaFiles as ArrayList<ThumbnailItem>, refetchViewPagerPosition = true)
        }

        refreshViewPager(true)
        binding.viewPager.offscreenPageLimit = 2

        if (config.blackBackground) {
            binding.fragmentHolder.background = Color.BLACK.toDrawable()
            binding.viewPager.background = Color.BLACK.toDrawable()
        }

        if (config.hideSystemUI) {
            binding.viewPager.onGlobalLayout {
                Handler().postDelayed({
                    fragmentClicked()
                }, HIDE_SYSTEM_UI_DELAY)
            }
        }

        if (
            intent.action == "com.android.camera.action.REVIEW"
            || intent.action == MediaStore.ACTION_REVIEW
        ) {
            ensureBackgroundThread {
                if (mediaDB.getMediaFromPath(mPath).isEmpty()) {
                    val filename = mPath.getFilenameFromPath()
                    val parent = mPath.getParentPath()
                    val type = getTypeFromPath(mPath)
                    val isFavorite = favoritesDB.isFavorite(mPath)
                    val duration = if (type == TYPE_VIDEOS) getDuration(mPath) ?: 0 else 0
                    // Azu 相簿：原版用「現在」，沒掃描過的舊照片會被記成今天拍的；改照檔案時間、App 記的、媒體庫的拍攝日期
                    val savedTaken = try {
                        dateTakensDB.getDateTakenOf(mPath)?.taken ?: 0L
                    } catch (ignored: Exception) {
                        0L
                    }
                    val (modified, taken) = org.fossify.gallery.azu.AzuMediaDates.forCache(File(mPath).lastModified(), savedTaken, getFileDateTaken(mPath))
                    val medium = Medium(null, filename, mPath, parent, modified, taken, File(mPath).length(), type, duration, isFavorite, 0, 0L)
                    mediaDB.insert(medium)
                }
            }
        }
    }

    private fun getTypeFromPath(path: String): Int {
        return when {
            path.isVideoFast() -> TYPE_VIDEOS
            path.isGif() -> TYPE_GIFS
            path.isSvg() -> TYPE_SVGS
            path.isRawFast() -> TYPE_RAWS
            path.isPortrait() -> TYPE_PORTRAITS
            else -> TYPE_IMAGES
        }
    }

    private fun initBottomActions() {
        initBottomActionButtons()
        initBottomActionsLayout()
    }

    private fun initFavorites() {
        ensureBackgroundThread {
            mFavoritePaths = getFavoritePaths()
        }
    }

    private fun setupOrientation() {
        if (!mIsOrientationLocked) {
            if (config.screenRotation == ROTATE_BY_DEVICE_ROTATION) {
                requestedOrientation = SCREEN_ORIENTATION_SENSOR
            } else if (config.screenRotation == ROTATE_BY_SYSTEM_SETTING) {
                requestedOrientation = SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    private fun updatePagerItems(media: MutableList<Medium>) {
        val pagerAdapter = MyPagerAdapter(this, supportFragmentManager, media)
        if (!isDestroyed) {
            pagerAdapter.shouldInitFragment = mPos < 5
            binding.viewPager.apply {
                // must remove the listener before changing adapter, otherwise it might cause `mPos` to be set to 0
                removeOnPageChangeListener(this@ViewPagerActivity)
                adapter = pagerAdapter
                pagerAdapter.shouldInitFragment = true
                addOnPageChangeListener(this@ViewPagerActivity)
                currentItem = mPos
            }
        }
    }

    private fun checkSlideshowOnEnter() {
        if (intent.getBooleanExtra(SLIDESHOW_START_ON_ENTER, false)) {
            initSlideshow()
        }
    }

    private fun initSlideshow() {
        SlideshowDialog(this) {
            startSlideshow()
        }
    }

    private fun startSlideshow() {
        if (getMediaForSlideshow()) {
            binding.viewPager.onGlobalLayout {
                if (!isDestroyed) {
                    if (config.slideshowAnimation == SLIDESHOW_ANIMATION_FADE) {
                        binding.viewPager.setPageTransformer(false, FadePageTransformer())
                    }

                    hideSystemUI()
                    if (!mIsFullScreen) {
                        mIsFullScreen = true
                        fullscreenToggled()
                    }
                    mRandomSlideshowStopped = false
                    mSlideshowInterval = config.slideshowInterval
                    mSlideshowMoveBackwards = config.slideshowMoveBackwards
                    mIsSlideshowActive = true
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    // Azu 相簿：說清楚投影片開始了、怎麼停（不然點一下圖片就停了也不知道）
                    toast(getString(R.string.azu_slideshow_started, mSlideshowInterval), Toast.LENGTH_LONG)
                    scheduleSwipe()
                }
            }
        }
    }

    private fun goToNextMedium(forward: Boolean) {
        val oldPosition = binding.viewPager.currentItem
        val newPosition = if (forward) oldPosition + 1 else oldPosition - 1
        if (newPosition == -1 || newPosition > binding.viewPager.adapter!!.count - 1) {
            slideshowEnded(forward)
        } else {
            binding.viewPager.setCurrentItem(newPosition, false)
        }
    }

    private fun animatePagerTransition(forward: Boolean) {
        val oldPosition = binding.viewPager.currentItem
        val animator = ValueAnimator.ofInt(0, binding.viewPager.width)
        animator.addListener(object : Animator.AnimatorListener {
            override fun onAnimationEnd(animation: Animator) {
                if (binding.viewPager.isFakeDragging) {
                    try {
                        binding.viewPager.endFakeDrag()
                    } catch (ignored: Exception) {
                        stopSlideshow()
                    }

                    if (binding.viewPager.currentItem == oldPosition) {
                        slideshowEnded(forward)
                    }
                }
            }

            override fun onAnimationCancel(animation: Animator) {
                binding.viewPager.endFakeDrag()
            }

            override fun onAnimationStart(animation: Animator) {}

            override fun onAnimationRepeat(animation: Animator) {}
        })

        if (config.slideshowAnimation == SLIDESHOW_ANIMATION_SLIDE) {
            animator.interpolator = DecelerateInterpolator()
            animator.duration = SLIDESHOW_SLIDE_DURATION
        } else {
            animator.duration = SLIDESHOW_FADE_DURATION
        }

        animator.addUpdateListener(object : ValueAnimator.AnimatorUpdateListener {
            var oldDragPosition = 0
            override fun onAnimationUpdate(animation: ValueAnimator) {
                if (binding.viewPager.isFakeDragging == true) {
                    val dragPosition = animation.animatedValue as Int
                    val dragOffset = dragPosition - oldDragPosition
                    oldDragPosition = dragPosition
                    try {
                        binding.viewPager.fakeDragBy(dragOffset * (if (forward) -1f else 1f))
                    } catch (e: Exception) {
                        stopSlideshow()
                    }
                }
            }
        })

        binding.viewPager.beginFakeDrag()
        animator.start()
    }

    private fun slideshowEnded(forward: Boolean) {
        if (config.loopSlideshow) {
            if (forward) {
                binding.viewPager.setCurrentItem(0, false)
            } else {
                binding.viewPager.setCurrentItem(binding.viewPager.adapter!!.count - 1, false)
            }
        } else {
            stopSlideshow(showHint = false)
            toast(R.string.slideshow_ended)
        }
    }

    private fun stopSlideshow(showHint: Boolean = true) {
        if (mIsSlideshowActive) {
            // Azu 相簿：投影片停下來時說一聲（播完的那次另外有「投影片結束」）
            if (showHint) toast(R.string.azu_slideshow_stopped)
            binding.viewPager.setPageTransformer(false, DefaultPageTransformer())
            mIsSlideshowActive = false
            showSystemUI()
            mSlideshowHandler.removeCallbacksAndMessages(null)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            mAreSlideShowMediaVisible = false

            if (config.slideshowRandomOrder) {
                mRandomSlideshowStopped = true
            }
        }
    }

    private fun scheduleSwipe() {
        mSlideshowHandler.removeCallbacksAndMessages(null)
        if (mIsSlideshowActive) {
            if (getCurrentMedium()!!.isImage() || getCurrentMedium()!!.isGIF() || getCurrentMedium()!!.isPortrait()) {
                mSlideshowHandler.postDelayed({
                    if (mIsSlideshowActive && !isDestroyed) {
                        swipeToNextMedium()
                    }
                }, mSlideshowInterval * 1000L)
            } else {
                (getCurrentFragment() as? VideoFragment)!!.playVideo()
            }
        }
    }

    private fun swipeToNextMedium() {
        if (config.slideshowAnimation == SLIDESHOW_ANIMATION_NONE) {
            goToNextMedium(!mSlideshowMoveBackwards)
        } else {
            animatePagerTransition(!mSlideshowMoveBackwards)
        }
    }

    private fun getMediaForSlideshow(): Boolean {
        mSlideshowMedia = mMediaFiles.filter {
            it.isImage() || it.isPortrait() || (config.slideshowIncludeVideos && it.isVideo() || (config.slideshowIncludeGIFs && it.isGIF()))
        }.toMutableList()

        if (config.slideshowRandomOrder) {
            mSlideshowMedia.shuffle()
            mPos = 0
        } else {
            mPath = getCurrentPath()
            mPos = getPositionInList(mSlideshowMedia)
        }

        return if (mSlideshowMedia.isEmpty()) {
            toast(R.string.no_media_for_slideshow)
            false
        } else {
            updatePagerItems(mSlideshowMedia)
            mAreSlideShowMediaVisible = true
            true
        }
    }

    private fun moveFileTo() {
        handleDeletePasswordProtection {
            checkMediaManagementAndCopy(false)
        }
    }

    private fun checkMediaManagementAndCopy(isCopyOperation: Boolean) {
        handleMediaManagementPrompt {
            copyMoveTo(isCopyOperation)
        }
    }

    private fun copyMoveTo(isCopyOperation: Boolean) {
        val currPath = getCurrentPath()
        if (!isCopyOperation && currPath.startsWith(recycleBinPath)) {
            toast(org.fossify.commons.R.string.moving_recycle_bin_items_disabled, Toast.LENGTH_LONG)
            return
        }

        val fileDirItems = arrayListOf(FileDirItem(currPath, currPath.getFilenameFromPath()))
        tryCopyMoveFilesTo(fileDirItems, isCopyOperation) { _, _ ->
            // Azu 相簿（12/25）：不再跑 fixDateTaken；拍攝時間由 rescanPaths 放回來源原本的值。
            // App 日期表、收藏、標籤跟著實際的目的路徑走（保留兩者改過名的），用動作前讀好的來源日期紀錄：
            // 都在 tryCopyMoveFilesTo 裡做（azu27 第五輪 Codex 第 19 項：畫面關掉了也照做），這裡只重新整理畫面
            config.tempFolderPath = ""
            if (!isCopyOperation) {
                refreshViewPager()
            }
        }
    }

    private fun toggleFileVisibility(hide: Boolean, callback: (() -> Unit)? = null) {
        toggleFileVisibility(getCurrentPath(), hide) {
            val newFileName = it.getFilenameFromPath()
            binding.mediumViewerToolbar.title = newFileName

            getCurrentMedium()!!.apply {
                name = newFileName
                path = it
                getCurrentMedia()[mPos] = this
            }

            refreshMenuItems()
            callback?.invoke()
        }
    }

    private fun rotateImage(degrees: Int) {
        val currentPath = getCurrentPath()
        if (needsStupidWritePermissions(currentPath)) {
            handleSAFDialog(currentPath) {
                if (it) {
                    rotateBy(degrees)
                }
            }
        } else {
            rotateBy(degrees)
        }
    }

    private fun rotateBy(degrees: Int) {
        getCurrentPhotoFragment()?.rotateImageViewBy(degrees)
        refreshMenuItems()
    }

    private fun toggleOrientation(orientation: Int) {
        requestedOrientation = orientation
        mIsOrientationLocked = orientation != SCREEN_ORIENTATION_UNSPECIFIED
        refreshMenuItems()
    }

    private fun getChangeOrientationIcon(): Int {
        return if (mIsOrientationLocked) {
            if (requestedOrientation == SCREEN_ORIENTATION_PORTRAIT) {
                org.fossify.commons.R.drawable.ic_orientation_portrait_vector
            } else {
                org.fossify.commons.R.drawable.ic_orientation_landscape_vector
            }
        } else {
            org.fossify.commons.R.drawable.ic_orientation_auto_vector
        }
    }

    private fun saveImageAs() {
        val currPath = getCurrentPath()
        // Azu 相簿：存不回原格式的（HEIC、AVIF、會動的圖…）預設另存成 .jpg 副本，原檔不動
        val canRewrite = currPath.isJpg() || org.fossify.gallery.azu.AzuSafeWrite.canRewriteInPlace(currPath)
        val proposed = if (canRewrite) currPath else currPath.substringBeforeLast('.') + ".jpg"
        SaveAsDialog(this, proposed, !canRewrite) {
            val newPath = it
            handleSAFDialog(it) {
                if (!it) {
                    return@handleSAFDialog
                }

                toast(org.fossify.commons.R.string.saving)
                ensureBackgroundThread {
                    val photoFragment = getCurrentPhotoFragment() ?: return@ensureBackgroundThread
                    // 存好的提示由 saveRotatedImageToFile 說（修改時間沒改成要照實說，azu27 第六輪 Codex 第 9 項）
                    saveRotatedImageToFile(currPath, newPath, photoFragment.mCurrentRotationDegrees, true, savedToast = true) {
                        getCurrentPhotoFragment()?.mCurrentRotationDegrees = 0
                        refreshMenuItems()
                    }
                }
            }
        }
    }

    private fun createShortcut() {
        val manager = getSystemService(ShortcutManager::class.java)
        if (manager.isRequestPinShortcutSupported) {
            val medium = getCurrentMedium() ?: return
            val path = medium.path
            val drawable = resources.getDrawable(R.drawable.shortcut_image).mutate()
            getShortcutImage(path, drawable) {
                val intent = Intent(this, ViewPagerActivity::class.java).apply {
                    putExtra(PATH, path)
                    putExtra(SHOW_ALL, config.showAll)
                    putExtra(SHOW_FAVORITES, path == FAVORITES)
                    putExtra(SHOW_RECYCLE_BIN, path == RECYCLE_BIN)
                    action = Intent.ACTION_VIEW
                    flags = flags or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }

                val shortcut = ShortcutInfo.Builder(this, path)
                    .setShortLabel(medium.name)
                    .setIcon(Icon.createWithBitmap(drawable.convertToBitmap()))
                    .setIntent(intent)
                    .build()

                manager.requestPinShortcut(shortcut, null)
            }
        }
    }

    private fun getCurrentPhotoFragment() = getCurrentFragment() as? PhotoFragment

    private fun getPortraitPath() = intent.getStringExtra(PORTRAIT_PATH) ?: ""

    private fun isShowHiddenFlagNeeded(): Boolean {
        val file = File(mPath)
        if (file.isHidden) {
            return true
        }

        var parent = file.parentFile ?: return false
        while (true) {
            if (parent.isHidden || parent.list()?.any { it.startsWith(NOMEDIA) } == true) {
                return true
            }

            if (parent.absolutePath == "/") {
                break
            }
            parent = parent.parentFile ?: return false
        }

        return false
    }

    private fun getCurrentFragment() = (binding.viewPager.adapter as? MyPagerAdapter)?.getCurrentFragment(binding.viewPager.currentItem)

    private fun showProperties() {
        if (getCurrentMedium() != null) {
            PropertiesDialog(this, getCurrentPath(), false)
        }
    }

    private fun initBottomActionsLayout() {
        if (config.bottomActions) {
            binding.bottomActions.root.beVisible()
        } else {
            binding.bottomActions.root.beGone()
        }
    }

    private fun initBottomActionButtons() {
        val currentMedium = getCurrentMedium()
        val visibleBottomActions = if (config.bottomActions) config.visibleBottomActions else 0
        binding.bottomActions.bottomFavorite.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_TOGGLE_FAVORITE != 0 && currentMedium?.getIsInRecycleBin() == false)
        binding.bottomActions.bottomFavorite.setOnLongClickListener { toast(R.string.toggle_favorite); true }
        binding.bottomActions.bottomFavorite.setOnClickListener {
            toggleFavorite()
        }

        // Azu 相簿：標籤
        binding.bottomActions.bottomAzuTags.beVisibleIf(
            visibleBottomActions and org.fossify.gallery.helpers.BOTTOM_ACTION_AZU_TAGS != 0 && currentMedium?.getIsInRecycleBin() == false
        )
        binding.bottomActions.bottomAzuTags.setOnLongClickListener { toast(R.string.azu_tags); true }
        binding.bottomActions.bottomAzuTags.setOnClickListener {
            org.fossify.gallery.azu.AzuTags.showEditDialog(this, listOf(getCurrentPath()))
        }

        binding.bottomActions.bottomEdit.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_EDIT != 0 && currentMedium?.isSVG() == false && currentMedium?.getIsInRecycleBin() == false)
        binding.bottomActions.bottomEdit.setOnLongClickListener { toast(R.string.edit); true }
        binding.bottomActions.bottomEdit.setOnClickListener {
            openEditor(getCurrentPath())
        }

        binding.bottomActions.bottomShare.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_SHARE != 0)
        binding.bottomActions.bottomShare.setOnLongClickListener { toast(org.fossify.commons.R.string.share); true }
        binding.bottomActions.bottomShare.setOnClickListener {
            shareMediumPath(getCurrentPath())
        }

        binding.bottomActions.bottomDelete.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_DELETE != 0)
        binding.bottomActions.bottomDelete.setOnLongClickListener { toast(org.fossify.commons.R.string.delete); true }
        binding.bottomActions.bottomDelete.setOnClickListener {
            checkDeleteConfirmation()
        }

        binding.bottomActions.bottomRotate.beVisibleIf(config.visibleBottomActions and BOTTOM_ACTION_ROTATE != 0 && getCurrentMedium()?.isImage() == true && getCurrentMedium()?.getIsInRecycleBin() == false)
        binding.bottomActions.bottomRotate.setOnLongClickListener { toast(R.string.rotate); true }
        binding.bottomActions.bottomRotate.setOnClickListener {
            rotateImage(90)
        }

        binding.bottomActions.bottomProperties.applyColorFilter(Color.WHITE)
        binding.bottomActions.bottomProperties.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_PROPERTIES != 0)
        binding.bottomActions.bottomProperties.setOnLongClickListener { toast(org.fossify.commons.R.string.properties); true }
        binding.bottomActions.bottomProperties.setOnClickListener {
            showProperties()
        }

        binding.bottomActions.bottomChangeOrientation.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_CHANGE_ORIENTATION != 0)
        binding.bottomActions.bottomChangeOrientation.setOnLongClickListener { toast(R.string.change_orientation); true }
        binding.bottomActions.bottomChangeOrientation.setOnClickListener {
            requestedOrientation = when (requestedOrientation) {
                SCREEN_ORIENTATION_PORTRAIT -> SCREEN_ORIENTATION_LANDSCAPE
                SCREEN_ORIENTATION_LANDSCAPE -> SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> SCREEN_ORIENTATION_UNSPECIFIED
                else -> SCREEN_ORIENTATION_PORTRAIT
            }
            mIsOrientationLocked = requestedOrientation != SCREEN_ORIENTATION_UNSPECIFIED
            updateBottomActionIcons(currentMedium)
        }

        binding.bottomActions.bottomSlideshow.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_SLIDESHOW != 0)
        binding.bottomActions.bottomSlideshow.setOnLongClickListener { toast(R.string.slideshow); true }
        binding.bottomActions.bottomSlideshow.setOnClickListener {
            initSlideshow()
        }

        binding.bottomActions.bottomShowOnMap.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_SHOW_ON_MAP != 0)
        binding.bottomActions.bottomShowOnMap.setOnLongClickListener { toast(R.string.show_on_map); true }
        binding.bottomActions.bottomShowOnMap.setOnClickListener {
            showFileOnMap(getCurrentPath())
        }

        binding.bottomActions.bottomToggleFileVisibility.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_TOGGLE_VISIBILITY != 0)
        binding.bottomActions.bottomToggleFileVisibility.setOnLongClickListener {
            toast(if (currentMedium?.isHidden() == true) org.fossify.commons.R.string.unhide else org.fossify.commons.R.string.hide); true
        }

        binding.bottomActions.bottomToggleFileVisibility.setOnClickListener {
            currentMedium?.apply {
                toggleFileVisibility(!isHidden()) {
                    updateBottomActionIcons(currentMedium)
                }
            }
        }

        binding.bottomActions.bottomRename.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_RENAME != 0 && currentMedium?.getIsInRecycleBin() == false)
        binding.bottomActions.bottomRename.setOnLongClickListener { toast(org.fossify.commons.R.string.rename); true }
        binding.bottomActions.bottomRename.setOnClickListener {
            checkMediaManagementAndRename()
        }

        binding.bottomActions.bottomSetAs.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_SET_AS != 0 && currentMedium?.getIsInRecycleBin() == false)
        binding.bottomActions.bottomSetAs.setOnLongClickListener { toast(org.fossify.commons.R.string.set_as); true }
        binding.bottomActions.bottomSetAs.setOnClickListener {
            setAs(getCurrentPath())
        }

        binding.bottomActions.bottomCopy.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_COPY != 0)
        binding.bottomActions.bottomCopy.setOnLongClickListener { toast(org.fossify.commons.R.string.copy); true }
        binding.bottomActions.bottomCopy.setOnClickListener {
            checkMediaManagementAndCopy(true)
        }

        binding.bottomActions.bottomMove.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_MOVE != 0)
        binding.bottomActions.bottomMove.setOnLongClickListener { toast(org.fossify.commons.R.string.move); true }
        binding.bottomActions.bottomMove.setOnClickListener {
            moveFileTo()
        }

        binding.bottomActions.bottomResize.beVisibleIf(visibleBottomActions and BOTTOM_ACTION_RESIZE != 0 && currentMedium?.isImage() == true && currentMedium?.getIsInRecycleBin() == false)
        binding.bottomActions.bottomResize.setOnLongClickListener { toast(org.fossify.commons.R.string.resize); true }
        binding.bottomActions.bottomResize.setOnClickListener {
            resizeImage()
        }
    }

    private fun updateBottomActionIcons(medium: Medium?) {
        if (medium == null) {
            return
        }

        val favoriteIcon =
            if (medium.isFavorite) org.fossify.commons.R.drawable.ic_star_vector else org.fossify.commons.R.drawable.ic_star_outline_vector
        binding.bottomActions.bottomFavorite.setImageResource(favoriteIcon)

        val hideIcon =
            if (medium.isHidden()) org.fossify.commons.R.drawable.ic_unhide_vector else org.fossify.commons.R.drawable.ic_hide_vector
        binding.bottomActions.bottomToggleFileVisibility.setImageResource(hideIcon)

        binding.bottomActions.bottomRotate.beVisibleIf(config.visibleBottomActions and BOTTOM_ACTION_ROTATE != 0 && getCurrentMedium()?.isImage() == true && getCurrentMedium()?.getIsInRecycleBin() == false)
        binding.bottomActions.bottomChangeOrientation.setImageResource(getChangeOrientationIcon())
    }

    private fun toggleFavorite() {
        val medium = getCurrentMedium() ?: return
        medium.isFavorite = !medium.isFavorite
        ensureBackgroundThread {
            updateFavorite(medium.path, medium.isFavorite)
            if (medium.isFavorite) {
                mFavoritePaths.add(medium.path)
            } else {
                mFavoritePaths.remove(medium.path)
            }

            runOnUiThread {
                refreshMenuItems()
            }
        }
    }

    private fun printFile() {
        sendPrintIntent(getCurrentPath())
    }

    private fun sendPrintIntent(path: String) {
        val printHelper = PrintHelper(this)
        printHelper.scaleMode = PrintHelper.SCALE_MODE_FIT
        printHelper.orientation = SCREEN_ORIENTATION_PORTRAIT

        try {
            val resolution = path.getImageResolution(this)
            if (resolution == null) {
                toast(org.fossify.commons.R.string.unknown_error_occurred)
                return
            }

            var requestedWidth = resolution.x
            var requestedHeight = resolution.y

            if (requestedWidth >= MAX_PRINT_SIDE_SIZE) {
                requestedHeight = (requestedHeight / (requestedWidth / MAX_PRINT_SIDE_SIZE.toFloat())).toInt()
                requestedWidth = MAX_PRINT_SIDE_SIZE
            } else if (requestedHeight >= MAX_PRINT_SIDE_SIZE) {
                requestedWidth = (requestedWidth / (requestedHeight / MAX_PRINT_SIDE_SIZE.toFloat())).toInt()
                requestedHeight = MAX_PRINT_SIDE_SIZE
            }

            val options = RequestOptions()
                .skipMemoryCache(true)
                .diskCacheStrategy(DiskCacheStrategy.NONE)

            Glide.with(this)
                .asBitmap()
                .load(path)
                .apply(options)
                .listener(object : RequestListener<Bitmap> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Bitmap>, isFirstResource: Boolean): Boolean {
                        showErrorToast(e?.localizedMessage ?: "")
                        return false
                    }

                    override fun onResourceReady(
                        bitmap: Bitmap,
                        model: Any,
                        target: Target<Bitmap>,
                        dataSource: DataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        printHelper.printBitmap(path.getFilenameFromPath(), bitmap)
                        return false
                    }
                }).submit(requestedWidth, requestedHeight)
        } catch (e: Exception) {
        }
    }

    private fun restoreFile() {
        restoreRecycleBinPath(getCurrentPath()) {
            refreshViewPager()
        }
    }

    private fun resizeImage() {
        val oldPath = getCurrentPath()
        launchResizeImageDialog(oldPath)
    }

    private fun copyImageToClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java) as ClipboardManager

        val imagePath = getCurrentMedium()?.path ?: return
        // 點子 12/25 A2：跟分享一樣照設定去掉位置，複製的是去好位置的複本（原檔不動）
        org.fossify.gallery.azu.AzuShareClean.prepare(this, arrayListOf(imagePath)) { paths ->
            val uri = getFinalUriFromPath(paths.first(), BuildConfig.APPLICATION_ID) ?: return@prepare
            clipboard.setPrimaryClip(ClipData.newUri(contentResolver, "Image", uri))
            // Android 13 起系統自己會跳「已複製」，舊版才自己說
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) toast(org.fossify.gallery.R.string.azu_copied_to_clipboard)
        }
    }

    private fun checkDeleteConfirmation() {
        if (getCurrentMedium() == null) {
            return
        }

        handleMediaManagementPrompt {
            if (config.isDeletePasswordProtectionOn) {
                handleDeletePasswordProtection {
                    deleteConfirmed(config.tempSkipRecycleBin)
                }
            } else if (config.tempSkipDeleteConfirmation || config.skipDeleteConfirmation) {
                deleteConfirmed(config.tempSkipRecycleBin)
            } else {
                askConfirmDelete()
            }
        }
    }

    private fun askConfirmDelete() {
        val fileDirItem = getCurrentMedium()?.toFileDirItem() ?: return
        val size = fileDirItem.getProperSize(this, countHidden = true).formatSize()
        val filename = "\"${getCurrentPath().getFilenameFromPath()}\""
        val filenameAndSize = "$filename ($size)"
        val isInRecycleBin = getCurrentMedium()!!.getIsInRecycleBin()

        // 12/30 審查（Opus 3）：不會放進回收桶的（回收桶關掉、在回收桶裡刪）問句講明永久刪除、救不回來
        val baseString = org.fossify.gallery.azu.AzuDeleteWording.questionRes(
            org.fossify.gallery.azu.AzuDeleteWording.kind(config.useRecycleBin, config.tempSkipRecycleBin, isInRecycleBin)
        )

        val message = String.format(resources.getString(baseString), filenameAndSize)
        val showSkipRecycleBinOption = config.useRecycleBin && !isInRecycleBin

        // 12/30 走查：勾「略過回收桶」時問句換成永久刪除、救不回來
        val skipMessage = String.format(resources.getString(R.string.azu_delete_permanently_confirmation), filenameAndSize)
        DeleteWithRememberDialog(this, message, showSkipRecycleBinOption, skipMessage) { remember, skipRecycleBin ->
            config.tempSkipDeleteConfirmation = remember

            if (remember) {
                config.tempSkipRecycleBin = skipRecycleBin
            }

            deleteConfirmed(skipRecycleBin)
        }
    }

    private fun deleteConfirmed(skipRecycleBin: Boolean) {
        val currentMedium = getCurrentMedium()
        val path = currentMedium?.path ?: return
        if (getIsPathDirectory(path) || !path.isMediaFile()) {
            return
        }

        val fileDirItem = currentMedium.toFileDirItem()
        if (config.useRecycleBin && !skipRecycleBin && !getCurrentMedium()!!.getIsInRecycleBin()) {
            checkManageMediaOrHandleSAFDialogSdk30(fileDirItem.path) {
                if (!it) {
                    return@checkManageMediaOrHandleSAFDialogSdk30
                }

                // azu27 第五輪（Codex 第 14 項）：先記下刪之前的清單（同樣的順序），沒丟成的時候照原樣放回去
                val before = ArrayList(mMediaFiles)
                mIgnoredPaths.add(fileDirItem.path)
                val media = mMediaFiles.filter { !mIgnoredPaths.contains(it.path) } as ArrayList<Medium>
                if (media.isNotEmpty()) {
                    runOnUiThread {
                        refreshUI(media, false)
                    }
                }

                if (media.size == 1) {
                    onPageSelected(0)
                }

                // azu27 第五輪（Codex 第 5、14 項）：丟回收桶、刪原檔、結算一次做完（azuTrashPaths 刪完逐張核對）
                azuTrashPaths(listOf(path)) { gone, _ ->
                    mIgnoredPaths.remove(fileDirItem.path)
                    val deleted = path in gone
                    if (!deleted) {
                        // 沒丟成（查不到拍攝日期、同名舊檔移不開、系統刪除確認按取消…）不能當成刪掉了：
                        // 照片放回畫面、停回那一張，不提供「復原」（原因 azuTrashPaths 已經提示）
                        azuPutBack(path, before)
                        return@azuTrashPaths
                    }
                    if (media.isEmpty()) {
                        deleteDirectoryIfEmpty()
                        finish()
                    } else {
                        // 點子 12/25 B3：丟進回收桶後幾秒內可以按「復原」
                        org.fossify.gallery.azu.AzuUndoBin.offer(this, binding.root, listOf(path)) { refreshViewPager() }
                    }
                }
            }
        } else {
            handleDeletion(fileDirItem)
        }
    }

    /**
     * azu27 第五輪（Codex 第 14 項）：丟回收桶沒成功：解除忽略，照刪之前的清單（同樣的順序，隨機排序也一樣）放回去、停回那一張。
     * 原本只跳「發生未知錯誤」，照片一直被畫面藏著；隨機排序時 refreshViewPager 也不會重新抓清單。
     */
    private fun azuPutBack(path: String, before: List<Medium>) {
        if (isDestroyed) return
        mIgnoredPaths.remove(path)
        val media = before.filter { !mIgnoredPaths.contains(it.path) } as ArrayList<Medium>
        if (media.isEmpty()) return
        refreshUI(media, false)
        val index = media.indexOfFirst { it.path == path }
        if (index >= 0 && index != binding.viewPager.currentItem) binding.viewPager.currentItem = index
        val isRandomSorting = config.getFolderSorting(mDirectory) and SORT_BY_RANDOM != 0
        if (!isRandomSorting) refreshViewPager()
    }

    private fun handleDeletion(fileDirItem: FileDirItem) {
        // azu27 第五輪（Codex 第 3 項）：回收桶裡剛抄進來、原檔還在等刪的那一份不能在這裡永久刪掉
        // azu27 第七輪（Claude 小問題 5）：講一聲為什麼沒反應（原本直接不動）
        if (org.fossify.gallery.azu.AzuTrashLock.isPending(fileDirItem.path)) {
            // azu27 第八輪（Codex 第 28 項、Claude 建議修 1）：照實際的原因講（要等、要重新開機、要給權限、整個暫停），用對話框
            val azuPath = fileDirItem.path
            ensureBackgroundThread { org.fossify.gallery.azu.AzuTrashWhy.tell(applicationContext, listOf(azuPath)) }
            return
        }
        checkManageMediaOrHandleSAFDialogSdk30(fileDirItem.path) {
            if (!it) {
                return@checkManageMediaOrHandleSAFDialogSdk30
            }

            // azu27 第六輪（第五輪 Codex 第 14 項剩下的）：先記下刪之前的清單，刪不掉的照原樣放回去
            val before = ArrayList(mMediaFiles)
            mIgnoredPaths.add(fileDirItem.path)
            val media = mMediaFiles.filter { !mIgnoredPaths.contains(it.path) } as ArrayList<Medium>
            if (media.isNotEmpty()) {
                runOnUiThread {
                    refreshUI(media, false)
                }
            }

            if (media.size == 1) {
                onPageSelected(0)
            }

            tryDeleteFileDirItem(fileDirItem, false, true) { ok ->
                mIgnoredPaths.remove(fileDirItem.path)
                // 永久刪除沒成功（刪不掉、系統確認按取消）不能當成刪掉了：照片放回畫面、停回那一張、照實說
                // （原本不管結果，照片一直被畫面藏著；資料庫紀錄也照刪，見 tryDeleteFileDirItem）
                if (!ok && getDoesFilePathExist(fileDirItem.path)) {
                    azuPutBack(fileDirItem.path, before)
                    toast(getString(R.string.azu_delete_forever_kept, 1), Toast.LENGTH_LONG)
                    return@tryDeleteFileDirItem
                }
                if (media.isEmpty()) {
                    deleteDirectoryIfEmpty()
                    finish()
                }
            }
        }
    }

    private fun isDirEmpty(media: ArrayList<Medium>): Boolean {
        return if (media.isEmpty()) {
            deleteDirectoryIfEmpty()
            finish()
            true
        } else {
            false
        }
    }

    private fun checkMediaManagementAndRename() {
        handleMediaManagementPrompt {
            renameFile()
        }
    }

    private fun renameFile() {
        val oldPath = getCurrentPath()

        val isSDOrOtgRootFolder = isAStorageRootFolder(oldPath.getParentPath()) && !oldPath.startsWith(internalStoragePath)
        if (isRPlus() && isSDOrOtgRootFolder && !isExternalStorageManager()) {
            toast(org.fossify.commons.R.string.rename_in_sd_card_system_restriction, Toast.LENGTH_LONG)
            return
        }

        RenameItemDialog(this, oldPath) {
            getCurrentMedia().getOrNull(mPos)?.apply {
                path = it
                name = it.getFilenameFromPath()
            }

            ensureBackgroundThread {
                updateDBMediaPath(oldPath, it)
            }
            updateActionbarTitle()
            refreshMenuItems()   // Azu 相簿：改名後「復原成原始照片」要照新檔名重新判斷
        }
    }

    private fun refreshViewPager(refetchPosition: Boolean = false) {
        val isRandomSorting = config.getFolderSorting(mDirectory) and SORT_BY_RANDOM != 0
        if (!isRandomSorting || isExternalIntent()) {
            GetMediaAsynctask(applicationContext, mDirectory, isPickImage = false, isPickVideo = false, showAll = mShowAll) {
                gotMedia(it, refetchViewPagerPosition = refetchPosition)
            }.execute()
        }
    }

    private fun gotMedia(thumbnailItems: ArrayList<ThumbnailItem>, ignorePlayingVideos: Boolean = false, refetchViewPagerPosition: Boolean = false) {
        val media = thumbnailItems.asSequence().filter {
            it is Medium && !mIgnoredPaths.contains(it.path)
        }.map { it as Medium }.toMutableList() as ArrayList<Medium>

        if (isDirEmpty(media) || media.hashCode() == mPrevHashcode) {
            return
        }

        val isPlaying = (getCurrentFragment() as? VideoFragment)?.mIsPlaying == true
        if (!ignorePlayingVideos && isPlaying && !isExternalIntent()) {
            return
        }

        refreshUI(media, refetchViewPagerPosition)
    }

    private fun refreshUI(media: ArrayList<Medium>, refetchViewPagerPosition: Boolean) {
        mPrevHashcode = media.hashCode()
        azuThumbKeysGen = org.fossify.gallery.azu.AzuThumbKeys.generation
        // Azu 相簿 12/25：重新讀清單時跟著「正在看的那張」走，不是只留第幾頁。
        // 覆蓋原檔後修改時間 +1 秒，照時間排序的順序會變，原本的位置會換成別張
        val inSlideshow = mAreSlideShowMediaVisible || mRandomSlideshowStopped
        val shownPath = if (inSlideshow) "" else mMediaFiles.getOrNull(mPos)?.path.orEmpty()
        mMediaFiles = media

        if (!refetchViewPagerPosition && mPos != -1 && shownPath.isNotEmpty()) {
            mPos = org.fossify.gallery.azu.AzuPagerPosition.follow(shownPath, media.map { it.path }, mPos)
        }

        if (refetchViewPagerPosition || mPos == -1) {
            mPos = getPositionInList(media)
            if (mPos == -1) {
                min(mPos, media.lastIndex)
            }
        }

        updateActionbarTitle()
        updatePagerItems(mMediaFiles.toMutableList())

        refreshMenuItems()
        checkOrientation()
        initBottomActions()
    }

    private fun getPositionInList(items: MutableList<Medium>): Int {
        mPos = 0
        for ((i, medium) in items.withIndex()) {
            val portraitPath = getPortraitPath()
            if (portraitPath != "") {
                val portraitPaths = File(portraitPath).parentFile?.list()
                if (portraitPaths != null) {
                    for (path in portraitPaths) {
                        if (medium.name == path) {
                            return i
                        }
                    }
                }
            } else if (medium.path.equals(mPath, true)) {
                return i
            }
        }
        return mPos
    }

    private fun deleteDirectoryIfEmpty() {
        if (config.deleteEmptyFolders) {
            val fileDirItem = FileDirItem(mDirectory, mDirectory.getFilenameFromPath(), File(mDirectory).isDirectory)
            if (!fileDirItem.isDownloadsFolder() && fileDirItem.isDirectory) {
                ensureBackgroundThread {
                    if (fileDirItem.getProperFileCount(this, true) == 0) {
                        tryDeleteFileDirItem(fileDirItem, true, true)
                        scanPathRecursively(mDirectory)
                    }
                }
            }
        }
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private fun checkOrientation() {
        if (!mIsOrientationLocked && config.screenRotation == ROTATE_BY_ASPECT_RATIO) {
            var flipSides = false
            try {
                val pathToLoad = getCurrentPath()
                val exif = ExifInterface(pathToLoad)
                val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, -1)
                flipSides = orientation == ExifInterface.ORIENTATION_ROTATE_90 || orientation == ExifInterface.ORIENTATION_ROTATE_270
            } catch (e: Exception) {
            }
            val resolution = applicationContext.getResolution(getCurrentPath()) ?: return
            val width = if (flipSides) resolution.y else resolution.x
            val height = if (flipSides) resolution.x else resolution.y
            if (width > height) {
                requestedOrientation = SCREEN_ORIENTATION_LANDSCAPE
            } else if (width < height) {
                requestedOrientation = SCREEN_ORIENTATION_PORTRAIT
            }
        }
    }

    override fun fragmentClicked() {
        mIsFullScreen = !mIsFullScreen
        checkSystemUI()
        fullscreenToggled()
    }

    override fun videoEnded(): Boolean {
        if (mIsSlideshowActive) {
            swipeToNextMedium()
        }
        return mIsSlideshowActive
    }

    override fun isSlideShowActive() = mIsSlideshowActive

    override fun isFullScreen() = mIsFullScreen

    override fun goToPrevItem() {
        binding.viewPager.setCurrentItem(binding.viewPager.currentItem - 1, false)
        checkOrientation()
    }

    override fun goToNextItem() {
        binding.viewPager.setCurrentItem(binding.viewPager.currentItem + 1, false)
        checkOrientation()
    }

    override fun launchViewVideoIntent(path: String) {
        hideKeyboard()
        ensureBackgroundThread {
            val newUri = getFinalUriFromPath(path, BuildConfig.APPLICATION_ID) ?: return@ensureBackgroundThread
            val mimeType = getUriMimeType(path, newUri)
            Intent().apply {
                action = Intent.ACTION_VIEW
                setDataAndType(newUri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(IS_FROM_GALLERY, true)
                putExtra(REAL_FILE_PATH, path)
                putExtra(SHOW_PREV_ITEM, binding.viewPager.currentItem != 0)
                putExtra(SHOW_NEXT_ITEM, binding.viewPager.currentItem != mMediaFiles.lastIndex)
                // 阿梓相簿：預設是相簿自己的播放頁接才放內部代號；外部播放器拿不到
                this@ViewPagerActivity.azuStampInternal(this, path, viaChooser = false)

                try {
                    startActivityForResult(this, REQUEST_VIEW_VIDEO)
                } catch (e: ActivityNotFoundException) {
                    if (!tryGenericMimeType(this, mimeType, newUri)) {
                        toast(org.fossify.commons.R.string.no_app_found)
                    }
                } catch (e: Exception) {
                    showErrorToast(e)
                }
            }
        }
    }

    private fun checkSystemUI() {
        if (mIsFullScreen) {
            hideSystemUI()
        } else {
            stopSlideshow()
            showSystemUI()
        }
    }

    private fun fullscreenToggled() {
        binding.viewPager.adapter?.let {
            (it as MyPagerAdapter).toggleFullscreen(mIsFullScreen)
            val newAlpha = if (mIsFullScreen) 0f else 1f
            binding.topShadow.animate().alpha(newAlpha).start()
            binding.bottomActions.root.animate().alpha(newAlpha).withStartAction {
                binding.bottomActions.root.beVisible()
            }.withEndAction {
                binding.bottomActions.root.beVisibleIf(newAlpha == 1f)
            }.start()

            binding.mediumViewerAppbar.animate().alpha(newAlpha).withStartAction {
                binding.mediumViewerAppbar.beVisible()
            }.withEndAction {
                binding.mediumViewerAppbar.beVisibleIf(newAlpha == 1f)
            }.start()
        }
    }

    private fun updateActionbarTitle() {
        runOnUiThread {
            val medium = getCurrentMedium()
            if (medium != null) {
                binding.mediumViewerToolbar.title = medium.path.getFilenameFromPath()
            }
        }
    }

    private fun getCurrentMedium(): Medium? {
        return if (getCurrentMedia().isEmpty() || mPos == -1) {
            null
        } else {
            getCurrentMedia()[min(mPos, getCurrentMedia().lastIndex)]
        }
    }

    private fun getCurrentMedia() = if (mAreSlideShowMediaVisible || mRandomSlideshowStopped) mSlideshowMedia else mMediaFiles

    private fun getCurrentPath() = getCurrentMedium()?.path ?: ""

    /** Azu 相簿：播放動態相片裡附的影片（另外存一份暫存檔，用內建播放器開；原本的照片不動） */
    private fun azuPlayMotionPhoto() {
        val path = getCurrentPath()
        ensureBackgroundThread {
            val video = org.fossify.gallery.azu.AzuMotionPhoto.extract(applicationContext, path)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (video == null) {
                    toast(R.string.azu_motion_failed)
                    refreshMenuItems() // 例如照片被編輯過、影片已經不在了：把播放鍵收起來
                } else {
                    launchGesturePlayer(video.path)
                }
            }
        }
    }

    override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {}

    override fun onPageSelected(position: Int) {
        if (mPos != position) {
            mPos = position
            updateActionbarTitle()
            refreshMenuItems()
            scheduleSwipe()
        }
    }

    override fun onPageScrollStateChanged(state: Int) {
        if (state == ViewPager.SCROLL_STATE_IDLE && getCurrentMedium() != null) {
            checkOrientation()
        }
    }

    private fun isExternalIntent(): Boolean {
        return !intent.getBooleanExtra(IS_FROM_GALLERY, false)
    }
}
