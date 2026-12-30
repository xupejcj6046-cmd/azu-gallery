package org.fossify.gallery.adapters

import org.fossify.gallery.azu.AzuCollageActivity
import org.fossify.gallery.azu.AzuOriginals
import org.fossify.gallery.azu.azuWarnBeforeHide
import org.fossify.gallery.azu.azuConfirmMoveItems
import org.fossify.gallery.azu.AZU_BULK_CONFIRM_COUNT
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.allViews
import com.bumptech.glide.Glide
import com.qtalk.recyclerviewfastscroller.RecyclerViewFastScroller
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.adapters.MyRecyclerViewAdapter
import org.fossify.commons.dialogs.PropertiesDialog
import org.fossify.commons.dialogs.RenameDialog
import org.fossify.commons.dialogs.RenameItemDialog
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.convertToBitmap
import org.fossify.commons.extensions.formatSize
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getOTGPublicPath
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.getTimeFormat
import org.fossify.commons.extensions.handleDeletePasswordProtection
import org.fossify.commons.extensions.hasOTGConnected
import org.fossify.commons.extensions.internalStoragePath
import org.fossify.commons.extensions.isAStorageRootFolder
import org.fossify.commons.extensions.isAccessibleWithSAFSdk30
import org.fossify.commons.extensions.isExternalStorageManager
import org.fossify.commons.extensions.isImageFast
import org.fossify.commons.extensions.isJpg
import org.fossify.commons.extensions.isPathOnOTG
import org.fossify.commons.extensions.isRestrictedWithSAFSdk30
import org.fossify.commons.extensions.needsStupidWritePermissions
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.FAVORITES
import org.fossify.commons.helpers.VIEW_TYPE_LIST
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isRPlus
import org.fossify.commons.helpers.sumByLong
import org.fossify.commons.models.FileDirItem
import org.fossify.commons.views.MyRecyclerView
import org.fossify.gallery.R
import org.fossify.gallery.activities.ViewPagerActivity
import org.fossify.gallery.databinding.PhotoItemGridBinding
import org.fossify.gallery.databinding.PhotoItemListBinding
import org.fossify.gallery.databinding.ThumbnailSectionBinding
import org.fossify.gallery.databinding.VideoItemGridBinding
import org.fossify.gallery.databinding.VideoItemListBinding
import org.fossify.gallery.dialogs.DeleteWithRememberDialog
import org.fossify.gallery.extensions.azuAskWriteFirst
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.fixDateTakenByUser
import org.fossify.gallery.extensions.getShortcutImage
import org.fossify.gallery.extensions.handleMediaManagementPrompt
import org.fossify.gallery.extensions.launchResizeImageDialog
import org.fossify.gallery.extensions.launchResizeMultipleImagesDialog
import org.fossify.gallery.extensions.loadImage
import org.fossify.gallery.extensions.openEditor
import org.fossify.gallery.extensions.openPath
import org.fossify.gallery.extensions.rescanFolderMedia
import org.fossify.gallery.extensions.restoreRecycleBinPaths
import org.fossify.gallery.extensions.saveRotatedImageToFile
import org.fossify.gallery.extensions.setAs
import org.fossify.gallery.extensions.shareMediaPaths
import org.fossify.gallery.extensions.shareMediumPath
import org.fossify.gallery.extensions.showRestoreConfirmationDialog
import org.fossify.gallery.extensions.toggleFileVisibility
import org.fossify.gallery.extensions.tryCopyMoveFilesTo
import org.fossify.gallery.extensions.updateDBMediaPath
import org.fossify.gallery.extensions.updateFavorite
import org.fossify.gallery.helpers.PATH
import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.helpers.ROUNDED_CORNERS_BIG
import org.fossify.gallery.helpers.ROUNDED_CORNERS_NONE
import org.fossify.gallery.helpers.ROUNDED_CORNERS_SMALL
import org.fossify.gallery.helpers.SHOW_ALL
import org.fossify.gallery.helpers.SHOW_FAVORITES
import org.fossify.gallery.helpers.SHOW_RECYCLE_BIN
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_RAWS
import org.fossify.gallery.interfaces.MediaOperationsListener
import org.fossify.gallery.models.Medium
import org.fossify.gallery.models.ThumbnailItem
import org.fossify.gallery.models.ThumbnailSection

class MediaAdapter(
    activity: BaseSimpleActivity,
    var media: ArrayList<ThumbnailItem>,
    val listener: MediaOperationsListener?,
    val isAGetIntent: Boolean,
    val allowMultiplePicks: Boolean,
    val path: String,
    recyclerView: MyRecyclerView,
    itemClick: (Any) -> Unit
) : MyRecyclerViewAdapter(activity, recyclerView, itemClick),
    RecyclerViewFastScroller.OnPopupTextUpdate {

    private val ITEM_SECTION = 0
    private val ITEM_MEDIUM_VIDEO_PORTRAIT = 1
    private val ITEM_MEDIUM_PHOTO = 2

    private val config = activity.config
    private val viewType = config.getFolderViewType(if (config.showAll) SHOW_ALL else path)
    private val isListViewType = viewType == VIEW_TYPE_LIST
    private var rotatedImagePaths = ArrayList<String>()
    private var currentMediaHash = media.hashCode()
    private var azuThumbKeysGen = org.fossify.gallery.azu.AzuThumbKeys.generation
    private val hasOTGConnected = activity.hasOTGConnected()

    private var scrollHorizontally = config.scrollHorizontally
    private var animateGifs = config.animateGifs
    private var cropThumbnails = config.cropThumbnails
    private var displayFilenames = config.displayFileNames
    private var showFileTypes = config.showThumbnailFileTypes

    // Azu 相簿：搜尋結果的來源（路徑 → AzuSearch.SOURCE_*），沒在搜尋時是空的
    private var azuSources: Map<String, Int> = emptyMap()

    var sorting = config.getFolderSorting(if (config.showAll) SHOW_ALL else path)
    var dateFormat = config.dateFormat
    var timeFormat = activity.getTimeFormat()

    // 阿梓相簿：多選時畫面下方的「分享 N 項」按鈕（挑選照片給別的 App 時不顯示）
    private val azuShareBar = if (isAGetIntent) null else org.fossify.gallery.azu.AzuSelectionShareBar(
        activity, recyclerView,
        onTags = { org.fossify.gallery.azu.AzuTags.showEditDialog(activity, getSelectedPaths()) { finishActMode() } }
    ) { shareMedia() }

    init {
        setupDragListener(true)
    }

    override fun getActionMenuId() = R.menu.cab_media

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = if (viewType == ITEM_SECTION) {
            ThumbnailSectionBinding.inflate(layoutInflater, parent, false)
        } else {
            if (isListViewType) {
                if (viewType == ITEM_MEDIUM_PHOTO) {
                    PhotoItemListBinding.inflate(layoutInflater, parent, false)
                } else {
                    VideoItemListBinding.inflate(layoutInflater, parent, false)
                }
            } else {
                if (viewType == ITEM_MEDIUM_PHOTO) {
                    PhotoItemGridBinding.inflate(layoutInflater, parent, false)
                } else {
                    VideoItemGridBinding.inflate(layoutInflater, parent, false)
                }
            }
        }
        return createViewHolder(binding.root)
    }

    override fun onBindViewHolder(holder: MyRecyclerViewAdapter.ViewHolder, position: Int) {
        val tmbItem = media.getOrNull(position) ?: return
        val allowLongPress = (!isAGetIntent || allowMultiplePicks) && tmbItem is Medium
        holder.bindView(tmbItem, tmbItem is Medium, allowLongPress) { itemView, adapterPosition ->
            if (tmbItem is Medium) {
                setupThumbnail(itemView, tmbItem)
            } else {
                setupSection(itemView, tmbItem as ThumbnailSection)
            }
        }
        bindViewHolder(holder)
    }

    // Azu 相簿 12/30 審查（Codex 8、Opus 7）：雙指縮放變成更多欄之後，只重算影片長度的字級（不重載縮圖、不閃）
    override fun onBindViewHolder(holder: MyRecyclerViewAdapter.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (org.fossify.gallery.azu.AzuDurationFit.onlyRefit(payloads)) {
            holder.itemView.findViewById<android.widget.TextView>(R.id.video_duration)?.let {
                if (it.visibility == View.VISIBLE) org.fossify.gallery.azu.AzuDurationFit.apply(it, recyclerView)
            }
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun getItemCount() = media.size

    override fun getItemViewType(position: Int): Int {
        val tmbItem = media[position]
        return when {
            tmbItem is ThumbnailSection -> ITEM_SECTION
            (tmbItem as Medium).isVideo() || tmbItem.isPortrait() -> ITEM_MEDIUM_VIDEO_PORTRAIT
            else -> ITEM_MEDIUM_PHOTO
        }
    }

    override fun prepareActionMode(menu: Menu) {
        val selectedItems = getSelectedItems()
        if (selectedItems.isEmpty()) {
            return
        }

        val isOneItemSelected = isOneItemSelected()
        val selectedPaths = selectedItems.map { it.path } as ArrayList<String>
        val isInRecycleBin = selectedItems.firstOrNull()?.getIsInRecycleBin() == true
        menu.apply {
            findItem(R.id.cab_rename).isVisible = !isInRecycleBin
            findItem(R.id.cab_add_to_favorites).isVisible = !isInRecycleBin
            findItem(R.id.cab_fix_date_taken).isVisible = !isInRecycleBin
            findItem(R.id.cab_move_to).isVisible = !isInRecycleBin
            findItem(R.id.cab_open_with).isVisible = isOneItemSelected
            // Azu 相簿：回收桶裡的不給編輯、旋轉、調整尺寸、設為、建捷徑（跟看圖頁一致）
            findItem(R.id.cab_edit).isVisible = isOneItemSelected && !isInRecycleBin
            findItem(R.id.cab_set_as).isVisible = isOneItemSelected && !isInRecycleBin
            findItem(R.id.cab_resize).isVisible = canResize(selectedItems) && !isInRecycleBin
            findItem(R.id.cab_rotate).isVisible = !isInRecycleBin
            findItem(R.id.cab_azu_tags).isVisible = !isInRecycleBin // Azu 相簿
            findItem(R.id.cab_azu_imgbed).isVisible = !isInRecycleBin && !isAGetIntent && org.fossify.gallery.azu.AzuImgbedAdd.isAvailable(activity) // Azu 相簿 azu24
            findItem(R.id.cab_azu_collage).isVisible = !isInRecycleBin && selectedItems.count { it.isImage() } in 2..AzuCollageActivity.MAX_IMAGES // Azu 相簿
            findItem(R.id.cab_confirm_selection).isVisible = isAGetIntent && allowMultiplePicks && selectedKeys.isNotEmpty()
            findItem(R.id.cab_restore_recycle_bin_files).isVisible = selectedPaths.all { it.startsWith(activity.recycleBinPath) }
            findItem(R.id.cab_create_shortcut).isVisible = isOneItemSelected && !isInRecycleBin
            // 阿梓相簿：下方有分享按鈕時，上方就不再擺一個緊貼刪除的分享小圖示（橫向捲動的格子不放下方按鈕，見 AzuSelectionShareBar.fitsList）
            val azuShowShareBar = azuShareBar?.fitsList() == true && !isInRecycleBin
            findItem(R.id.cab_share).isVisible = !azuShowShareBar
            azuShareBar?.update(if (azuShowShareBar) selectedItems.size else 0)

            checkHideBtnVisibility(this, selectedItems)
            checkFavoriteBtnVisibility(this, selectedItems)
        }
    }

    override fun actionItemPressed(id: Int) {
        if (selectedKeys.isEmpty()) {
            return
        }

        when (id) {
            R.id.cab_confirm_selection -> confirmSelection()
            R.id.cab_properties -> showProperties()
            R.id.cab_rename -> checkMediaManagementAndRename()
            R.id.cab_edit -> editFile()
            R.id.cab_hide -> activity.azuWarnBeforeHide { toggleFileVisibility(true) } // Azu 相簿
            R.id.cab_unhide -> toggleFileVisibility(false)
            R.id.cab_add_to_favorites -> toggleFavorites(true)
            R.id.cab_remove_from_favorites -> toggleFavorites(false)
            R.id.cab_restore_recycle_bin_files -> restoreFiles()
            R.id.cab_share -> shareMedia()
            R.id.cab_rotate_right -> rotateSelection(90)
            R.id.cab_rotate_left -> rotateSelection(270)
            R.id.cab_rotate_one_eighty -> rotateSelection(180)
            R.id.cab_copy_to -> checkMediaManagementAndCopy(true)
            R.id.cab_move_to -> moveFilesTo()
            R.id.cab_create_shortcut -> createShortcut()
            R.id.cab_select_all -> selectAll()
            R.id.cab_open_with -> openPath()
            R.id.cab_fix_date_taken -> fixDateTaken()
            R.id.cab_set_as -> setAs()
            R.id.cab_resize -> resize()
            R.id.cab_azu_tags -> org.fossify.gallery.azu.AzuTags.showEditDialog(activity, getSelectedPaths()) { finishActMode() } // Azu 相簿
            R.id.cab_azu_imgbed -> { // Azu 相簿 azu24：上傳到圖床（批次）
                org.fossify.gallery.azu.AzuImgbedAdd.start(activity, getSelectedPaths(), single = false)
                finishActMode()
            }
            R.id.cab_azu_collage -> { // Azu 相簿：拼圖
                AzuCollageActivity.start(activity, getSelectedItems().filter { it.isImage() }.map { it.path })
                finishActMode()
            }
            R.id.cab_delete -> checkDeleteConfirmation()
        }
    }

    override fun getSelectableItemCount() = media.filter { it is Medium }.size

    override fun getIsItemSelectable(position: Int) = !isASectionTitle(position)

    override fun getItemSelectionKey(position: Int) = (media.getOrNull(position) as? Medium)?.path?.let { pathKey(it) }

    // azu27 審查（Claude 第 4 項）：選取編號 → 位置用對照表查（原本每查一次都把整個清單重算編號，全選幾千張是 n × n）
    private val azuPositions = org.fossify.commons.helpers.AzuPositionIndex<ThumbnailItem> { (it as? Medium)?.path }

    override fun getItemKeyPosition(key: Int) = pathOfKey(key)?.let { azuPositions.positionOf(media, it) } ?: -1

    override fun onActionModeCreated() {}

    override fun onActionModeDestroyed() {
        azuShareBar?.hide() // 阿梓相簿
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        if (!activity.isDestroyed) {
            val itemView = holder.itemView
            val tmb = itemView.allViews.firstOrNull { it.id == R.id.medium_thumbnail }
            if (tmb != null) {
                Glide.with(activity).clear(tmb)
            }
        }
    }

    fun isASectionTitle(position: Int) = media.getOrNull(position) is ThumbnailSection

    private fun checkHideBtnVisibility(menu: Menu, selectedItems: ArrayList<Medium>) {
        val isInRecycleBin = selectedItems.firstOrNull()?.getIsInRecycleBin() == true
        menu.findItem(R.id.cab_hide).isVisible = (!isRPlus() || isExternalStorageManager()) && !isInRecycleBin && selectedItems.any { !it.isHidden() }
        menu.findItem(R.id.cab_unhide).isVisible = (!isRPlus() || isExternalStorageManager()) && !isInRecycleBin && selectedItems.any { it.isHidden() }
    }

    private fun checkFavoriteBtnVisibility(menu: Menu, selectedItems: ArrayList<Medium>) {
        menu.findItem(R.id.cab_add_to_favorites).isVisible = selectedItems.none { it.getIsInRecycleBin() } && selectedItems.any { !it.isFavorite }
        menu.findItem(R.id.cab_remove_from_favorites).isVisible = selectedItems.none { it.getIsInRecycleBin() } && selectedItems.any { it.isFavorite }
    }

    private fun confirmSelection() {
        listener?.selectedPaths(getSelectedPaths())
    }

    private fun showProperties() {
        if (selectedKeys.size <= 1) {
            val path = getFirstSelectedItemPath() ?: return
            PropertiesDialog(activity, path, config.shouldShowHidden)
        } else {
            val paths = getSelectedPaths()
            PropertiesDialog(activity, paths, config.shouldShowHidden)
        }
    }

    private fun checkMediaManagementAndRename() {
        activity.handleMediaManagementPrompt {
            renameFile()
        }
    }

    private fun renameFile() {
        val firstPath = getFirstSelectedItemPath() ?: return

        val isSDOrOtgRootFolder = activity.isAStorageRootFolder(firstPath.getParentPath()) && !firstPath.startsWith(activity.internalStoragePath)
        if (isRPlus() && isSDOrOtgRootFolder && !isExternalStorageManager()) {
            activity.toast(org.fossify.commons.R.string.rename_in_sd_card_system_restriction, Toast.LENGTH_LONG)
            finishActMode()
            return
        }

        if (selectedKeys.size == 1) {
            RenameItemDialog(activity, firstPath) {
                ensureBackgroundThread {
                    activity.updateDBMediaPath(firstPath, it)

                    activity.runOnUiThread {
                        listener?.refreshItems()
                        finishActMode()
                    }
                }
            }
        } else {
            // Azu 相簿 azu23：多選改名換成新的對話框（尋找取代、流水號、預覽、撞名擋下）；原本的「格式」改名從對話框裡還能切過去
            val items = getSelectedItems().map { org.fossify.gallery.azu.AzuRenamePlan.Item(it.path, false, it.modified, it.taken) }
            val paths = getSelectedPaths()
            org.fossify.gallery.azu.AzuBatchRenameDialog(activity, items, isFolders = false, onPattern = {
                RenameDialog(activity, paths, true) {
                    listener?.refreshItems()
                    finishActMode()
                }
            }) {
                listener?.refreshItems()
                finishActMode()
            }
        }
    }

    private fun editFile() {
        val path = getFirstSelectedItemPath() ?: return
        activity.openEditor(path)
    }

    private fun openPath() {
        val path = getFirstSelectedItemPath() ?: return
        activity.openPath(path, true)
    }

    private fun setAs() {
        val path = getFirstSelectedItemPath() ?: return
        activity.setAs(path)
    }

    private fun resize() {
        val paths = getSelectedItems().filter { it.isImage() }.map { it.path }
        if (isOneItemSelected()) {
            val path = paths.first()
            activity.launchResizeImageDialog(path) {
                finishActMode()
                listener?.refreshItems()
            }
        } else {
            activity.launchResizeMultipleImagesDialog(paths) {
                finishActMode()
                listener?.refreshItems()
            }
        }
    }

    private fun canResize(selectedItems: ArrayList<Medium>): Boolean {
        val selectionContainsImages = selectedItems.any { it.isImage() }
        if (!selectionContainsImages) {
            return false
        }

        val parentPath = selectedItems.first { it.isImage() }.parentPath
        val isCommonParent = selectedItems.all { parentPath == it.parentPath }
        val isRestrictedDir = activity.isRestrictedWithSAFSdk30(parentPath)
        return isExternalStorageManager() || (isCommonParent && !isRestrictedDir)
    }

    private fun toggleFileVisibility(hide: Boolean) {
        // azu27 第五輪（Claude 第 9 項）：選了哪些在畫面執行緒先取好（清單、位置對照表在畫面執行緒換，背景去查可能撞上）
        val selected = getSelectedItems()
        ensureBackgroundThread {
            selected.forEach {
                activity.toggleFileVisibility(it.path, hide)
            }
            activity.runOnUiThread {
                listener?.refreshItems()
                finishActMode()
            }
        }
    }

    private fun toggleFavorites(add: Boolean) {
        // azu27 第五輪（Claude 第 9 項）：選了哪些在畫面執行緒先取好
        val selected = getSelectedItems()
        ensureBackgroundThread {
            selected.forEach {
                it.isFavorite = add
                activity.updateFavorite(it.path, add)
            }
            activity.runOnUiThread {
                listener?.refreshItems()
                finishActMode()
            }
        }
    }

    private fun restoreFiles() {
        val paths = getSelectedPaths()
        if (paths.size > 1) {
            activity.showRestoreConfirmationDialog(paths.size) {
                doRestoreFiles(paths)
            }
        } else {
            doRestoreFiles(paths)
        }
    }

    private fun doRestoreFiles(paths: ArrayList<String>) {
        activity.restoreRecycleBinPaths(paths) {
            listener?.refreshItems()
            finishActMode()
        }
    }

    private fun shareMedia() {
        if (selectedKeys.size == 1 && selectedKeys.first() != -1) {
            activity.shareMediumPath(getSelectedItems().first().path)
        } else if (selectedKeys.size > 1) {
            activity.shareMediaPaths(getSelectedPaths())
        }
    }

    private fun handleRotate(paths: List<String>, degrees: Int) {
        var fileCnt = paths.size
        rotatedImagePaths.clear()
        activity.toast(org.fossify.commons.R.string.saving)
        // Azu 相簿：失敗的也要算一張，不然只要一張存不成功，整批就卡在選取模式、成功的也不更新
        fun oneDone() {
            fileCnt--
            if (fileCnt == 0) {
                activity.runOnUiThread {
                    listener?.refreshItems()
                    finishActMode()
                }
            }
        }
        ensureBackgroundThread {
            paths.forEach {
                rotatedImagePaths.add(it)
                activity.saveRotatedImageToFile(it, it, degrees, true, onFailure = { oneDone() }) { oneDone() }
            }
        }
    }

    private fun rotateSelection(degrees: Int) {
        val images = getSelectedPaths().filter { it.isImageFast() }
        // Azu 相簿：JPG 只改方向標記；PNG、WebP 重新存圖。其他格式（HEIC、AVIF、會動的圖…）存回去會壞掉，跳過並提示
        val paths = images.filter { it.isJpg() || org.fossify.gallery.azu.AzuSafeWrite.canRewriteInPlace(it) }
        if (paths.size < images.size) activity.toast(R.string.azu_rotate_unsupported)
        if (paths.isEmpty()) return

        // azu27 第九輪（實測發現的舊問題①）：先拿授權再動。Android 11 以上，別的 App 建的照片、資料夾又沒給過授權時，
        // 原本什麼都不問就開始：每一張都寫不進去，卻已經留了原圖備份、標成「編輯過」。
        // 現在寫不進去的一次問完（一個系統確認框）；不給就整批不做，什麼都不動。
        // azu27 第十輪（Codex 抽查 A3）：只剩這一個入口。原本選到的照片裡有 OTG 的走另一支：只問第一張那一顆的資料夾授權
        // 就直接開始，其餘照片（另一顆磁碟上的、要系統寫入授權的）都沒檢查。現在資料夾授權、系統寫入授權都在 azuAskWriteFirst 裡
        // 依序拿齊；拿不到的整批不做，無法確認的那幾張略過（會說是哪幾張），只轉回傳的那幾張
        activity.azuAskWriteFirst(paths) { go ->
            if (go.isNotEmpty()) {
                handleRotate(go, degrees)
            }
        }
    }

    private fun moveFilesTo() {
        activity.handleDeletePasswordProtection {
            activity.azuConfirmMoveItems(selectedKeys.size) { checkMediaManagementAndCopy(false) } // Azu 相簿
        }
    }

    private fun checkMediaManagementAndCopy(isCopyOperation: Boolean) {
        activity.handleMediaManagementPrompt {
            copyMoveTo(isCopyOperation)
        }
    }

    private fun copyMoveTo(isCopyOperation: Boolean) {
        val paths = getSelectedPaths()

        val recycleBinPath = activity.recycleBinPath
        val fileDirItems = paths.asSequence().filter { isCopyOperation || !it.startsWith(recycleBinPath) }.map {
            FileDirItem(it, it.getFilenameFromPath())
        }.toMutableList() as ArrayList

        if (!isCopyOperation && paths.any { it.startsWith(recycleBinPath) }) {
            activity.toast(org.fossify.commons.R.string.moving_recycle_bin_items_disabled, Toast.LENGTH_LONG)
        }

        if (fileDirItems.isEmpty()) {
            return
        }

        val app = activity.applicationContext
        val sourceFolder = fileDirItems.first().getParentPath()
        // Azu 相簿（12/25）：不再跑 fixDateTaken；拍攝時間由 rescanPaths 放回來源原本的值。
        // App 日期表、收藏、標籤跟著實際的目的路徑走：在 tryCopyMoveFilesTo 裡做（azu27 第五輪 Codex 第 19 項：畫面關掉了也照做）。
        // azu27 審查（Claude 第 1 項）：兩邊資料夾的重新整理等日期表搬好了才做（afterData；原本同時跑，重新整理可能先把來源的日期紀錄清掉）
        activity.tryCopyMoveFilesTo(fileDirItems, isCopyOperation, afterData = { destinationPath ->
            app.rescanFolderMedia(destinationPath)
            app.rescanFolderMedia(sourceFolder)
        }) { _, _ ->
            config.tempFolderPath = ""
            if (!isCopyOperation) {
                listener?.refreshItems()
            }
        }
    }

    private fun createShortcut() {
        val manager = activity.getSystemService(ShortcutManager::class.java)
        if (manager.isRequestPinShortcutSupported) {
            val path = getSelectedPaths().first()
            val drawable = resources.getDrawable(R.drawable.shortcut_image).mutate()
            activity.getShortcutImage(path, drawable) {
                val intent = Intent(activity, ViewPagerActivity::class.java).apply {
                    putExtra(PATH, path)
                    putExtra(SHOW_ALL, config.showAll)
                    putExtra(SHOW_FAVORITES, path == FAVORITES)
                    putExtra(SHOW_RECYCLE_BIN, path == RECYCLE_BIN)
                    action = Intent.ACTION_VIEW
                    flags = flags or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }

                val shortcut = ShortcutInfo.Builder(activity, path)
                    .setShortLabel(path.getFilenameFromPath())
                    .setIcon(Icon.createWithBitmap(drawable.convertToBitmap()))
                    .setIntent(intent)
                    .build()

                manager.requestPinShortcut(shortcut, null)
            }
        }
    }

    private fun fixDateTaken() {
        // azu27 第五輪（Claude 第 9 項）：選了哪些在畫面執行緒先取好
        val paths = getSelectedPaths()
        ensureBackgroundThread {
            activity.fixDateTakenByUser(paths, true) {
                listener?.refreshItems()
                finishActMode()
            }
        }
    }

    private fun checkDeleteConfirmation() {
        activity.handleMediaManagementPrompt {
            if (config.isDeletePasswordProtectionOn) {
                activity.handleDeletePasswordProtection {
                    deleteFiles(config.tempSkipRecycleBin)
                }
            } else if ((config.tempSkipDeleteConfirmation || config.skipDeleteConfirmation) && selectedKeys.size < AZU_BULK_CONFIRM_COUNT) { // Azu 相簿：很多張一定確認
                deleteFiles(config.tempSkipRecycleBin)
            } else {
                askConfirmDelete()
            }
        }
    }

    private fun askConfirmDelete() {
        val itemsCnt = selectedKeys.size
        val selectedMedia = getSelectedItems()
        val firstPath = selectedMedia.first().path
        val fileDirItem = selectedMedia.first().toFileDirItem()
        val size = fileDirItem.getProperSize(activity, countHidden = true).formatSize()
        val itemsAndSize = if (itemsCnt == 1) {
            fileDirItem.mediaStoreId = selectedMedia.first().mediaStoreId
            "\"${firstPath.getFilenameFromPath()}\" ($size)"
        } else {
            val fileDirItems = ArrayList<FileDirItem>(selectedMedia.size)
            selectedMedia.forEach { medium ->
                val curFileDirItem = medium.toFileDirItem()
                fileDirItems.add(curFileDirItem)
            }
            val fileSize = fileDirItems.sumByLong { it.getProperSize(activity, countHidden = true) }.formatSize()
            val deleteItemsString = resources.getQuantityString(org.fossify.commons.R.plurals.delete_items, itemsCnt, itemsCnt)
            "$deleteItemsString ($fileSize)"
        }

        val isRecycleBin = firstPath.startsWith(activity.recycleBinPath)
        // 12/30 審查（Opus 3）：不會放進回收桶的（回收桶關掉、在回收桶裡刪）問句講明永久刪除、救不回來
        val baseString = org.fossify.gallery.azu.AzuDeleteWording.questionRes(
            org.fossify.gallery.azu.AzuDeleteWording.kind(config.useRecycleBin, config.tempSkipRecycleBin, isRecycleBin)
        )
        val question = String.format(resources.getString(baseString), itemsAndSize)
        val showSkipRecycleBinOption = config.useRecycleBin && !isRecycleBin

        // 12/30 走查：勾「略過回收桶」時問句換成永久刪除、救不回來
        val skipQuestion = String.format(resources.getString(R.string.azu_delete_permanently_confirmation), itemsAndSize)
        DeleteWithRememberDialog(activity, question, showSkipRecycleBinOption, skipQuestion) { remember, skipRecycleBin ->
            config.tempSkipDeleteConfirmation = remember

            if (remember) {
                config.tempSkipRecycleBin = skipRecycleBin
            }

            deleteFiles(skipRecycleBin)
        }
    }

    private fun deleteFiles(skipRecycleBin: Boolean) {
        if (selectedKeys.isEmpty()) {
            return
        }

        val selectedItems = getSelectedItems()
        val selectedPaths = selectedItems.map { it.path } as ArrayList<String>
        val SAFPath = selectedPaths.firstOrNull { activity.needsStupidWritePermissions(it) } ?: getFirstSelectedItemPath() ?: return
        activity.handleSAFDialog(SAFPath) {
            if (!it) {
                return@handleSAFDialog
            }

            val sdk30SAFPath = selectedPaths.firstOrNull { activity.isAccessibleWithSAFSdk30(it) } ?: getFirstSelectedItemPath() ?: return@handleSAFDialog
            activity.checkManageMediaOrHandleSAFDialogSdk30(sdk30SAFPath) {
                if (!it) {
                    return@checkManageMediaOrHandleSAFDialogSdk30
                }

                val fileDirItems = ArrayList<FileDirItem>(selectedKeys.size)
                val removeMedia = ArrayList<Medium>(selectedKeys.size)
                val positions = getSelectedItemPositions()

                selectedItems.forEach { medium ->
                    fileDirItems.add(medium.toFileDirItem())
                    removeMedia.add(medium)
                }

                media.removeAll(removeMedia)
                listener?.tryDeleteFiles(fileDirItems, skipRecycleBin)
                listener?.updateMediaGridDecoration(media)
                removeSelectedItems(positions)
                currentMediaHash = media.hashCode()
            }
        }
    }

    private fun getSelectedItems() = selectedKeys.mapNotNull { getItemWithKey(it) } as ArrayList<Medium>

    private fun getSelectedPaths() = getSelectedItems().map { it.path } as ArrayList<String>

    private fun getFirstSelectedItemPath() = getItemWithKey(selectedKeys.first())?.path

    private fun getItemWithKey(key: Int): Medium? = media.getOrNull(getItemKeyPosition(key)) as? Medium

    /** Azu 相簿：隨機排序從看圖頁回來不會重新讀清單（怕順序被洗掉），照片內容換過（縮圖鍵換了）就原地重畫 */
    fun azuRedrawIfKeysChanged() {
        val keysGen = org.fossify.gallery.azu.AzuThumbKeys.generation
        if (keysGen != azuThumbKeysGen) {
            azuThumbKeysGen = keysGen
            notifyDataSetChanged()
        }
    }

    fun updateMedia(newMedia: ArrayList<ThumbnailItem>) {
        val thumbnailItems = newMedia.clone() as ArrayList<ThumbnailItem>
        // Azu 相簿：照片內容被換掉（覆蓋編輯、復原原圖）時清單可能一模一樣，縮圖鍵換了也要重畫，不然格子還是舊圖
        val keysGen = org.fossify.gallery.azu.AzuThumbKeys.generation
        if (thumbnailItems.hashCode() == currentMediaHash && keysGen != azuThumbKeysGen) {
            // 清單一樣、只有縮圖鍵換了：重畫就好，正在多選的不要被結束掉
            azuThumbKeysGen = keysGen
            notifyDataSetChanged()
        } else if (thumbnailItems.hashCode() != currentMediaHash) {
            currentMediaHash = thumbnailItems.hashCode()
            azuThumbKeysGen = keysGen
            media = thumbnailItems
            // azu27 第五輪（Codex 第 26 項）：清單換掉了，位置對照表放掉舊清單
            azuPositions.invalidate()
            notifyDataSetChanged()
            finishActMode()
            // azu27 審查（Codex 第 24 項）：不在清單裡的選取編號收回（第五輪 Codex 第 26 項：結束多選之後才收，原本先收、被選著的會多留一輪）
            retainPathKeys(thumbnailItems.mapNotNullTo(HashSet()) { (it as? Medium)?.path })
        }
    }

    /** Azu 相簿：搜尋結果的來源標記（在 updateMedia 之前呼叫；結果一樣、只有來源變了也會重畫） */
    fun updateSources(sources: Map<String, Int>) {
        if (sources == azuSources) return
        azuSources = sources
        notifyDataSetChanged()
    }

    fun updateDisplayFilenames(displayFilenames: Boolean) {
        this.displayFilenames = displayFilenames
        notifyDataSetChanged()
    }

    fun updateAnimateGifs(animateGifs: Boolean) {
        this.animateGifs = animateGifs
        notifyDataSetChanged()
    }

    fun updateCropThumbnails(cropThumbnails: Boolean) {
        this.cropThumbnails = cropThumbnails
        notifyDataSetChanged()
    }

    fun updateShowFileTypes(showFileTypes: Boolean) {
        this.showFileTypes = showFileTypes
        notifyDataSetChanged()
    }

    private fun setupThumbnail(view: View, medium: Medium) {
        val isSelected = selectedKeys.contains(pathKey(medium.path))
        bindItem(view, medium).apply {
            val padding = if (config.thumbnailSpacing <= 1) {
                config.thumbnailSpacing
            } else {
                0
            }

            mediaItemHolder.setPadding(padding, padding, padding, padding)

            favorite.beVisibleIf(medium.isFavorite && config.markFavoriteItems)

            playPortraitOutline?.beVisibleIf(medium.isVideo() || medium.isPortrait())
            if (medium.isVideo()) {
                playPortraitOutline?.setImageResource(
                    if (isListViewType) {
                        org.fossify.commons.R.drawable.ic_play_outline_vector
                    } else {
                        org.fossify.commons.R.drawable.ic_play_vector
                    }
                )
                playPortraitOutline?.beVisible()
            } else if (medium.isPortrait()) {
                playPortraitOutline?.setImageResource(R.drawable.ic_portrait_photo_vector)
                playPortraitOutline?.beVisibleIf(showFileTypes)
            }

            if (showFileTypes && (medium.isGIF() || medium.isRaw() || medium.isSVG())) {
                fileType?.setText(
                    when (medium.type) {
                        TYPE_GIFS -> R.string.gif
                        TYPE_RAWS -> R.string.raw
                        else -> R.string.svg
                    }
                )
                fileType?.beVisible()
            } else {
                fileType?.beGone()
            }

            // Azu 相簿：用本 App 編輯過（儲存或儲存副本）的照片，左上角標一個小筆
            view.findViewById<View>(R.id.azu_edited_badge)?.beVisibleIf(
                fileType?.visibility != View.VISIBLE && !medium.isVideo() && AzuOriginals.isEdited(activity, medium.path)
            )

            // Azu 相簿：搜尋結果是「圖上的字」還是「AI 看圖」找到的，左下角小字標（不是搜尋結果就沒有）
            view.findViewById<android.widget.TextView>(R.id.azu_source_badge)?.let { badge ->
                val label = org.fossify.gallery.azu.AzuSearch.sourceLabel(activity, azuSources[medium.path] ?: 0)
                badge.text = label
                badge.beVisibleIf(label != null)
            }

            mediumName.beVisibleIf(displayFilenames || isListViewType)
            mediumName.text = medium.name
            mediumName.tag = medium.path

            val showVideoDuration = medium.isVideo() && config.showThumbnailVideoDuration
            if (showVideoDuration) {
                // 12/31 回測：短寫法（1:05，不是 01:05），窄格才放得下
                videoDuration?.text = org.fossify.gallery.azu.AzuDurationFit.shortDuration(medium.videoDuration)
            }
            videoDuration?.beVisibleIf(showVideoDuration)
            if (isListViewType) {
                videoDuration?.setTextColor(textColor)
            } else if (showVideoDuration) {
                // Azu 相簿 12/30 走查：欄數多、格子窄時長度被截成「00...」，縮小字到放得下
                videoDuration?.let { org.fossify.gallery.azu.AzuDurationFit.apply(it, recyclerView) }
            } else {
                // 12/31：窄格可能把播放圖示收起來過，回收來放別的（直式照片圖示）要放回原本大小
                org.fossify.gallery.azu.AzuDurationFit.resetIcon(playPortraitOutline)
            }

            mediumCheck.beVisibleIf(isSelected)
            if (isSelected) {
                mediumCheck.background?.applyColorFilter(properPrimaryColor)
                mediumCheck.applyColorFilter(contrastColor)
            }

            if (isListViewType) {
                mediaItemHolder.isSelected = isSelected
            }

            var path = medium.path
            if (hasOTGConnected && root.context.isPathOnOTG(path)) {
                path = path.getOTGPublicPath(root.context)
            }

            val roundedCorners = when {
                isListViewType -> ROUNDED_CORNERS_SMALL
                config.fileRoundedCorners -> ROUNDED_CORNERS_BIG
                else -> ROUNDED_CORNERS_NONE
            }

            mediumThumbnail.setBackgroundResource(
                when (roundedCorners) {
                    ROUNDED_CORNERS_SMALL -> R.drawable.placeholder_rounded_small
                    ROUNDED_CORNERS_BIG -> R.drawable.placeholder_rounded_big
                    else -> R.drawable.placeholder_square
                }
            )

            activity.loadImage(
                type = medium.type,
                path = path,
                target = mediumThumbnail,
                horizontalScroll = scrollHorizontally,
                animateGifs = animateGifs,
                cropThumbnails = cropThumbnails,
                roundCorners = roundedCorners,
                signature = medium.getKey(),
                skipMemoryCacheAtPaths = rotatedImagePaths,
                onError = {
                    mediumThumbnail.scaleType = ImageView.ScaleType.CENTER
                    mediumThumbnail.setImageDrawable(AppCompatResources.getDrawable(activity, R.drawable.ic_vector_warning_colored))
                }
            )

            if (isListViewType) {
                mediumName.setTextColor(textColor)
                playPortraitOutline?.applyColorFilter(textColor)
            }
        }
    }

    private fun setupSection(view: View, section: ThumbnailSection) {
        ThumbnailSectionBinding.bind(view).apply {
            thumbnailSection.text = section.title
            thumbnailSection.setTextColor(textColor)
        }
    }

    override fun onChange(position: Int): String {
        var realIndex = position
        if (isASectionTitle(position)) {
            realIndex++
        }

        return (media[realIndex] as? Medium)?.getBubbleText(sorting, activity, dateFormat, timeFormat) ?: ""
    }

    private fun bindItem(view: View, medium: Medium): MediaItemBinding {
        return if (isListViewType) {
            if (!medium.isVideo() && !medium.isPortrait()) {
                PhotoItemListBinding.bind(view).toMediaItemBinding()
            } else {
                VideoItemListBinding.bind(view).toMediaItemBinding()
            }
        } else {
            if (!medium.isVideo() && !medium.isPortrait()) {
                PhotoItemGridBinding.bind(view).toMediaItemBinding()
            } else {
                VideoItemGridBinding.bind(view).toMediaItemBinding()
            }
        }
    }
}
