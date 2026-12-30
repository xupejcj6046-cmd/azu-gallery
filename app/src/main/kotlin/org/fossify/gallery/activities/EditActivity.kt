package org.fossify.gallery.activities

import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.provider.MediaStore
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import com.canhub.cropper.CropImageView
import com.zomato.photofilters.FilterPack
import com.zomato.photofilters.imageprocessors.Filter
import org.fossify.commons.dialogs.ColorPickerDialog
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.setFillWithStroke
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.checkAppSideloading
import org.fossify.commons.extensions.getCompressionFormat
import org.fossify.commons.extensions.getFileOutputStream
import org.fossify.commons.extensions.getFileOutputStreamSync
import org.fossify.commons.extensions.getFileInputStreamSync
import org.fossify.commons.extensions.getDoesFilePathExist
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.tryFastDocumentDelete
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.showKeyboard
import org.fossify.commons.extensions.getRealPathFromURI
import org.fossify.commons.extensions.isGone
import org.fossify.commons.extensions.isPathOnOTG
import org.fossify.commons.extensions.isVisible
import org.fossify.commons.extensions.onGlobalLayout
import org.fossify.commons.extensions.onSeekBarChangeListener
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.sharePathIntent
import org.fossify.commons.extensions.getFinalUriFromPath
import org.fossify.commons.extensions.getFilenameFromContentUri
import org.fossify.commons.extensions.getCurrentFormattedDateTime
import org.fossify.commons.extensions.internalStoragePath
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.viewBinding
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.REAL_FILE_PATH
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import org.fossify.gallery.adapters.FiltersAdapter
import org.fossify.gallery.azu.AzuAdjust
import org.fossify.gallery.azu.AzuAdjustParams
import org.fossify.gallery.azu.AzuGeometryView
import org.fossify.gallery.azu.AzuChipColors
import org.fossify.gallery.azu.AzuKeepDates
import org.fossify.gallery.azu.AzuMarkupView
import org.fossify.gallery.azu.AzuPrefs
import org.fossify.gallery.azu.AzuQuickEdit
import org.fossify.gallery.azu.AzuShareClean
import org.fossify.gallery.azu.AzuOriginals
import org.fossify.gallery.azu.AzuSafeWrite
import org.fossify.gallery.azu.azuIsShrunkForEdit
import org.fossify.gallery.azu.azuLoadEditableBitmap
import org.fossify.gallery.databinding.ActivityEditBinding
import org.fossify.gallery.dialogs.OtherAspectRatioDialog
import org.fossify.gallery.dialogs.ResizeDialog
import org.fossify.gallery.dialogs.SaveAsDialog
import org.fossify.gallery.extensions.azuDirectFailMessage
import org.fossify.gallery.extensions.azuDirectWrite
import org.fossify.gallery.extensions.azuReplaceFailMessage
import org.fossify.gallery.extensions.azuSavedMessage
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.ensureWritablePath
import org.fossify.gallery.extensions.getCompressionFormatFromUri
import org.fossify.gallery.extensions.openEditor
import org.fossify.gallery.extensions.proposeNewFilePath
import org.fossify.gallery.extensions.readExif
import org.fossify.gallery.extensions.resolveUriScheme
import org.fossify.gallery.extensions.showContentDescriptionOnLongClick
import org.fossify.gallery.extensions.writeExif
import org.fossify.gallery.helpers.ASPECT_RATIO_FOUR_THREE
import org.fossify.gallery.helpers.ASPECT_RATIO_FREE
import org.fossify.gallery.helpers.ASPECT_RATIO_ONE_ONE
import org.fossify.gallery.helpers.ASPECT_RATIO_OTHER
import org.fossify.gallery.helpers.ASPECT_RATIO_SIXTEEN_NINE
import org.fossify.gallery.helpers.ColorModeHelper
import org.fossify.gallery.helpers.FilterThumbnailsManager
import org.fossify.gallery.helpers.getPermissionToRequest
import org.fossify.gallery.models.FilterItem
import android.view.MotionEvent
import android.view.View
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.max

class EditActivity : BaseCropActivity() {
    companion object {
        private const val AZU_SAVED_INTERNAL = "azu_internal"
        init {
            System.loadLibrary("NativeImageProcessor")
        }

        private const val ASPECT_X = "aspectX"
        private const val ASPECT_Y = "aspectY"
        private const val CROP = "crop"

        // constants for bottom primary action groups
        private const val PRIMARY_ACTION_NONE = 0
        private const val PRIMARY_ACTION_FILTER = 1
        private const val PRIMARY_ACTION_CROP_ROTATE = 2
        private const val PRIMARY_ACTION_DRAW = 3
        private const val PRIMARY_ACTION_ADJUST = 4     // Azu 相簿
        private const val PRIMARY_ACTION_GEOMETRY = 5   // Azu 相簿

        private const val CROP_ROTATE_NONE = 0
        private const val CROP_ROTATE_ASPECT_RATIO = 1
    }

    private lateinit var saveUri: Uri
    private var uri: Uri? = null
    private var resizeWidth = 0
    private var resizeHeight = 0
    private var drawColor = 0
    private var lastOtherAspectRatio: Pair<Float, Float>? = null
    private var currPrimaryAction = PRIMARY_ACTION_NONE
    private var currCropRotateAction = CROP_ROTATE_ASPECT_RATIO
    private var currAspectRatio = ASPECT_RATIO_FREE
    private var isCropIntent = false
    private var azuInternal = false // 阿梓相簿：相簿自己開的編輯器（見 AzuInternalPass）
    private var azuSavedInternal: Boolean? = null // 轉向後重建畫面時，上一次核對代號的結果（代號只能用一次）
    private var azuExifReadFailed = false // 原圖的 EXIF 讀的時候出錯（不是「本來就沒有」）：這時不准蓋掉原檔
    private var isEditingWithThirdParty = false
    private var azuSharedIn = false        // 從別的 App「分享」進來的照片（只能另存，不覆蓋）
    private var azuShareAfterSave = false  // 存好之後接著跳出分享選單
    private var azuTextHintShown = false   // 文字工具的用法提示，一次編輯只跳一次
    private var azuToolOffHintShown = false  // 工具關掉時的提示（單指移動、兩指縮放），一次編輯只跳一次
    private val azuToolRipples = HashMap<android.widget.ImageView, android.graphics.drawable.Drawable?>()
    private var azuSendDirect = false      // 「傳送」：另存時不跳對話框，直接用預設的資料夾和檔名
    private var azuLastSendAt = -10_000L   // 上次按「傳送」的時間（擋連按）
    private var wasDrawCanvasPositioned = false
    private var azuDraggingWidth = false

    private var azuSourceLastModified = 0L
    private var oldExif: ExifInterface? = null
    private var filterInitialBitmap: Bitmap? = null
    private var originalUri: Uri? = null
    private val binding by viewBinding(ActivityEditBinding::inflate)

    private var overwriteRequested = false

    // Azu 相簿：調整、拉直與梯形校正、原尺寸圖片
    private val azuAdjust = AzuAdjustParams()
    private var azuAdjustKey = 0
    private var azuFilteredPreview: Bitmap? = null
    private var azuPreviewSeq = 0
    private var azuFullBitmap: Bitmap? = null
    private var azuFullLoading = false
    private var azuShrunkNoticeShown = false
    private val azuFullWaiters = ArrayList<(Bitmap) -> Unit>()
    private var wasGeometryLoaded = false

    // Azu 相簿：換模式時把改動接下去（暫存圖），最後一次存檔
    private var azuSourceUri: Uri? = null   // 真正的原圖，讀 EXIF 用

    // azu27 第七輪（Codex 第 16 項）：打開編輯器時原圖的版本（見 AzuPhotoOp.versionOf）。「儲存」要蓋掉原圖之前在操作鎖裡再看一次，
    // 變了（別的操作、別的 App 寫過）就不蓋——手上這份是照舊的內容編輯的，蓋下去那次修改就不見了
    // azu27 第十二輪：存檔時補上了上一次欠的修改時間（證明得了是 App 自己補的）就跟著換成補完的版本，見 AzuPhotoOp.baselineForSave
    @Volatile
    private var azuSourceVersion: org.fossify.gallery.azu.AzuPhotoOp.Version? = null
    private val azuHistory = ArrayList<Uri>()   // 編輯步驟：第 0 個是原圖，後面是接力做出來的暫存圖
    private var azuHistoryPos = 0               // 目前停在哪一步（上一步／下一步會移動它）
    private var azuFirstLoadDone = false
    private var azuChaining = false
    private var azuChainStep = 0
    private var azuFullGen = 0
    private var azuLastAction = PRIMARY_ACTION_NONE

    override val cropImageView: CropImageView
        get() = binding.cropImageView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        azuSavedInternal = savedInstanceState?.let { if (it.containsKey(AZU_SAVED_INTERNAL)) it.getBoolean(AZU_SAVED_INTERNAL) else null }
        // Codex 複審 12/25 第 2 項：用裁切 action 叫的、crop 帶布林 true 的也算裁切（原本只認字串 "true"）
        isCropIntent = org.fossify.gallery.azu.AzuIntentGuard.isCropRequest(intent.action, intent.extras?.get(CROP))
        setupEdgeToEdge(
            padBottomSystem = listOf(
                if (isCropIntent) {
                    binding.bottomEditorCropRotateActions.root
                } else {
                    binding.bottomEditorPrimaryActions.root
                }
            )
        )

        if (checkAppSideloading()) {
            return
        }

        setupOptionsMenu()
        handlePermission(getPermissionToRequest()) {
            if (!it) {
                toast(org.fossify.commons.R.string.no_storage_permissions)
                finish()
            }
            initEditActivity()
        }
    }

    override fun onResume() {
        super.onResume()
        isEditingWithThirdParty = false
        binding.bottomEditorDrawActions.bottomDrawWidth.setColors(getProperTextColor(), getProperPrimaryColor(), getProperBackgroundColor())
        setupTopAppBar(binding.editorAppbar, NavigationIcon.Arrow)
        azuUpdateHistoryButtons()
        // Azu 相簿：有改過就先問要不要放棄
        binding.editorToolbar.setNavigationOnClickListener {
            if (!onBackPressedCompat()) finish()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isEditingWithThirdParty) {
            finish()
        }
    }

    private fun setupOptionsMenu() {
        binding.editorToolbar.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                R.id.save_as -> if (isCropIntent) startSaveFlow(overwrite = false) else azuAskSaveMode()
                R.id.azu_undo -> azuUndo()
                R.id.azu_redo -> azuRedo()
                R.id.azu_reset -> azuReset()
                R.id.overwrite_original -> startSaveFlow(overwrite = true)
                R.id.edit -> editWith()
                R.id.share -> azuSend()
                else -> return@setOnMenuItemClickListener false
            }
            return@setOnMenuItemClickListener true
        }
    }

    private fun initEditActivity() {
        // Azu 相簿：從 LINE、IG、Chrome 等「分享」進來的照片放在 EXTRA_STREAM
        azuSharedIn = intent.action == Intent.ACTION_SEND
        val incoming = intent.data ?: if (azuSharedIn) {
            androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            null
        }
        if (incoming == null) {
            toast(R.string.invalid_image_path)
            finish()
            return
        }

        uri = incoming
        originalUri = uri
        if (uri!!.scheme != "file" && uri!!.scheme != "content") {
            toast(R.string.unknown_file_location)
            finish()
            return
        }

        // 阿梓相簿（紅隊 12/25 第 3 項）：real_file_path_2（拿哪個檔當來源）只認相簿自己開的編輯器（代號見 AzuInternalPass）；
        // 別的 App 帶進來的拿掉，只用 Intent 真正給的網址，網址指到上鎖資料夾就先問密碼
        // Codex 審查 12/25 第 1 項：代號核對一次就作廢；畫面重建時用自己存的結果（別的 App 改不到）
        azuInternal = azuSavedInternal ?: org.fossify.commons.helpers.AzuInternalPass.consume(
            intent.getStringExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA),
            intent.getStringExtra(REAL_FILE_PATH)
        )
        intent.removeExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA)
        if (!azuInternal) intent.removeExtra(REAL_FILE_PATH)
        val extras = intent.extras
        if (extras?.containsKey(REAL_FILE_PATH) == true) {
            val realPath = intent.extras!!.getString(REAL_FILE_PATH)
            uri = when {
                isPathOnOTG(realPath!!) -> uri
                realPath.startsWith("file:/") -> realPath.toUri()
                else -> Uri.fromFile(File(realPath))
            }
        } else {
            (getRealPathFromURI(uri!!))?.apply {
                uri = Uri.fromFile(File(this))
            }
        }

        // Azu 相簿：Android 10 以下，相簿自己開編輯器時會多帶一個「存成 檔名_1」的輸出位置（EXTRA_OUTPUT），
        // 結果「儲存」其實存到 檔名_1（已經有同名檔還會直接蓋掉）、不會保留原圖、也沒有「編輯過」小筆。
        // 改成跟 Android 11 以上一樣：存回原檔（存之前會先保留原圖）。別的 App 要裁切結果的用途照舊。
        val azuOwnEdit = !isCropIntent && extras?.containsKey(REAL_FILE_PATH) == true && uri!!.scheme == "file"
        // 阿梓相簿（紅隊 12/25 第 3 項、Codex 審查第 1 項）：輸出位置一律另外檢查（相簿自己開的也一樣），只收對方 App 自己的網址，
        // 不收 file:// 路徑、相簿自己的分享網址、沒授權的媒體庫網址（不然等於讓它指定蓋掉手機上任何一張照片）
        val requestedOutput = extras?.get(MediaStore.EXTRA_OUTPUT) as? Uri
        // Codex 複審 12/25 第 1 項：輸出位置就是來源那張（網址、實際路徑或檔案身分一樣），或判斷不出來，也不寫
        val outputUsable = requestedOutput != null && org.fossify.gallery.azu.AzuIntentGuard.outputAllowed(
            requestedOutput.scheme, requestedOutput.authority, packageName,
            org.fossify.gallery.azu.AzuIntentGuard.callerGrantedWrite(intent, requestedOutput)
        ) && !org.fossify.gallery.azu.AzuIntentGuard.outputIsSource(
            this, originalUri!!, uri!!.path.takeIf { uri!!.scheme == "file" }, requestedOutput
        ) && !org.fossify.gallery.azu.AzuIntentGuard.outputIsSource(this, uri!!, null, requestedOutput)
        // 裁切：輸出位置不能用就不裁；沒指定輸出位置也不裁（Codex 審查第 4 項：原本會回頭蓋掉來源圖，日期也跟著變成今天）
        when (org.fossify.gallery.azu.AzuIntentGuard.cropOutcome(isCropIntent, requestedOutput != null, outputUsable)) {
            org.fossify.gallery.azu.AzuIntentGuard.CropOutcome.REFUSE_UNSAFE -> {
                toast(R.string.azu_edit_output_refused)
                finish()
                return
            }

            org.fossify.gallery.azu.AzuIntentGuard.CropOutcome.REFUSE_MISSING -> {
                toast(R.string.azu_edit_output_missing)
                finish()
                return
            }

            org.fossify.gallery.azu.AzuIntentGuard.CropOutcome.CONTINUE -> Unit
        }
        saveUri = when {
            azuOwnEdit -> uri!!
            outputUsable -> requestedOutput!!
            else -> uri!!
        }

        if (!azuInternal) {
            val candidates = listOfNotNull(uri!!.path.takeIf { uri!!.scheme == "file" }) +
                org.fossify.gallery.azu.AzuIntentGuard.ownProviderPaths(originalUri?.authority, originalUri?.path, "${BuildConfig.APPLICATION_ID}.provider")
            if (candidates.isNotEmpty()) {
                org.fossify.gallery.azu.AzuIntentGuard.checkLocked(this, candidates) { ok ->
                    if (ok) azuInitEditorContinue() else finish()
                }
                return
            }
        }
        azuInitEditorContinue()
    }

    /** 來源確定、上鎖檢查過之後才載入圖片 */
    private fun azuInitEditorContinue() {
        if (isFinishing || isDestroyed) return
        azuSourceUri = uri
        // Azu 相簿：記下原檔的修改時間，存檔後（覆蓋或另存）改回這個時間，相簿才不會把它排到「今天」
        // （別的 App 丟進來的 content:// 網址也查得到：文件提供者或媒體庫記的時間）
        azuSourceLastModified = AzuKeepDates.sourceTime(this, uri)
        azuSourceVersion = azuSourceFile()?.let { org.fossify.gallery.azu.AzuPhotoOp.versionOf(it.absolutePath) }
        azuClearChainFiles()
        azuHistory.clear()
        azuHistory.add(uri!!)
        azuHistoryPos = 0

        if (isCropIntent) {
            binding.bottomEditorPrimaryActions.root.beGone()

            val params = binding.bottomEditorCropRotateActions.root.layoutParams as? ConstraintLayout.LayoutParams
            if (params != null) {
                params.bottomToBottom = binding.activityEditHolder.id
                binding.bottomEditorCropRotateActions.root.layoutParams = params
            }

            binding.editorToolbar.menu.findItem(R.id.overwrite_original).isVisible = false
            binding.editorToolbar.menu.findItem(R.id.azu_undo).isVisible = false
            binding.editorToolbar.menu.findItem(R.id.azu_redo).isVisible = false
            binding.editorToolbar.menu.findItem(R.id.azu_reset).isVisible = false
            binding.editorToolbar.menu.findItem(R.id.share).isVisible = false
        }

        loadDefaultImageView()
        setupBottomActions()
        azuRestoreLastTool()

        if (config.lastEditorCropAspectRatio == ASPECT_RATIO_OTHER) {
            if (config.lastEditorCropOtherAspectRatioX == 0f) {
                config.lastEditorCropOtherAspectRatioX = 1f
            }

            if (config.lastEditorCropOtherAspectRatioY == 0f) {
                config.lastEditorCropOtherAspectRatioY = 1f
            }

            lastOtherAspectRatio = Pair(config.lastEditorCropOtherAspectRatioX, config.lastEditorCropOtherAspectRatioY)
        }
        updateAspectRatio(config.lastEditorCropAspectRatio)
        binding.cropImageView.guidelines = CropImageView.Guidelines.ON
        binding.bottomAspectRatios.root.beVisible()
    }

    // 12/30 審查：原圖載入失敗幾次（第一次先重試）
    private var azuOriginalLoadFailures = 0

    /** 原圖載入失敗（在 Glide 的執行緒叫）：重試一次；再失敗只讀尺寸，真的解不開才關，其他提示返回再試、不關 */
    private fun azuOnOriginalLoadFailed(failures: Int) {
        if (org.fossify.gallery.azu.AzuEditLoad.afterFailure(failures, null) == org.fossify.gallery.azu.AzuEditLoad.Action.RETRY) {
            Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (!isFinishing && !isDestroyed && !azuFirstLoadDone) loadDefaultImageView()
            }, 300)
            return
        }
        val target = originalUri ?: return
        ensureBackgroundThread {
            val probe = org.fossify.gallery.azu.AzuEditLoad.probe({ contentResolver.openInputStream(target) })
            val action = org.fossify.gallery.azu.AzuEditLoad.afterFailure(failures, probe)
            runOnUiThread {
                if (isFinishing || isDestroyed || azuFirstLoadDone) return@runOnUiThread
                if (action == org.fossify.gallery.azu.AzuEditLoad.Action.CLOSE) azuCannotOpen() else toast(R.string.azu_edit_load_retry, android.widget.Toast.LENGTH_LONG)
            }
        }
    }

    /** 12/30 走查：這張圖一開始就讀不到：說明後關掉編輯頁（按確定、返回或點外面都會關） */
    private fun azuCannotOpen() {
        if (isFinishing || isDestroyed || azuFirstLoadDone) return
        getAlertDialogBuilder()
            .setMessage(R.string.azu_edit_cannot_open)
            .setPositiveButton(org.fossify.commons.R.string.ok, null)
            .setOnDismissListener { if (!isFinishing) finish() }
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        ColorModeHelper.resetColorMode(this)
        if (isFinishing) azuClearChainFiles()
    }

    private fun loadDefaultImageView() {
        binding.defaultImageView.beVisible()
        binding.cropImageView.beGone()
        binding.editorDrawCanvas.beGone()
        binding.azuGeometryView.beGone()

        val options = RequestOptions()
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE)

        Glide.with(this)
            .asBitmap()
            .load(uri)
            .apply(options)
            .listener(object : RequestListener<Bitmap> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Bitmap>, isFirstResource: Boolean): Boolean {
                    ColorModeHelper.resetColorMode(this@EditActivity)
                    if (uri != originalUri) {
                        uri = originalUri
                        Handler().post {
                            loadDefaultImageView()
                        }
                    } else if (!azuFirstLoadDone) {
                        // 12/30 走查：打不開的圖（壞檔、不支援的格式）原本留一片空白，按存檔才跳整段英文錯誤；
                        // 一開始就讀不到就用中文說明，關掉編輯頁（沒有東西可以存，原檔也不會被動到）
                        // 12/30 審查：暫時讀不到的不能關 → 先重試一次，再失敗才確認是不是真的解不開（AzuEditLoad）
                        azuOriginalLoadFailures++
                        azuOnOriginalLoadFailed(azuOriginalLoadFailures)
                    }
                    return false
                }

                override fun onResourceReady(
                    bitmap: Bitmap,
                    model: Any,
                    target: Target<Bitmap>,
                    dataSource: DataSource,
                    isFirstResource: Boolean
                ): Boolean {
                    ColorModeHelper.setColorModeForImage(this@EditActivity, bitmap, config.ultraHdrRendering)
                    val currentFilter = getFiltersAdapter()?.getCurrentFilter()
                    if (filterInitialBitmap == null && !azuFirstLoadDone) {
                        // Azu 相簿：有記住上次用的工具就直接打開它，沒記過才照原本先進「變形」
                        if (!azuRestoreLastAction()) {
                            loadCropImageView()
                            bottomCropRotateClicked()
                        }
                    }
                    azuFirstLoadDone = true

                    if (filterInitialBitmap != null && currentFilter != null && currentFilter.filter.name != getString(org.fossify.commons.R.string.none)) {
                        binding.defaultImageView.onGlobalLayout {
                            applyFilter(currentFilter)
                        }
                    } else {
                        filterInitialBitmap = bitmap
                        // Azu 相簿：套用「調整」的預覽
                        binding.defaultImageView.post { azuRefreshAdjustPreview() }
                    }

                    if (isCropIntent) {
                        binding.bottomEditorPrimaryActions.bottomPrimaryFilter.beGone()
                        binding.bottomEditorPrimaryActions.bottomPrimaryDraw.beGone()
                        binding.bottomEditorPrimaryActions.azuPrimaryAdjust.beGone()
                        binding.bottomEditorPrimaryActions.azuPrimaryGeometry.beGone()
                    }

                    return false
                }
            }).into(binding.defaultImageView)
    }

    private fun loadCropImageView() {
        binding.defaultImageView.beGone()
        binding.editorDrawCanvas.beGone()
        binding.azuGeometryView.beGone()
        binding.cropImageView.apply {
            beVisible()
            setImageUriAsync(uri)
            guidelines = CropImageView.Guidelines.ON

            if (isCropIntent && shouldCropSquare()) {
                currAspectRatio = ASPECT_RATIO_ONE_ONE
                setFixedAspectRatio(true)
                binding.bottomEditorCropRotateActions.bottomAspectRatio.beGone()
            }
        }
    }

    private fun loadDrawCanvas() {
        binding.defaultImageView.beGone()
        binding.cropImageView.beGone()
        binding.azuGeometryView.beGone()
        binding.editorDrawCanvas.beVisible()

        // Azu 相簿：載入「原尺寸」的圖來畫，存檔才不會被縮成螢幕大小
        if (!wasDrawCanvasPositioned) {
            wasDrawCanvasPositioned = true
            azuWithFullBitmap { binding.editorDrawCanvas.setImage(it) }
        }
    }

    private fun setOldExif() {
        // Azu 相簿：接力編輯時 uri 是暫存圖，EXIF 要從原圖讀
        // Codex 審查 12/25 第 5 項：分清「原圖本來就沒有 EXIF」和「讀的時候出錯」；出錯時不准蓋掉原檔（不然拍攝日期會不見）
        val source = azuSourceUri ?: uri!!
        if (source.scheme == "file") {
            try {
                oldExif = ExifInterface(source.path!!)
                azuExifReadFailed = false
                return
            } catch (e: Exception) {
                // 路徑讀不到（例如記憶卡要走系統文件介面）：下面改用網址讀
            }
        }
        try {
            contentResolver.openInputStream(source).use { input ->
                oldExif = input?.let { ExifInterface(it) }
                azuExifReadFailed = input == null
            }
        } catch (e: Exception) {
            oldExif = null
            azuExifReadFailed = true
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(AZU_SAVED_INTERNAL, azuInternal) // 阿梓相簿：轉向重建時不用再核對代號（代號只能用一次）
    }

    /**
     * Codex 審查 12/25 第 5 項：先在 App 自己的暫存區壓縮好、把原圖 EXIF（拍攝日期、時區、次秒）抄上去並讀回確認，
     * 確認過才拿去寫目標檔。[mustKeepDates]（除了裁切給別的 App 都是，另存新檔也是）時，EXIF 讀不到或抄不進去就回傳 null，目標檔完全不碰。
     */
    private fun azuEncodeWithExif(mustKeepDates: Boolean, overwritingSource: Boolean, compress: (OutputStream) -> Boolean): File? {
        if (!org.fossify.gallery.azu.AzuIntentGuard.mayWrite(mustKeepDates, azuExifReadFailed, datesVerified = true)) {
            toast(azuDateFailedMessage(overwritingSource), android.widget.Toast.LENGTH_LONG)
            return null
        }
        // 資料夾名稱跟開 App 清暫存的地方共用（azu27 第九輪，Codex 抽查第 1 項：處理中紀錄會指著這裡的檔，清的時候要先問紀錄）
        val dir = File(cacheDir, org.fossify.gallery.azu.AzuTempFiles.ENCODE_DIR).apply { mkdirs() }
        val tmp = File.createTempFile("enc", ".img", dir)
        val ok = try {
            tmp.outputStream().use { compress(it) }
        } catch (e: Exception) {
            false
        }
        // azu27 審查（Codex 第 4 項）：拿去蓋目標檔之前也要確認壓出來的圖解得開
        if (!ok || tmp.length() <= 0L || !AzuSafeWrite.decodes(tmp)) {
            tmp.delete()
            toast(R.string.image_editing_failed)
            return null
        }
        val dated = AzuKeepDates.copyExifDates(oldExif, tmp.path)
        if (!org.fossify.gallery.azu.AzuIntentGuard.mayWrite(mustKeepDates, azuExifReadFailed, dated)) {
            tmp.delete()
            toast(azuDateFailedMessage(overwritingSource), android.widget.Toast.LENGTH_LONG)
            return null
        }
        return tmp
    }

    /**
     * azu27 第五輪（Claude 第 5 項）：拍攝日期保不住、沒存的時候說清楚。覆蓋原圖：沒有蓋掉原檔；
     * 存副本：這次沒存、編輯內容還在、可以再按一次（原本兩種都說「沒有蓋掉原檔」）
     */
    private fun azuDateFailedMessage(overwritingSource: Boolean): Int =
        if (overwritingSource) R.string.azu_edit_keep_date_failed else R.string.azu_edit_copy_date_failed

    /** 存到 [path] 是不是蓋回正在編輯的這張原圖 */
    private fun azuIsSourcePath(path: String): Boolean = azuSourceFile()?.absolutePath?.equals(path, ignoreCase = true) == true

    private fun startSaveFlow(overwrite: Boolean) {
        if (azuChaining) {
            toast(R.string.azu_loading_image)
            return
        }
        // Azu 相簿：存不回原格式、或沒辦法先備份原圖的，任何入口要「覆蓋」都改成另存副本
        val safeOverwrite = overwrite && (isCropIntent || azuCanOverwrite())
        overwriteRequested = safeOverwrite
        setOldExif()
        when {
            binding.cropImageView.isVisible() -> cropImage()
            binding.editorDrawCanvas.isVisible() -> saveDrawnImage()
            binding.azuGeometryView.isVisible() -> azuSaveGeometryImage()
            else -> saveFilteredImage(safeOverwrite)
        }
    }

    private fun saveDrawnImage() {
        // Azu 相簿：在背景把標記畫到原尺寸的圖上
        if (!binding.editorDrawCanvas.hasImage) {
            toast(R.string.azu_loading_image)
            return
        }
        toast(org.fossify.commons.R.string.saving)
        ensureBackgroundThread {
            val bitmap = try {
                binding.editorDrawCanvas.render()
            } catch (e: OutOfMemoryError) {
                toast(org.fossify.commons.R.string.out_of_memory_error)
                null
            } ?: return@ensureBackgroundThread
            runOnUiThread {
                saveBitmap(overwrite = overwriteRequested, bitmap = bitmap, showSavingToast = false)
            }
        }
    }

    override fun onImageCropped(bitmap: Bitmap?, error: Exception?) {
        if (isFinishing || isDestroyed) return
        if (error != null || bitmap == null) {
            toast("${getString(R.string.image_editing_failed)}: ${error?.message}")
            return
        }

        setOldExif()

        if (isCropIntent) {
            resolveUriScheme(
                uri = saveUri,
                onPath = { saveBitmapToPath(bitmap, it, true) },
                onContentUri = {
                    saveBitmapToContentUri(bitmap, it, showSavingToast = true, isCropCommit = true)
                }
            )
            return
        }

        saveBitmap(overwriteRequested, bitmap, showSavingToast = true)
    }

    private fun getOriginalBitmap(): Bitmap {
        // Azu 相簿：不用快取，否則同名的暫存圖（或剛被覆蓋的照片）會讀到舊的內容
        return Glide.with(applicationContext)
            .asBitmap()
            .load(uri)
            .apply(RequestOptions().skipMemoryCache(true).diskCacheStrategy(DiskCacheStrategy.NONE))
            .submit(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL)
            .get()
    }

    private fun withFilteredImage(callback: (Bitmap) -> Unit) {
        // Azu 相簿：沒開過濾鏡也能存（只有「調整」的情況），濾鏡之後再套用調整
        val currentFilter = getFiltersAdapter()?.getCurrentFilter()?.filter
        val adjust = azuAdjust.copy()
        // azu27 第五輪（Codex 第 13 項）：只放掉現在看不到的裁切畫面。預覽、濾鏡清單（選了哪個濾鏡）留到存好才跟著畫面關掉：
        // 原本先全部清掉，存檔被擋下（EXIF 讀不到、媒體庫查不到）回到編輯畫面時濾鏡不見了，只套濾鏡的按返回也不會問要不要放棄
        azuFreeHiddenCrop()
        ensureBackgroundThread {
            try {
                val original = getOriginalBitmap()
                currentFilter?.processFilter(original)
                callback(AzuAdjust.apply(original, adjust))
            } catch (_: OutOfMemoryError) {
                toast(org.fossify.commons.R.string.out_of_memory_error)
            } catch (e: Exception) {
                // Azu 相簿：圖片讀不到（被刪掉、記憶體不夠被包成別的錯）時只提示，不要閃退
                showErrorToast(e)
            }
        }
    }

    private fun saveFilteredImage(overwrite: Boolean) {
        if (overwrite) {
            withFilteredImage {
                saveBitmap(true, it)
            }
        } else {
            resolveSaveAsPath { path ->
                // Azu 相簿：跟其他模式的副本一樣，在相簿縮圖上標成「編輯過」（azu27 第五輪：存好才標，見 azuAfterBitmapSaved）
                withFilteredImage {
                    saveBitmapToPath(it, path, showSavingToast = true, markCopy = !isCropIntent)
                }
            }
        }
    }

    /** Azu 相簿：打開編輯器時直接是上次用的工具（例如上次加字，這次一打開就是加字）。只記在這台手機 */
    private fun azuRestoreLastTool() {
        if (isCropIntent) return
        AzuQuickEdit.lastDrawTool(this)?.let {
            binding.editorDrawCanvas.tool = it
            updateAzuMarkupButtons()
        }
    }

    /** 圖第一次載入好時呼叫：打開上次用的那一類工具。回傳 false 表示沒記過（照原本的預設） */
    private fun azuRestoreLastAction(): Boolean {
        if (isCropIntent) return false
        val action = AzuQuickEdit.lastAction(this)
        val known = listOf(PRIMARY_ACTION_FILTER, PRIMARY_ACTION_CROP_ROTATE, PRIMARY_ACTION_DRAW, PRIMARY_ACTION_ADJUST, PRIMARY_ACTION_GEOMETRY)
        if (action !in known) return false
        currPrimaryAction = action
        updatePrimaryActionButtons()
        return true
    }

    /**
     * Azu 相簿：「傳送」：另存一張（原圖不動，拍攝日期、檔案時間照抄原檔），存好直接跳出分享選單、
     * 不問存檔方式也不跳另存對話框；分享出去的那份照設定去掉位置。分享進來的圖一樣另存到「圖片」。
     */
    private fun azuSend() {
        if (azuChaining) {
            toast(R.string.azu_loading_image)
            return
        }
        // 存檔要一點時間，連按兩下會存兩張、跳兩次分享選單：3 秒內再按不理它
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - azuLastSendAt < 3000L) return
        azuLastSendAt = now
        azuShareAfterSave = true
        azuSendDirect = true
        startSaveFlow(overwrite = false)
    }

    private fun getFiltersAdapter(): FiltersAdapter? {
        return binding.bottomEditorFilterActions.bottomActionsFilterList.adapter as? FiltersAdapter
    }

    private fun setupBottomActions() {
        setupPrimaryActionButtons()
        setupCropRotateActionButtons()
        setupAspectRatioButtons()
        setupDrawButtons()
        setupAzuAdjust()
        setupAzuGeometry()
    }

    private fun setupPrimaryActionButtons() {
        binding.bottomEditorPrimaryActions.bottomPrimaryFilter.setOnClickListener {
            bottomFilterClicked()
        }

        binding.bottomEditorPrimaryActions.bottomPrimaryCropRotate.setOnClickListener {
            bottomCropRotateClicked()
        }

        binding.bottomEditorPrimaryActions.bottomPrimaryDraw.setOnClickListener {
            bottomDrawClicked()
        }

        // Azu 相簿
        binding.bottomEditorPrimaryActions.azuPrimaryAdjust.setOnClickListener { azuPrimaryClicked(PRIMARY_ACTION_ADJUST) }
        binding.bottomEditorPrimaryActions.azuPrimaryGeometry.setOnClickListener { azuPrimaryClicked(PRIMARY_ACTION_GEOMETRY) }
        binding.bottomEditorPrimaryActions.azuPrimaryAdjust.showContentDescriptionOnLongClick()
        binding.bottomEditorPrimaryActions.azuPrimaryGeometry.showContentDescriptionOnLongClick()
        arrayOf(
            binding.bottomEditorPrimaryActions.bottomPrimaryFilter,
            binding.bottomEditorPrimaryActions.bottomPrimaryCropRotate,
            binding.bottomEditorPrimaryActions.bottomPrimaryDraw
        ).forEach {
            it.showContentDescriptionOnLongClick()
        }
    }

    private fun bottomFilterClicked() {
        currPrimaryAction = if (currPrimaryAction == PRIMARY_ACTION_FILTER) {
            PRIMARY_ACTION_NONE
        } else {
            PRIMARY_ACTION_FILTER
        }
        updatePrimaryActionButtons()
    }

    private fun bottomCropRotateClicked() {
        currPrimaryAction = if (currPrimaryAction == PRIMARY_ACTION_CROP_ROTATE) {
            PRIMARY_ACTION_NONE
        } else {
            PRIMARY_ACTION_CROP_ROTATE
        }
        updatePrimaryActionButtons()
    }

    private fun bottomDrawClicked() {
        currPrimaryAction = if (currPrimaryAction == PRIMARY_ACTION_DRAW) {
            PRIMARY_ACTION_NONE
        } else {
            PRIMARY_ACTION_DRAW
        }
        updatePrimaryActionButtons()
    }

    private fun setupCropRotateActionButtons() {
        binding.bottomEditorCropRotateActions.bottomRotate.setOnClickListener {
            binding.cropImageView.rotateImage(90)
        }

        binding.bottomEditorCropRotateActions.bottomResize.beGoneIf(isCropIntent)
        binding.bottomEditorCropRotateActions.bottomResize.setOnClickListener {
            resizeImage()
        }

        binding.bottomEditorCropRotateActions.bottomFlipHorizontally.setOnClickListener {
            binding.cropImageView.flipImageHorizontally()
        }

        binding.bottomEditorCropRotateActions.bottomFlipVertically.setOnClickListener {
            binding.cropImageView.flipImageVertically()
        }

        binding.bottomEditorCropRotateActions.bottomAspectRatio.setOnClickListener {
            currCropRotateAction = if (currCropRotateAction == CROP_ROTATE_ASPECT_RATIO) {
                binding.cropImageView.guidelines = CropImageView.Guidelines.OFF
                binding.bottomAspectRatios.root.beGone()
                CROP_ROTATE_NONE
            } else {
                binding.cropImageView.guidelines = CropImageView.Guidelines.ON
                binding.bottomAspectRatios.root.beVisible()
                CROP_ROTATE_ASPECT_RATIO
            }
            updateCropRotateActionButtons()
        }

        arrayOf(
            binding.bottomEditorCropRotateActions.bottomRotate,
            binding.bottomEditorCropRotateActions.bottomResize,
            binding.bottomEditorCropRotateActions.bottomFlipHorizontally,
            binding.bottomEditorCropRotateActions.bottomFlipVertically,
            binding.bottomEditorCropRotateActions.bottomAspectRatio
        ).forEach {
            it.showContentDescriptionOnLongClick()
        }
    }

    private fun setupAspectRatioButtons() {
        binding.bottomAspectRatios.bottomAspectRatioFree.setOnClickListener {
            updateAspectRatio(ASPECT_RATIO_FREE)
        }

        binding.bottomAspectRatios.bottomAspectRatioOneOne.setOnClickListener {
            updateAspectRatio(ASPECT_RATIO_ONE_ONE)
        }

        binding.bottomAspectRatios.bottomAspectRatioFourThree.setOnClickListener {
            updateAspectRatio(ASPECT_RATIO_FOUR_THREE)
        }

        binding.bottomAspectRatios.bottomAspectRatioSixteenNine.setOnClickListener {
            updateAspectRatio(ASPECT_RATIO_SIXTEEN_NINE)
        }

        binding.bottomAspectRatios.bottomAspectRatioOther.setOnClickListener {
            OtherAspectRatioDialog(this, lastOtherAspectRatio) {
                lastOtherAspectRatio = it
                config.lastEditorCropOtherAspectRatioX = it.first
                config.lastEditorCropOtherAspectRatioY = it.second
                updateAspectRatio(ASPECT_RATIO_OTHER)
            }
        }

        updateAspectRatioButtons()
    }

    private fun setupDrawButtons() {
        updateDrawColor(config.lastEditorDrawColor)
        binding.bottomEditorDrawActions.bottomDrawWidth.progress = config.lastEditorBrushSize
        updateBrushSize(config.lastEditorBrushSize)

        binding.bottomEditorDrawActions.bottomDrawColorClickable.setOnClickListener {
            ColorPickerDialog(this, drawColor) { wasPositivePressed, color ->
                if (wasPositivePressed) {
                    updateDrawColor(color)
                    // Azu 相簿：有選取文字的話，那段文字也換成這個顏色
                    binding.editorDrawCanvas.applyColorToSelection(color)
                }
            }
        }

        // Azu 相簿：拖粗細時畫面中央顯示實際大小的圓點，放手 0.5 秒後淡出
        binding.bottomEditorDrawActions.bottomDrawWidth.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                config.lastEditorBrushSize = progress
                updateBrushSize(progress)
                if (fromUser) {
                    binding.editorDrawCanvas.showSizePreview()
                    // 不是用手指拖（TalkBack、鍵盤調整）時不會有「放開」事件，要自己排淡出
                    if (!azuDraggingWidth) binding.editorDrawCanvas.hideSizePreviewSoon()
                }
            }

            override fun onStartTrackingTouch(seekBar: android.widget.SeekBar) {
                azuDraggingWidth = true
                binding.editorDrawCanvas.showSizePreview()
            }

            override fun onStopTrackingTouch(seekBar: android.widget.SeekBar) {
                azuDraggingWidth = false
                binding.editorDrawCanvas.hideSizePreviewSoon()
            }
        })

        binding.bottomEditorDrawActions.bottomDrawUndo.setOnClickListener {
            binding.editorDrawCanvas.undo()
        }

        setupAzuMarkupTools()
    }

    // Azu 相簿：畫圖工具（手繪、直線、箭頭、方框、圓框、馬賽克、文字）
    private fun azuToolButtons() = binding.bottomEditorDrawActions.let {
        listOf(
            it.azuToolPen to AzuMarkupView.Tool.PEN,
            it.azuToolLine to AzuMarkupView.Tool.LINE,
            it.azuToolArrow to AzuMarkupView.Tool.ARROW,
            it.azuToolRect to AzuMarkupView.Tool.RECT,
            it.azuToolOval to AzuMarkupView.Tool.OVAL,
            it.azuToolMosaic to AzuMarkupView.Tool.MOSAIC,
            it.azuToolText to AzuMarkupView.Tool.TEXT,
        )
    }

    private fun setupAzuMarkupTools() {
        val canvas = binding.editorDrawCanvas
        val actions = binding.bottomEditorDrawActions
        azuToolButtons().forEach { (button, tool) ->
            button.showContentDescriptionOnLongClick()
            button.setOnClickListener {
                // 第一次切到文字工具時，提醒一下文字放上去之後還能怎麼改
                if (canvas.tool == tool && canvas.toolActive) {
                    // 開關式：再點一次正在用的工具就關掉，之後單指是移動畫面
                    canvas.toolActive = false
                    if (!azuToolOffHintShown) {
                        azuToolOffHintShown = true
                        AzuQuickEdit.showToolOffHintIfNeeded(this)
                    }
                } else {
                    if (tool == AzuMarkupView.Tool.TEXT && canvas.tool != tool && !azuTextHintShown) {
                        azuTextHintShown = true
                        toast(R.string.azu_text_tool_hint, android.widget.Toast.LENGTH_LONG)
                    }
                    canvas.tool = tool
                    canvas.toolActive = true
                    AzuQuickEdit.setLastDrawTool(this, tool)
                }
                updateAzuMarkupButtons()
            }
        }

        actions.azuToolFill.showContentDescriptionOnLongClick()
        actions.azuToolFill.setOnClickListener {
            canvas.toggleFilled()
            updateAzuMarkupButtons()
        }

        // 文字工具那一排：粗體、斜體、描邊（有選文字就改那段，沒選就是之後新加的字）、改內容、刪除
        listOf(actions.azuTextBold, actions.azuTextItalic, actions.azuTextOutline, actions.azuTextEdit, actions.azuTextDelete)
            .forEach { it.showContentDescriptionOnLongClick() }
        actions.azuTextBold.setOnClickListener { canvas.toggleTextBold() }
        actions.azuTextItalic.setOnClickListener { canvas.toggleTextItalic() }
        actions.azuTextOutline.setOnClickListener { canvas.toggleTextOutline() }
        actions.azuTextEdit.setOnClickListener { canvas.editSelectedText() }
        actions.azuTextDelete.setOnClickListener { canvas.deleteSelectedText() }

        actions.azuDrawRedo.setOnClickListener { canvas.redo() }
        canvas.onHistoryChanged = { updateAzuMarkupButtons() }
        canvas.onSelectionChanged = { updateAzuMarkupButtons() }
        canvas.onTextRequest = { existing, done -> askAzuText(existing, done) }
        updateAzuMarkupButtons()
    }

    /**
     * Azu 相簿：工具列最上面那一排壓在底部漸層最淡的地方。原本固定用白色，
     * 淺色主題（背景是白的）時幾乎看不到，所以改成跟著主題的文字顏色：深色主題還是接近白色，淺色主題是深色。
     */
    private fun azuTopRowColor() = getProperTextColor()

    private fun updateAzuMarkupButtons() {
        val canvas = binding.editorDrawCanvas
        val actions = binding.bottomEditorDrawActions
        val primary = getProperPrimaryColor()
        val idle = azuTopRowColor()
        azuToolButtons().forEach { (button, tool) ->
            // 開著的工具：主題色圖示＋圓形底色；工具關著時全部一般顏色，一眼看得出現在能不能畫
            val on = tool == canvas.tool && canvas.toolActive
            button.applyColorFilter(if (on) primary else idle)
            azuSetToolHighlight(button, on, primary)
            button.isSelected = on
        }
        val selectedText = canvas.selectedText
        val shownFilled = selectedText?.filled ?: canvas.filled
        actions.azuToolFill.setImageResource(if (shownFilled) R.drawable.azu_ic_fill_on else R.drawable.azu_ic_fill_off)
        actions.azuToolFill.applyColorFilter(idle)
        // 第二排的復原／取消復原也一樣（淺色主題時白色壓在淺灰上很淡）
        actions.bottomDrawUndo.applyColorFilter(idle)
        actions.azuDrawRedo.applyColorFilter(idle)
        // 空心／實心只對方框、圓框、文字有用
        val fillUseful = canvas.tool == AzuMarkupView.Tool.RECT || canvas.tool == AzuMarkupView.Tool.OVAL || canvas.tool == AzuMarkupView.Tool.TEXT
        actions.azuToolFill.alpha = if (fillUseful) 1f else 0.35f
        actions.bottomDrawUndo.alpha = if (canvas.canUndo) 1f else 0.35f
        actions.azuDrawRedo.alpha = if (canvas.canRedo) 1f else 0.35f

        // 文字工具那一排：按下去的狀態看選取的文字，沒選就看新字的預設
        val textTool = canvas.tool == AzuMarkupView.Tool.TEXT && canvas.toolActive
        // 停在文字工具時，關掉也保留這一排的高度（隱形），開關文字工具時畫面才不會跳
        actions.azuTextStyleRow.visibility = when {
            textTool -> View.VISIBLE
            canvas.tool == AzuMarkupView.Tool.TEXT -> View.INVISIBLE
            else -> View.GONE
        }
        if (textTool) {
            actions.azuTextBold.setTextColor(if (selectedText?.bold ?: canvas.textBold) primary else idle)
            actions.azuTextItalic.setTextColor(if (selectedText?.italic ?: canvas.textItalic) primary else idle)
            actions.azuTextOutline.setTextColor(if (selectedText?.outline ?: canvas.textOutline) primary else idle)
            actions.azuTextEdit.applyColorFilter(idle)
            actions.azuTextDelete.applyColorFilter(idle)
            val hasSelection = selectedText != null
            actions.azuTextEdit.alpha = if (hasSelection) 1f else 0.35f
            actions.azuTextDelete.alpha = if (hasSelection) 1f else 0.35f
            actions.azuTextEdit.isEnabled = hasSelection
            actions.azuTextDelete.isEnabled = hasSelection
        }
        azuUpdateHistoryButtons()
    }

    /** 工具按鈕開著時在圖示後面墊一個圓（保留原本按下去的水波紋） */
    private fun azuSetToolHighlight(button: android.widget.ImageView, on: Boolean, primary: Int) {
        val ripple = azuToolRipples.getOrPut(button) { button.background }
        if (!on) {
            if (button.background !== ripple) button.background = ripple
            return
        }
        val w = button.layoutParams.width.takeIf { it > 0 } ?: button.width
        val h = button.layoutParams.height.takeIf { it > 0 } ?: button.height
        val d = (minOf(w, h) - 2 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val circle = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(primary, 0x40))
            setStroke((1.5f * resources.displayMetrics.density).toInt(), androidx.core.graphics.ColorUtils.setAlphaComponent(primary, 0xB0))
        }
        val inset = android.graphics.drawable.InsetDrawable(circle, (w - d) / 2, (h - d) / 2, (w - d) / 2, (h - d) / 2)
        button.background = if (ripple != null) android.graphics.drawable.LayerDrawable(arrayOf(inset, ripple)) else inset
    }

    private fun askAzuText(existing: String?, done: (String) -> Unit) {
        val input = com.google.android.material.textfield.TextInputEditText(this).apply {
            setText(existing ?: "")
            setSelection(text?.length ?: 0)
            minLines = 1
            maxLines = 5
            textSize = 18f
        }
        val holder = android.widget.FrameLayout(this).apply {
            val pad = resources.getDimensionPixelSize(org.fossify.commons.R.dimen.activity_margin)
            setPadding(pad, pad, pad, 0)
            addView(input)
        }
        if (existing != null) input.hint = getString(R.string.azu_text_edit_hint)
        getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ -> done(input.text?.toString() ?: "") }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                setupDialogStuff(holder, this, R.string.azu_enter_text) { dialog ->
                    dialog.showKeyboard(input)
                }
            }
    }

    private fun updateBrushSize(percent: Int) {
        binding.editorDrawCanvas.sizePercent = percent
        val scale = max(0.03f, percent / 100f)
        binding.bottomEditorDrawActions.bottomDrawColor.scaleX = scale
        binding.bottomEditorDrawActions.bottomDrawColor.scaleY = scale
    }

    private fun updatePrimaryActionButtons() {
        // Azu 相簿：換到別的模式前，先把目前的改動接下去
        if (azuMaybeChain()) return
        azuLastAction = currPrimaryAction
        if (!isCropIntent) AzuQuickEdit.setLastAction(this, currPrimaryAction)
        if (binding.cropImageView.isGone() && currPrimaryAction == PRIMARY_ACTION_CROP_ROTATE) {
            loadCropImageView()
        } else if (binding.defaultImageView.isGone() && (currPrimaryAction == PRIMARY_ACTION_FILTER || currPrimaryAction == PRIMARY_ACTION_ADJUST)) {
            loadDefaultImageView()
        } else if (binding.azuGeometryView.isGone() && currPrimaryAction == PRIMARY_ACTION_GEOMETRY) {
            azuLoadGeometryView()
        } else if (binding.editorDrawCanvas.isGone() && currPrimaryAction == PRIMARY_ACTION_DRAW) {
            loadDrawCanvas()
            // 每次進畫圖模式都開著上次用的工具（沒記過是手繪），進來就能畫
            binding.editorDrawCanvas.tool = AzuQuickEdit.lastDrawTool(this) ?: AzuMarkupView.Tool.PEN
            binding.editorDrawCanvas.toolActive = true
            updateAzuMarkupButtons()
        }

        arrayOf(
            binding.bottomEditorPrimaryActions.bottomPrimaryFilter,
            binding.bottomEditorPrimaryActions.bottomPrimaryCropRotate,
            binding.bottomEditorPrimaryActions.bottomPrimaryDraw,
            binding.bottomEditorPrimaryActions.azuPrimaryAdjust,
            binding.bottomEditorPrimaryActions.azuPrimaryGeometry
        ).forEach {
            it.applyColorFilter(Color.WHITE)
        }

        val currentPrimaryActionButton = when (currPrimaryAction) {
            PRIMARY_ACTION_FILTER -> binding.bottomEditorPrimaryActions.bottomPrimaryFilter
            PRIMARY_ACTION_CROP_ROTATE -> binding.bottomEditorPrimaryActions.bottomPrimaryCropRotate
            PRIMARY_ACTION_DRAW -> binding.bottomEditorPrimaryActions.bottomPrimaryDraw
            PRIMARY_ACTION_ADJUST -> binding.bottomEditorPrimaryActions.azuPrimaryAdjust
            PRIMARY_ACTION_GEOMETRY -> binding.bottomEditorPrimaryActions.azuPrimaryGeometry
            else -> null
        }

        currentPrimaryActionButton?.applyColorFilter(getProperPrimaryColor())
        binding.bottomEditorFilterActions.root.beVisibleIf(currPrimaryAction == PRIMARY_ACTION_FILTER)
        binding.bottomEditorCropRotateActions.root.beVisibleIf(currPrimaryAction == PRIMARY_ACTION_CROP_ROTATE)
        binding.bottomEditorDrawActions.root.beVisibleIf(currPrimaryAction == PRIMARY_ACTION_DRAW)
        binding.azuEditorAdjustActions.root.beVisibleIf(currPrimaryAction == PRIMARY_ACTION_ADJUST)
        binding.azuEditorGeometryActions.root.beVisibleIf(currPrimaryAction == PRIMARY_ACTION_GEOMETRY)

        if (currPrimaryAction == PRIMARY_ACTION_FILTER && binding.bottomEditorFilterActions.bottomActionsFilterList.adapter == null) {
            ensureBackgroundThread {
                val thumbnailSize = resources.getDimension(R.dimen.bottom_filters_thumbnail_size).toInt()

                val bitmap = try {
                    Glide.with(this)
                        .asBitmap()
                        .load(uri)
                        .apply(RequestOptions().skipMemoryCache(true).diskCacheStrategy(DiskCacheStrategy.NONE))
                        .listener(object : RequestListener<Bitmap> {
                            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Bitmap>, isFirstResource: Boolean): Boolean {
                                showErrorToast(e.toString())
                                return false
                            }

                            override fun onResourceReady(
                                resource: Bitmap,
                                model: Any,
                                target: Target<Bitmap>,
                                dataSource: DataSource,
                                isFirstResource: Boolean
                            ) = false
                        })
                        .submit(thumbnailSize, thumbnailSize)
                        .get()
                } catch (e: GlideException) {
                    showErrorToast(e)
                    finish()
                    return@ensureBackgroundThread
                }

                runOnUiThread {
                    val filterThumbnailsManager = FilterThumbnailsManager()
                    filterThumbnailsManager.clearThumbs()

                    val noFilter = Filter(getString(org.fossify.commons.R.string.none))
                    filterThumbnailsManager.addThumb(FilterItem(bitmap, noFilter))

                    FilterPack.getFilterPack(this).forEach {
                        val filterItem = FilterItem(bitmap, it)
                        filterThumbnailsManager.addThumb(filterItem)
                    }

                    val filterItems = filterThumbnailsManager.processThumbs()
                    val adapter = FiltersAdapter(applicationContext, filterItems) {
                        val layoutManager = binding.bottomEditorFilterActions.bottomActionsFilterList.layoutManager as LinearLayoutManager
                        applyFilter(filterItems[it])

                        if (it == layoutManager.findLastCompletelyVisibleItemPosition() || it == layoutManager.findLastVisibleItemPosition()) {
                            binding.bottomEditorFilterActions.bottomActionsFilterList.smoothScrollBy(thumbnailSize, 0)
                        } else if (it == layoutManager.findFirstCompletelyVisibleItemPosition() || it == layoutManager.findFirstVisibleItemPosition()) {
                            binding.bottomEditorFilterActions.bottomActionsFilterList.smoothScrollBy(-thumbnailSize, 0)
                        }
                    }

                    binding.bottomEditorFilterActions.bottomActionsFilterList.adapter = adapter
                    adapter.notifyDataSetChanged()
                }
            }
        }

        if (currPrimaryAction != PRIMARY_ACTION_CROP_ROTATE) {
            binding.bottomAspectRatios.root.beGone()
            currCropRotateAction = CROP_ROTATE_NONE
        }
        updateCropRotateActionButtons()
    }

    private fun applyFilter(filterItem: FilterItem) {
        val newBitmap = Bitmap.createBitmap(filterInitialBitmap!!)
        azuFilteredPreview = filterItem.filter.processFilter(newBitmap)
        binding.defaultImageView.setImageBitmap(azuFilteredPreview)
        azuRefreshAdjustPreview()
    }

    private fun updateAspectRatio(aspectRatio: Int) {
        currAspectRatio = aspectRatio
        config.lastEditorCropAspectRatio = aspectRatio
        updateAspectRatioButtons()

        binding.cropImageView.apply {
            if (aspectRatio == ASPECT_RATIO_FREE) {
                setFixedAspectRatio(false)
            } else {
                val newAspectRatio = when (aspectRatio) {
                    ASPECT_RATIO_ONE_ONE -> Pair(1f, 1f)
                    ASPECT_RATIO_FOUR_THREE -> Pair(4f, 3f)
                    ASPECT_RATIO_SIXTEEN_NINE -> Pair(16f, 9f)
                    else -> Pair(lastOtherAspectRatio!!.first, lastOtherAspectRatio!!.second)
                }

                setAspectRatio(newAspectRatio.first.toInt(), newAspectRatio.second.toInt())
            }
        }
    }

    private fun updateAspectRatioButtons() {
        arrayOf(
            binding.bottomAspectRatios.bottomAspectRatioFree,
            binding.bottomAspectRatios.bottomAspectRatioOneOne,
            binding.bottomAspectRatios.bottomAspectRatioFourThree,
            binding.bottomAspectRatios.bottomAspectRatioSixteenNine,
            binding.bottomAspectRatios.bottomAspectRatioOther,
        ).forEach {
            it.setTextColor(azuTopRowColor())
        }

        val currentAspectRatioButton = when (currAspectRatio) {
            ASPECT_RATIO_FREE -> binding.bottomAspectRatios.bottomAspectRatioFree
            ASPECT_RATIO_ONE_ONE -> binding.bottomAspectRatios.bottomAspectRatioOneOne
            ASPECT_RATIO_FOUR_THREE -> binding.bottomAspectRatios.bottomAspectRatioFourThree
            ASPECT_RATIO_SIXTEEN_NINE -> binding.bottomAspectRatios.bottomAspectRatioSixteenNine
            else -> binding.bottomAspectRatios.bottomAspectRatioOther
        }

        currentAspectRatioButton.setTextColor(getProperPrimaryColor())
    }

    private fun updateCropRotateActionButtons() {
        arrayOf(binding.bottomEditorCropRotateActions.bottomAspectRatio).forEach {
            it.applyColorFilter(Color.WHITE)
        }

        val primaryActionView = when (currCropRotateAction) {
            CROP_ROTATE_ASPECT_RATIO -> binding.bottomEditorCropRotateActions.bottomAspectRatio
            else -> null
        }

        primaryActionView?.applyColorFilter(getProperPrimaryColor())
    }

    private fun updateDrawColor(color: Int) {
        drawColor = color
        binding.bottomEditorDrawActions.bottomDrawColor
            .setFillWithStroke(color, getProperBackgroundColor())
        config.lastEditorDrawColor = color
        binding.editorDrawCanvas.color = color
    }

    private fun resizeImage() {
        val point = getAreaSize()
        if (point == null) {
            toast(org.fossify.commons.R.string.unknown_error_occurred)
            return
        }

        ResizeDialog(this, point) {
            resizeWidth = it.x
            resizeHeight = it.y
            cropImage()
        }
    }

    private fun shouldCropSquare(): Boolean {
        val extras = intent.extras
        return if (extras != null && extras.containsKey(ASPECT_X) && extras.containsKey(ASPECT_Y)) {
            extras.getInt(ASPECT_X) == extras.getInt(ASPECT_Y)
        } else {
            false
        }
    }

    private fun getAreaSize(): Point? {
        val rect = binding.cropImageView.cropRect ?: return null
        val rotation = binding.cropImageView.rotatedDegrees
        return if (rotation == 0 || rotation == 180) {
            Point(rect.width(), rect.height())
        } else {
            Point(rect.height(), rect.width())
        }
    }

    private fun resolveSaveAsPath(callback: (String) -> Unit) {
        // Azu 相簿：「傳送」不跳對話框，直接用對話框本來會填的位置（檔名_1、_2…，不會蓋掉別的檔）
        fun ask(proposed: String, append: Boolean) {
            val path = azuCopyTarget(proposed)
            if (azuSendDirect) {
                ensureWritablePath(targetPath = AzuQuickEdit.copyPath(this, path, append), confirmOverwrite = false) { callback(it) }
            } else {
                SaveAsDialog(this, path, append, callback = callback)
            }
        }
        runOnUiThread {
            resolveUriScheme(
                uri = saveUri,
                onPath = {
                    ask(it, true)
                },
                onContentUri = {
                    if (azuSharedIn) {
                        ask(azuSharedInSavePath(it), true)
                    } else {
                        val (path, append) = proposeNewFilePath(it)
                        ask(path, append)
                    }
                }
            )
        }
    }

    private fun saveBitmap(overwrite: Boolean, bitmap: Bitmap, showSavingToast: Boolean = true) {
        if (overwrite) {
            resolveUriScheme(
                uri = saveUri,
                onPath = { path ->
                    ensureWritablePath(targetPath = path, confirmOverwrite = false) { target ->
                        // Azu 相簿：覆蓋前先把原圖留一份（之後可以在看圖頁復原），在 saveBitmapToPath 裡檢查完 EXIF、拍攝時間才做。
                        // azu27 第五輪（Claude 第 3 項、Codex 第 7 項）：原本在這裡先備份、之後才檢查，被擋下也會留下一份
                        // （日期可能沒記到），之後重試不會再記，照片還被標成「編輯過」
                        saveBitmapToPath(bitmap, target, showSavingToast)
                    }
                },
                onContentUri = { contentUri ->
                    saveBitmapToContentUri(bitmap, contentUri, showSavingToast, isCropCommit = false)
                }
            )
        } else {
            resolveSaveAsPath { path ->
                // Azu 相簿：副本在相簿縮圖上也標成「編輯過」（azu27 第五輪：存好才標，被擋下的不標，見 azuAfterBitmapSaved）
                saveBitmapToPath(bitmap, path, showSavingToast, markCopy = !isCropIntent)
            }
        }
    }

    private fun finishCropResultForContent(uri: Uri) {
        val result = Intent().apply {
            data = uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        setResult(RESULT_OK, result)
        finish()
    }

    /**
     * 存濾鏡、調整的圖之前放掉看不到的裁切畫面（這兩個模式用不到它；回到裁切時 updatePrimaryActionButtons 會重新載入）。
     * azu27 第五輪（Codex 第 13 項）：原本的 freeMemory 連預覽、濾鏡清單都清掉，存檔沒成功回到編輯畫面時改動就不見了
     */
    private fun azuFreeHiddenCrop() {
        if (binding.cropImageView.isGone()) binding.cropImageView.setImageBitmap(null)
    }

    /**
     * azu27 第五輪（Codex 第 10 項）：一次存檔自己的狀態（原本是 Activity 共用欄位，重疊的存檔會互相蓋掉）。
     * [newFileTime] 存成新檔時的修改時間（原圖的）；蓋掉已經存在的檔是那個檔寫入前的 + 1 秒，由 AzuSafeWrite 在寫入鎖裡算、改，記到 [stamp]
     */
    private class AzuSaveJob(
        val takenBefore: org.fossify.gallery.azu.AzuDateTakenKeep.Snapshot?,
        val takenOp: Long,
        val newFileTime: Long,
        val markCopy: Boolean,
        /** azu27 第九輪（實測發現的舊問題①）：這次存檔才新建的原圖備份；沒存成、照片確定沒被動到就撤掉（azuSaveFailed） */
        val freshBackup: AzuOriginals.Fresh? = null,
    ) {
        val stamp = AzuSafeWrite.Stamp()
    }

    /** [markCopy]：存成副本，存好之後在相簿縮圖上標成「編輯過」（被擋下、沒存成的不標） */
    private fun saveBitmapToPath(bitmap: Bitmap, path: String, showSavingToast: Boolean, markCopy: Boolean = false) {
        ensureBackgroundThread {
            // azu27 第七輪（Codex 第 16 項）：整次存檔（記拍攝時間、備份原圖、寫、提交、收尾）在要寫的那張和原圖的操作鎖裡做，
            // 同一張照片的編輯、旋轉、縮小、復原一個接一個；還沒拿鎖就拿了再進來一次（見 AzuPhotoOp）
            val photos = listOfNotNull(path, azuSourceFile()?.absolutePath)
            if (!org.fossify.gallery.azu.AzuPhotoOp.holds(photos)) {
                org.fossify.gallery.azu.AzuPhotoOp.run(photos) { saveBitmapToPath(bitmap, path, showSavingToast, markCopy) }
                return@ensureBackgroundThread
            }
            // azu27 第九輪（實測發現的舊問題①）：這次才新建的原圖備份記在這裡，沒存成就撤掉（見 azuSaveFailed）
            val freshBackup = AzuOriginals.Fresh()
            try {
                val file = File(path)
                val overwritingSource = azuIsSourcePath(file.absolutePath)
                // azu27 第七輪（Codex 第 16 項）：要蓋掉的就是正在編輯的這張，可是它從打開編輯器到現在被寫過：不蓋，請使用者存副本。
                // azu27 第十二輪（Codex 抽查：Android 11 以上第一次覆蓋原檔失敗）：順序改成「核對開圖版本 → 補上一次欠的修改時間 →
                // 才記這次存檔的版本」（AzuPhotoOp.baselineForSave）。原本先記版本，AzuSafeWrite.replace 進去才補：這裡已經拿到
                // 系統的寫入授權所以補得成，修改時間就在記完之後變了，退到直接寫的那條核對版本時被當成「被別人改過」，
                // 開圖版本也從此對不上。補完版本有變、又證明不了是這次補成的（回傳 null），照「被改過」處理
                val baseline = org.fossify.gallery.azu.AzuPhotoOp.baselineForSave(file.absolutePath, if (overwritingSource) azuSourceVersion else null)
                if (baseline == null) {
                    toast(R.string.azu_edit_source_changed, android.widget.Toast.LENGTH_LONG)
                    return@ensureBackgroundThread
                }
                if (overwritingSource) azuSourceVersion = baseline.opened
                val seen = baseline.seen
                // Codex 審查 12/25 第 5 項：原圖 EXIF 讀不到（出錯，不是本來就沒有）就不寫。
                // azu27 審查（Codex 第 6 項）：另存新檔也一樣（副本的拍攝日期也不能不見），只有裁切給別的 App 不管
                if (!org.fossify.gallery.azu.AzuIntentGuard.mayWrite(!isCropIntent, azuExifReadFailed, datesVerified = true)) {
                    toast(azuDateFailedMessage(overwritingSource), android.widget.Toast.LENGTH_LONG)
                    return@ensureBackgroundThread
                }
                // 寫檔之前記下拍攝時間（azu27 審查第 6 項）：只有真的覆蓋原圖才記它自己的；
                // 另存成新檔、或另存時蓋掉別張已經存在的檔，內容和 EXIF 都是原圖的，記原圖的值
                val snap = org.fossify.gallery.azu.AzuDateTakenKeep.snapshot(this, azuSourceFile()?.absolutePath, azuSourceUri, file.absolutePath)
                // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的拍攝時間，存完就放不回去：不存（原檔不動、也不先備份）
                if (!isCropIntent && org.fossify.commons.helpers.AzuTakenKeep.mustStop(snap.store)) {
                    // azu27 第五輪（Claude 第 5 項）：說清楚這次沒存、編輯內容還在（原本說「照片留在原處」）
                    toast(R.string.azu_edit_taken_unknown, android.widget.Toast.LENGTH_LONG)
                    return@ensureBackgroundThread
                }
                // Azu 相簿：要蓋掉一個已經存在的檔案（「儲存」覆蓋，或另存時選了已有的檔名）一律先備份，備份失敗就不寫
                // azu27 第五輪（Codex 第 7 項）：Android 8～10 查不到要蓋掉的那張現在的拍攝時間也不寫（日後復原放不回去）
                if (file.exists()) {
                    when (AzuOriginals.backupOrWhy(this, path, fresh = freshBackup)) {
                        AzuOriginals.Backup.DONE -> Unit
                        AzuOriginals.Backup.DATE_UNKNOWN -> {
                            toast(R.string.azu_edit_taken_unknown, android.widget.Toast.LENGTH_LONG)
                            return@ensureBackgroundThread
                        }
                        AzuOriginals.Backup.FAILED -> {
                            toast(R.string.azu_backup_failed)
                            return@ensureBackgroundThread
                        }
                    }
                }
                val job = AzuSaveJob(
                    takenBefore = snap,
                    // 裁切給別的 App 只照系統掃描，不登記
                    // azu27 第十輪（Codex 抽查 (a)）：own＝這次寫進去的是照這個檔自己編輯的（覆蓋原圖）；另存蓋到別張上、
                    // 原圖路徑不知道都不是——原圖備份靠它記「這個路徑有沒有被別張的內容蓋過」（AzuOriginals.noteWritten）
                    takenOp = if (isCropIntent) 0L else org.fossify.commons.helpers.AzuTakenKeep.newOp().also {
                        org.fossify.commons.helpers.AzuTakenKeep.keep(file.absolutePath, snap.store, it, source = snap.from, own = snap.sameAs(file.absolutePath))
                    },
                    newFileTime = if (isCropIntent) 0L else azuSourceLastModified,
                    markCopy = markCopy,
                    freshBackup = freshBackup,
                )
                if (showSavingToast) {
                    toast(org.fossify.commons.R.string.saving)
                }
                // Azu 相簿：先寫到同資料夾的暫存檔、確認打得開，才一次換上；中途閃退或沒電，原檔還是完整的
                // 原本的 EXIF（拍攝日期、時區）也在暫存檔上抄好才換上：換上之後再寫 EXIF 會整個檔重寫一次，那時閃退就壞了
                when (AzuSafeWrite.replace(file, prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp.path) }, newFileTime = job.newFileTime, stamp = job.stamp) { out ->
                    azuCompressTo(bitmap, file, out)
                }) {
                    AzuSafeWrite.Result.OK -> azuAfterBitmapSaved(file, job)
                    AzuSafeWrite.Result.FAILED -> azuSaveFailed(file, job, azuReplaceFailMessage(path, job.stamp))
                    AzuSafeWrite.Result.PENDING -> azuSavePending(file, job)
                    AzuSafeWrite.Result.NO_DIRECT_ACCESS -> when (
                        // 記憶卡這類只能走系統文件介面的位置：一樣先寫暫存檔再用 renameDocument 換上
                        AzuSafeWrite.replaceViaSaf(this, file, prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp) }, newFileTime = job.newFileTime, stamp = job.stamp) { out ->
                            azuCompressTo(bitmap, file, out)
                        }
                    ) {
                        AzuSafeWrite.Result.OK -> azuAfterBitmapSaved(file, job)
                        AzuSafeWrite.Result.FAILED -> azuSaveFailed(file, job, azuReplaceFailMessage(path, job.stamp))
                        // azu27 第十六輪（Codex 抽查第十五輪 A1）：換上了卻核對不了、或換到一半：不照成功收尾，也不改走直接寫
                        AzuSafeWrite.Result.PENDING -> azuSavePending(file, job)
                        AzuSafeWrite.Result.NO_DIRECT_ACCESS -> {
                            // 換不上（檔案系統不支援改名）：直接寫（要蓋掉的檔上面已經備份）。
                            // 先在暫存區壓好、抄好 EXIF 並確認，才打開目標檔（打開就會清空），抄不進去就不碰目標檔。
                            // azu27 第六輪（原則 4、5）：跟縮小、旋轉、復原走同一個入口（azuDirectWrite → AzuSafeWrite.direct）：
                            // 先排隊問寫入授權（拒絕也會回來），拿到了才在這張的寫入鎖裡查在不在、讀寫入前的時間、存寫入前版本、
                            // 記處理中紀錄（App 被砍掉，下次開 App 放回或匯出）、打開、寫、讀回逐位元組比對、改時間。
                            // 原本先存寫入前版本才問授權（按取消那份就留在 App 裡），打開輸出、改時間也在寫入鎖外面
                            val encoded = azuEncodeWithExif(mustKeepDates = !isCropIntent, overwritingSource = overwritingSource) { azuCompressTo(bitmap, file, it) }
                            if (encoded != null) {
                                // azu27 第七輪（Codex 第 16 項）：等授權回來要核對這張還是剛剛看到的那一份（seen）、登記的拍攝時間還在
                                azuDirectWrite(path, job.newFileTime, job.stamp, staged = encoded, seen = seen, takenOp = job.takenOp) { r ->
                                    if (r.ok) azuAfterBitmapSaved(file, job) else azuSaveFailed(file, job, azuDirectFailMessage(r))
                                }
                            } else {
                                azuSaveFailed(file, job, null)
                            }
                        }
                    }
                }
            } catch (e: OutOfMemoryError) {
                AzuOriginals.dropFresh(this, path, freshBackup)
                toast(org.fossify.commons.R.string.out_of_memory_error)
            } catch (e: Exception) {
                AzuOriginals.dropFresh(this, path, freshBackup)
                showErrorToast(e)
            }
        }
    }

    /**
     * 這次沒存成（azu27 第七輪，Codex 第 16、17 項）：登記的拍攝時間拿掉（只拿這次存檔自己登記的），照原因說
     * （[message] 是 null = 已經說過了）
     */
    private fun azuSaveFailed(file: File, job: AzuSaveJob, message: String?) {
        if (job.takenOp != 0L) org.fossify.commons.helpers.AzuTakenKeep.forget(file.absolutePath, job.takenOp)
        // azu27 第九輪（實測發現的舊問題①）：這次才新建的原圖備份，照片確定沒被動到就撤掉（寫壞了放不回去的會留著）
        AzuOriginals.dropFresh(this, file.absolutePath, job.freshBackup)
        if (message != null) toast(message, android.widget.Toast.LENGTH_LONG)
    }

    /**
     * 這次存檔待確認（azu27 第十六輪，[AzuSafeWrite.Result.PENDING]）：記憶卡上換到一半、或換上了卻讀不回來核對。
     * 不寫修改時間、不提交拍攝時間、不重掃（這些等下次開 App 救回核對過內容再做，值已經記在交換紀錄裡），
     * 只拿掉這次登記的拍攝時間並告訴使用者。這次新建的原圖備份留著不撤：救回之後照片可能就是編輯後的樣子，要靠它復原
     */
    private fun azuSavePending(file: File, job: AzuSaveJob) {
        if (job.takenOp != 0L) org.fossify.commons.helpers.AzuTakenKeep.forget(file.absolutePath, job.takenOp)
        toast(R.string.azu_save_pending, android.widget.Toast.LENGTH_LONG)
    }

    /** Azu 相簿：照目標副檔名壓縮（原本是無損 WebP 就用無損），回傳壓縮有沒有成功 */
    private fun azuCompressTo(bitmap: Bitmap, file: File, out: OutputStream): Boolean {
        val (format, quality) = AzuSafeWrite.formatFor(file.absolutePath, azuSourceFile())
        return if (resizeWidth > 0 && resizeHeight > 0) {
            bitmap.scale(resizeWidth, resizeHeight, false).compress(format, quality, out)
        } else {
            bitmap.compress(format, quality, out)
        }
    }

    private fun azuSourceFile(): File? = azuSourceUri?.takeIf { it.scheme == "file" }?.path?.let { File(it) }?.takeIf { it.isFile }

    private fun azuRescueDir() = File(filesDir, AzuSafeWrite.RESCUE_DIR)

    /** 存好之後（EXIF 都在暫存檔上抄好才換上，這裡不用再寫） */
    private fun azuAfterBitmapSaved(file: File, job: AzuSaveJob) {
        azuRestoreSourceDate(file, job)
        if (job.markCopy) AzuOriginals.markEdited(this, file.absolutePath)
        setResult(RESULT_OK, intent)
        scanFinalPath(file.absolutePath, job)
    }

    private fun saveBitmapToContentUri(
        bitmap: Bitmap,
        uri: Uri,
        showSavingToast: Boolean,
        isCropCommit: Boolean,
        announce: Boolean = true,
    ) {
        // [announce]：拿了操作鎖再進來的那一次不用再說一次「儲存中」
        if (showSavingToast && announce) {
            toast(org.fossify.commons.R.string.saving)
        }

        ensureBackgroundThread {
            // azu27 第七輪（Codex 第 16 項）：整次存檔在這個位置的操作鎖裡做（對得回實際路徑就用路徑，跟用路徑寫同一張的排同一隊；
            // 對不回來只能用網址當鍵）；還沒拿鎖就拿了再進來一次
            val lockPath = try {
                getRealPathFromURI(uri)
            } catch (_: Exception) {
                null
                // azu27 第十八輪（Codex 抽查第十七輪）：記憶卡的文件網址 getRealPathFromURI 對不回來，自己照網址的格式對
                // （對得回來才跟用路徑寫同一張的排同一隊、同一把寫入鎖，「上一次還沒確認、先不再寫」也才擋得到）
            } ?: org.fossify.gallery.azu.AzuSafeWrite.pathOfDocumentUri(uri.toString())
            val opKey = listOf(lockPath ?: uri.toString())
            if (!org.fossify.gallery.azu.AzuPhotoOp.holds(opKey)) {
                org.fossify.gallery.azu.AzuPhotoOp.run(opKey) { saveBitmapToContentUri(bitmap, uri, showSavingToast, isCropCommit, announce = false) }
                return@ensureBackgroundThread
            }
            var encoded: File? = null
            try {
                val toSource = !isCropCommit && !isCropIntent && uri == azuSourceUri
                // azu27 第七輪（Codex 第 16 項）：存回正在編輯的這張，可是它從打開編輯器到現在被寫過（修改時間變了）：不蓋，請使用者存副本
                val timeNow = if (toSource) AzuKeepDates.sourceTime(this, uri) else 0L
                if (toSource && timeNow > 0L && azuSourceLastModified > 0L && !org.fossify.gallery.azu.AzuMediaDates.sameTime(timeNow, azuSourceLastModified)) {
                    toast(R.string.azu_edit_source_changed, android.widget.Toast.LENGTH_LONG)
                    return@ensureBackgroundThread
                }
                // azu27 第七輪（Codex 第 15 項）：先看輸出位置現在有沒有內容，再決定要守哪些規則（見 AzuIntentGuard.outputRules）。
                // 看不出來就不寫；已經有內容的（別的 App 指定的裁切輸出也一樣）：EXIF 日期抄不進去不寫、讀不到修改時間不寫、
                // 寫完修改時間 = 寫入前的 + 1 秒。原本別的 App 指定的輸出一律不管這些
                val presence = if (uri == azuSourceUri) AzuSafeWrite.Presence.HAS else azuUriPresence(uri)
                if (presence == AzuSafeWrite.Presence.UNKNOWN) {
                    toast(R.string.azu_direct_unknown_target, android.widget.Toast.LENGTH_LONG)
                    return@ensureBackgroundThread
                }
                val rules = org.fossify.gallery.azu.AzuIntentGuard.outputRules(isCropCommit, toSource, presence == AzuSafeWrite.Presence.HAS)
                // Codex 審查 12/25 第 5 項：先在暫存區壓好、抄好 EXIF 並確認，才打開目標（"wt" 一打開就清空）。
                // 蓋的是原本那張（不是別的 App 指定的裁切輸出）時，日期抄不進去就不寫，原檔不動
                val quality = if (isCropCommit) 100 else 90
                encoded = azuEncodeWithExif(mustKeepDates = rules.mustKeepDates, overwritingSource = uri == azuSourceUri) {
                    bitmap.compress(getCompressionFormatFromUri(uri), quality, it)
                }
                    ?: return@ensureBackgroundThread
                // azu27 第六輪（原則 4、5；Codex 第 10 項）：存回網址也走直接寫的同一個入口（AzuSafeWrite.direct）：在寫入鎖裡
                // 看目標現在的樣子（別的 App 指定的輸出位置讀不到 = 看不出來有沒有內容：不寫，原本當成空的新檔直接蓋）、
                // 讀寫入前的時間、存寫入前版本、記處理中紀錄、打開、寫、讀回逐位元組比對；失敗放回，內容和修改時間都放回原值。
                // 存回正在編輯的這張、或輸出位置已經有內容，才照「內容換過 = 寫入前的時間 + 1 秒」（Codex 第 16 項；azu27 第七輪 Codex 第 15 項）
                val stamp = AzuSafeWrite.Stamp()
                var firstOpen = true
                var openFailed = false
                var openError: Exception? = null
                val target = AzuSafeWrite.DirectTarget(
                    file = null, uri = uri.toString(),
                    name = getFilenameFromContentUri(uri) ?: uri.lastPathSegment ?: "",
                    // 進了寫入鎖再看一次：剛剛沒有內容、現在卻有了，規則是照新檔準備的，不寫
                    presence = {
                        if (uri == azuSourceUri) AzuSafeWrite.Presence.HAS
                        else org.fossify.gallery.azu.AzuIntentGuard.presenceInLock(presence, azuUriPresence(uri))
                    },
                    open = {
                        val first = firstOpen
                        firstOpen = false
                        try {
                            (contentResolver.openOutputStream(uri, "wt") ?: contentResolver.openOutputStream(uri)).also { if (it == null && first) openFailed = true }
                        } catch (e: Exception) {
                            if (first) {
                                openFailed = true
                                openError = e
                            }
                            null
                        }
                    },
                    read = { contentResolver.openInputStream(uri) },
                    timeOf = { AzuKeepDates.sourceTime(this, uri) },
                    setTime = { t ->
                        AzuKeepDates.restoreContentUri(this, uri, t)
                        org.fossify.gallery.azu.AzuMediaDates.sameTime(AzuKeepDates.sourceTime(this, uri), t)
                    },
                    lockPath = lockPath,
                    timeRule = rules.timeRule,
                    mustKnowTime = rules.mustKnowTime,
                    // azu27 第八輪（Codex 第 14 項）：網址對得回實際路徑的，一樣記下寫入前媒體庫的拍攝時間（用路徑存的那條本來就有）——
                    // 寫到一半被砍掉，救回匯出的那兩份才帶得到原本的拍攝時間。對不回路徑的（別家提供者的網址）媒體庫裡沒有對得上的那一筆
                    takenOf = {
                        org.fossify.gallery.azu.AzuDirectJournal.takenCodeFor(lockPath) { path -> org.fossify.commons.helpers.AzuTakenKeep.before(this, path) }
                    },
                    // azu27 第十一輪（Codex 抽查 A-3）：這次寫進去的內容是從正在編輯的那張來的，它該有的拍攝時間另外記
                    // （來源對不回實際路徑、查不到就記成不知道）。原本這個入口沒記，寫完被砍掉、救回時就退回用上面那個——
                    // 別的 App 指定的輸出位置已經有別張照片時，那是別張的拍攝時間
                    editedTakenOf = {
                        val source = azuSourceUri
                        val resolved = try {
                            source?.takeIf { it.scheme == "content" }?.let { getRealPathFromURI(it) }
                        } catch (_: Exception) {
                            null
                        }
                        org.fossify.gallery.azu.AzuIntentGuard.editedTakenCode(
                            org.fossify.gallery.azu.AzuIntentGuard.sourcePathFor(source?.scheme, source?.path, resolved, uri == source, lockPath),
                        ) { path -> org.fossify.commons.helpers.AzuTakenKeep.before(this, path) }
                    },
                )
                val staged: File = encoded ?: return@ensureBackgroundThread
                encoded = null // 交給 AzuSafeWrite.direct 處理（成功、失敗都會清掉）
                val r = AzuSafeWrite.direct(target, File(cacheDir, AzuSafeWrite.DIRECT_STAGE_DIR), azuRescueDir(), stamp = stamp, staged = staged)
                if (!r.ok) {
                    if (r.direct != AzuSafeWrite.Direct.RESCUED && openFailed) {
                        // 打不開（目標確認過沒被動到）：跟原本一樣，打不開的丟例外就顯示錯誤，回傳空的就改問要不要另存
                        val err = openError
                        if (err != null) {
                            showErrorToast(err)
                            return@ensureBackgroundThread
                        }
                        val (path, append) = proposeNewFilePath(uri)
                        runOnUiThread {
                            SaveAsDialog(this, path, append) { path ->
                                saveBitmapToPath(bitmap, path, showSavingToast)
                            }
                        }
                        return@ensureBackgroundThread
                    }
                    toast(azuDirectFailMessage(r), android.widget.Toast.LENGTH_LONG)
                    return@ensureBackgroundThread
                }
                // 存回原本那張：縮圖鍵要換（見 AzuThumbKeys.contentChanged）；修改時間 AzuSafeWrite 在寫入鎖裡已經改好
                if (toSource) {
                    try {
                        lockPath?.let { org.fossify.gallery.azu.AzuThumbKeys.contentChanged(it) }
                    } catch (_: Exception) {
                    }
                }

                runOnUiThread {
                    if (isCropCommit) {
                        // azu27 第七輪（Codex 第 15 項）：蓋掉已經有內容的輸出位置、修改時間卻沒改成，照實說
                        if (rules.timeRule && !r.timeKept) toast(R.string.azu_saved_time_not_kept, android.widget.Toast.LENGTH_LONG)
                        finishCropResultForContent(uri)
                    } else {
                        setResult(RESULT_OK, intent)
                        // azu27 第六輪（Codex 第 9 項）：修改時間沒改成要照實說
                        toast(if (rules.timeRule && !r.timeKept) getString(R.string.azu_saved_time_not_kept) else getString(org.fossify.commons.R.string.file_saved))
                        if (azuShareAfterSave) azuShareSavedAndFinish(null, uri) else finish()
                    }
                }
            } catch (e: Exception) {
                showErrorToast(e)
            } finally {
                encoded?.delete()
            }
        }
    }

    /**
     * 這個網址（別的 App 指定的輸出位置）現在有沒有內容。azu27 第六輪（Codex 第 10 項）：讀不到不再當成「沒有」：
     * 讀得到至少 1 個位元組 = 有；讀得到、是空的 = 沒有；檔案還不存在（FileNotFoundException）再查這一筆的大小；
     * 權限不夠、問大小也失敗 = 看不出來（不寫，免得蓋掉讀不到的內容）。
     * azu27 第七輪（Codex 第 15 項）：查不到這一筆不再當成「沒有」——只有查得到、而且大小是 0 才算（見 AzuIntentGuard.presenceWhenMissing）
     */
    private fun azuUriPresence(uri: Uri): AzuSafeWrite.Presence = try {
        contentResolver.openInputStream(uri)?.use { if (it.read() >= 0) AzuSafeWrite.Presence.HAS else AzuSafeWrite.Presence.NONE }
            ?: AzuSafeWrite.Presence.UNKNOWN
    } catch (_: java.io.FileNotFoundException) {
        try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                val i = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
                val found = c.moveToFirst()
                org.fossify.gallery.azu.AzuIntentGuard.presenceWhenMissing(found, if (found && i >= 0 && !c.isNull(i)) c.getLong(i) else null)
            } ?: org.fossify.gallery.azu.AzuIntentGuard.presenceWhenMissing(null, null)
        } catch (_: Exception) {
            AzuSafeWrite.Presence.UNKNOWN
        }
    } catch (_: Exception) {
        AzuSafeWrite.Presence.UNKNOWN
    }

    /**
     * Azu 相簿：硬規則「絕對不能破壞照片原日期」。EXIF 的拍攝日期（含時區）在暫存檔上已經照抄，
     * 檔案修改時間（另存新檔是原檔的；蓋掉已經存在的檔是那個檔寫入前的 + 1 秒）AzuSafeWrite 在寫入鎖裡已經改好、記在 [job] 裡；
     * 這裡把媒體庫的也改成一樣（走 SAF 的記憶卡檔案時間改不了時靠這個），要在重新掃描之前做。
     * azu27 第五輪（Codex 第 10 項）：用 AzuSafeWrite 實際用的時間；這張之後又被寫過就不改（原本用存檔前先算好的時間再改一次）
     */
    private fun azuRestoreSourceDate(file: File, job: AzuSaveJob) {
        if (isCropIntent) return
        // 重新掃描後還會再補一次（scanFinalPath）
        AzuSafeWrite.restamp(file.absolutePath, job.stamp) { t -> AzuKeepDates.restore(this, file.absolutePath, t) }
    }

    private fun editWith() {
        openEditor(uri.toString(), true)
        isEditingWithThirdParty = true
    }

    private fun scanFinalPath(path: String, job: AzuSaveJob) {
        val paths = arrayListOf(path)
        val takenBefore = job.takenBefore
        // Azu 相簿：檔案寫好了才 commit（綁這次存檔和新檔的身分）；rescanPaths 掃完把存檔前的拍攝時間寫回並讀回確認
        if (!isCropIntent && job.takenOp != 0L) org.fossify.commons.helpers.AzuTakenKeep.commit(path, job.takenOp)
        rescanPaths(paths) {
            // Azu 相簿 12/25：編輯器存檔不跑 fixDateTaken（它照手機時區重算，EXIF 沒寫時區時 Android 9 會差 8 小時）；
            // App 自己的日期表跟著原圖（另存到別的路徑：原圖有紀錄就抄，沒有就刪掉那個路徑的舊紀錄）
            if (!isCropIntent && takenBefore != null) {
                ensureBackgroundThread { org.fossify.gallery.azu.AzuDateTakenKeep.restore(this, path, takenBefore) }
            }
            // Azu 相簿：掃描會照檔案時間重寫媒體庫日期；檔案時間改不了（SAF）時再改回原檔的（這張之後又被寫過就不改）
            if (!isCropIntent) AzuSafeWrite.restamp(path, job.stamp) { t -> AzuKeepDates.afterRescan(this, path, t) }
            // Azu 相簿：記下存好之後的檔案大小和時間（之後改名、搬走才認得回來）
            AzuOriginals.cleanupInBackground(this)
            // Azu 相簿：「最近編輯」只在 App 裡另外記編輯時間，照片本身的日期不動
            if (!isCropIntent) ensureBackgroundThread { org.fossify.gallery.azu.AzuVirtualFolders.recordEdit(this, path) }
            setResult(RESULT_OK, intent)
            // azu27 第六輪（Codex 第 9 項，原則 5）：修改時間沒改成（記憶卡這類不讓改）照實說，不說「已儲存」了事
            toast(if (isCropIntent) getString(org.fossify.commons.R.string.file_saved) else azuSavedMessage(job.stamp))
            if (azuShareAfterSave) azuShareSavedAndFinish(path, null) else finish()
        }
    }

    // ===== Azu 相簿：調整、拉直與梯形校正、返回確認 =====

    private fun azuPrimaryClicked(action: Int) {
        currPrimaryAction = if (currPrimaryAction == action) PRIMARY_ACTION_NONE else action
        updatePrimaryActionButtons()
    }

    /** 原尺寸的圖只載入一次，畫圖和校正共用 */
    private fun azuWithFullBitmap(callback: (Bitmap) -> Unit) {
        azuFullBitmap?.let {
            callback(it)
            return
        }
        azuFullWaiters.add(callback)
        if (azuFullLoading) return
        azuFullLoading = true
        val source = uri ?: return
        val gen = azuFullGen
        ensureBackgroundThread {
            val bitmap = try {
                azuLoadEditableBitmap(source)
            } catch (e: OutOfMemoryError) {
                toast(org.fossify.commons.R.string.out_of_memory_error)
                null
            } catch (e: Exception) {
                showErrorToast(e)
                null
            }
            // 很大的照片（超過約 4000 萬像素）會縮小再處理，第一次先說一聲
            val shrunk = bitmap != null && !azuShrunkNoticeShown && try {
                azuIsShrunkForEdit(source)
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                azuFullLoading = false
                if (shrunk && !azuShrunkNoticeShown) {
                    azuShrunkNoticeShown = true
                    toast(R.string.azu_big_image_notice, android.widget.Toast.LENGTH_LONG)
                }
                if (gen != azuFullGen) {
                    // 載入途中已經換成接力的新圖：丟掉舊的，重新載
                    val waiters = ArrayList(azuFullWaiters)
                    azuFullWaiters.clear()
                    waiters.forEach { azuWithFullBitmap(it) }
                    return@runOnUiThread
                }
                if (bitmap == null) {
                    azuFullWaiters.clear()
                    wasDrawCanvasPositioned = false
                    wasGeometryLoaded = false
                    return@runOnUiThread
                }
                azuFullBitmap = bitmap
                val waiters = ArrayList(azuFullWaiters)
                azuFullWaiters.clear()
                waiters.forEach { it(bitmap) }
            }
        }
    }

    override fun onBackPressedCompat(): Boolean {
        if (!azuHasUnsavedChanges()) return false
        ConfirmationDialog(
            activity = this,
            message = getString(R.string.azu_discard_changes),
            positive = org.fossify.commons.R.string.discard,
            negative = org.fossify.commons.R.string.cancel
        ) {
            finish()
        }
        return true
    }

    /** 存檔：像 Google 相簿一樣選「儲存（可復原）」「儲存副本」「儲存並分享」 */
    private fun azuAskSaveMode() {
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        fun add(label: Int, share: Boolean, overwrite: Boolean) {
            labels.add(getString(label))
            actions.add {
                azuShareAfterSave = share
                azuSendDirect = false
                startSaveFlow(overwrite)
            }
        }

        if (azuSharedIn) {
            // 別的 App 傳來的圖不覆蓋，另存到相簿
            add(R.string.azu_save_to_gallery, share = false, overwrite = false)
            add(R.string.azu_save_to_gallery_and_share, share = true, overwrite = false)
        } else if (!azuCanOverwrite()) {
            // Azu 相簿：存回去會壞掉（HEIC、GIF、會動的圖…）或沒辦法先備份原圖（別的 App 給的網址）的，只能另存，原圖不動
            add(R.string.azu_save_copy, share = false, overwrite = false)
            add(R.string.azu_save_to_gallery_and_share, share = true, overwrite = false)
        } else {
            add(R.string.azu_save_keep_original, share = false, overwrite = true)
            add(R.string.azu_save_copy, share = false, overwrite = false)
            add(R.string.azu_save_and_share, share = true, overwrite = true)
        }

        getAlertDialogBuilder()
            .setTitle(R.string.azu_save)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    /**
     * Azu 相簿：能不能「儲存」蓋回原檔。要同時做到：是檔案路徑（先把原圖備份到 App 裡，之後可以復原），
     * 而且格式存得回去（JPG、PNG、WebP，而且不是會動的圖）。不然只給「儲存副本」。
     */
    private fun azuCanOverwrite(): Boolean {
        if (saveUri.scheme != "file") return false
        val path = saveUri.path ?: return false
        return AzuSafeWrite.canRewriteInPlace(path)
    }

    /** Azu 相簿：另存的副本如果是存不回原格式的（HEIC、GIF…），副檔名改成 .jpg，不然會變成 JPG 內容配 .heic 檔名 */
    private fun azuCopyTarget(path: String): String {
        val ext = AzuSafeWrite.extensionOf(path)
        if (ext in listOf("jpg", "jpeg", "png", "webp")) return path
        val name = path.substringAfterLast('/')
        val base = if (ext.isEmpty()) path else path.substring(0, path.length - name.length) + name.substringBeforeLast('.')
        return "$base.jpg"
    }

    /** 分享進來的圖：建議存到「圖片」資料夾，檔名沿用原本的 */
    private fun azuSharedInSavePath(contentUri: Uri): String {
        // 檔名是別的 App 給的：只取最後一段，擋掉「../」這種會存到別的資料夾的名字（「傳送」不跳對話框讓人確認）
        var name = applicationContext.getFilenameFromContentUri(contentUri).orEmpty().substringAfterLast('/').trim()
        if (name == "." || name == "..") name = ""
        if (name.isEmpty()) name = "Azu_${getCurrentFormattedDateTime()}.jpg"
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in listOf("jpg", "jpeg", "png", "webp")) {
            name = (if (ext.isEmpty()) name else name.substringBeforeLast('.')) + ".jpg"
        }
        return "${internalStoragePath.trimEnd('/')}/Pictures/$name"
    }

    /** 存好之後跳出分享選單（不列出本編輯器自己），然後關掉編輯器 */
    private fun azuShareSavedAndFinish(path: String?, contentUri: Uri?) {
        // 跟看圖頁的分享一樣，照設定把位置拿掉（存在相簿裡的那張不動，分享的是去掉位置的複本）
        ensureBackgroundThread {
            val local = path ?: contentUri?.let { getRealPathFromURI(it) }
            // 找不到實際路徑（別的 App 給的網址、覆蓋存回去）：沒辦法做複本，有位置資訊的話先問要不要照樣分享
            // 讀不了、看不懂的也當作「可能有位置」先問，寧可多問也不要悄悄分享出去
            val cannotStrip = local == null && contentUri != null && AzuPrefs.stripLocationOnShare(this) && try {
                contentResolver.openInputStream(contentUri)?.use { AzuShareClean.hasLocation(ExifInterface(it)) } ?: true
            } catch (_: Exception) {
                true
            }
            runOnUiThread {
                // 位置去不掉時選「取消」：照片已經存好了，只是不分享，照樣關掉編輯器
                val cancelled = {
                    toast(R.string.azu_share_cancelled_saved)
                    finish()
                }
                if (local != null) {
                    AzuShareClean.prepare(this, arrayListOf(local), onCancel = cancelled) { azuOpenShareAndFinish(it.first(), null) }
                } else if (cannotStrip) {
                    AzuShareClean.askShareWithLocation(this, 1, onShare = { azuOpenShareAndFinish(null, contentUri) }, onCancel = cancelled)
                } else {
                    azuOpenShareAndFinish(null, contentUri)
                }
            }
        }
    }

    private fun azuOpenShareAndFinish(path: String?, contentUri: Uri?) {
        ensureBackgroundThread {
            val shareUri = contentUri ?: path?.let { getFinalUriFromPath(it, BuildConfig.APPLICATION_ID) }
            runOnUiThread {
                if (shareUri != null) {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        putExtra(Intent.EXTRA_STREAM, shareUri)
                        type = contentResolver.getType(shareUri) ?: "image/*"
                        clipData = ClipData.newRawUri(null, shareUri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(send, getString(org.fossify.commons.R.string.share_via)).apply {
                        putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this@EditActivity, EditActivity::class.java)))
                    }
                    try {
                        startActivity(chooser)
                    } catch (e: Exception) {
                        showErrorToast(e)
                    }
                } else {
                    toast(org.fossify.commons.R.string.unknown_error_occurred)
                }
                finish()
            }
        }
    }

    private fun azuHasUnsavedChanges(): Boolean {
        return azuHistoryPos > 0 || binding.editorDrawCanvas.hasChanges || !azuAdjust.isIdentity || binding.azuGeometryView.hasChanges ||
                azuHasFilter() || (binding.cropImageView.isVisible() && azuCropHasChanges())
    }

    // ----- 接力編輯：換模式時把改動做成暫存圖，下一個模式從這張圖接著改 -----

    private fun azuChainDir() = File(cacheDir, "azu_edit_chain")

    private fun azuClearChainFiles() {
        try {
            azuChainDir().deleteRecursively()
        } catch (_: Exception) {
        }
    }

    private fun azuHasFilter(): Boolean {
        val name = getFiltersAdapter()?.getCurrentFilter()?.filter?.name ?: return false
        return name != getString(org.fossify.commons.R.string.none)
    }

    private fun azuCropHasChanges(): Boolean {
        val v = binding.cropImageView
        if (v.rotatedDegrees % 360 != 0 || v.isFlippedHorizontally || v.isFlippedVertically) return true
        val r = v.cropRect ?: return false
        val w = v.wholeImageRect ?: return false
        val tol = max(2, max(w.width(), w.height()) / 200)
        return abs(r.left - w.left) > tol || abs(r.top - w.top) > tol || abs(r.right - w.right) > tol || abs(r.bottom - w.bottom) > tol
    }

    private fun azuViewFor(action: Int): View? = when (action) {
        PRIMARY_ACTION_FILTER, PRIMARY_ACTION_ADJUST -> binding.defaultImageView
        PRIMARY_ACTION_CROP_ROTATE -> binding.cropImageView
        PRIMARY_ACTION_DRAW -> binding.editorDrawCanvas
        PRIMARY_ACTION_GEOMETRY -> binding.azuGeometryView
        else -> null
    }

    private fun azuVisibleEditorView(): View? = listOf(
        binding.defaultImageView, binding.cropImageView, binding.editorDrawCanvas, binding.azuGeometryView
    ).firstOrNull { it.isVisible() }

    /** 目前顯示的模式有沒有還沒接下去的改動 */
    private fun azuCurrentHasChanges(): Boolean {
        return when (azuVisibleEditorView() ?: return false) {
            binding.defaultImageView -> azuHasFilter() || !azuAdjust.isIdentity
            binding.cropImageView -> azuCropHasChanges()
            binding.editorDrawCanvas -> binding.editorDrawCanvas.hasChanges
            else -> binding.azuGeometryView.hasChanges
        }
    }

    /** 要換模式、而且目前模式有改動：在背景做成暫存圖，做完再換。回傳 true 表示正在處理 */
    private fun azuMaybeChain(): Boolean {
        if (azuChaining) return true
        if (isCropIntent) return false
        val target = azuViewFor(currPrimaryAction) ?: return false
        val current = azuVisibleEditorView() ?: return false
        if (target == current) return false
        return azuCommitPending { ok ->
            // 失敗：留在原本的模式，改動還在
            if (!ok) currPrimaryAction = azuLastAction
            updatePrimaryActionButtons()
        }
    }

    /**
     * 把目前模式的改動做成新的一步（背景處理）。沒有改動就回傳 false、什麼都不做。
     * 成功時各模式已歸零、畫面全部藏起來，由 done 決定接著顯示什麼。
     */
    private fun azuCommitPending(done: (Boolean) -> Unit): Boolean {
        if (azuChaining || isCropIntent || !azuCurrentHasChanges()) return false
        val current = azuVisibleEditorView() ?: return false

        val filter = getFiltersAdapter()?.getCurrentFilter()?.filter
        val adjust = azuAdjust.copy()
        val render: () -> Bitmap? = when (current) {
            binding.defaultImageView -> fun(): Bitmap? {
                val original = getOriginalBitmap()
                filter?.processFilter(original)
                return AzuAdjust.apply(original, adjust)
            }

            binding.cropImageView -> fun(): Bitmap? = binding.cropImageView.getCroppedImage()
            binding.editorDrawCanvas -> fun(): Bitmap? = binding.editorDrawCanvas.render()
            else -> fun(): Bitmap? = binding.azuGeometryView.render()
        }

        azuChaining = true
        binding.azuChainProgress.beVisible()
        // 最後存成 PNG/WEBP 的話暫存也用 PNG（保留透明），其他用最高品質 JPEG（快很多）
        val lossless = saveUri.toString().lowercase().let { it.endsWith(".png") || it.endsWith(".webp") }
        val step = ++azuChainStep
        ensureBackgroundThread {
            val file = try {
                val bitmap = render() ?: throw IllegalStateException("render failed")
                val dir = azuChainDir().apply { mkdirs() }
                val f = File(dir, "step_${System.currentTimeMillis()}_$step." + if (lossless) "png" else "jpg")
                FileOutputStream(f).use {
                    bitmap.compress(if (lossless) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 100, it)
                }
                f
            } catch (e: OutOfMemoryError) {
                toast(org.fossify.commons.R.string.out_of_memory_error)
                null
            } catch (e: Exception) {
                showErrorToast(e)
                null
            }
            runOnUiThread {
                azuChaining = false
                binding.azuChainProgress.beGone()
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (file != null) azuPushStep(file)
                done(file != null)
                azuUpdateHistoryButtons()
            }
        }
        return true
    }

    /** 新的一步。如果是從中間（按過上一步）接著改，後面那些步驟就作廢 */
    private fun azuPushStep(file: File) {
        while (azuHistory.size > azuHistoryPos + 1) {
            azuDeleteStepFile(azuHistory.removeAt(azuHistory.size - 1))
        }
        azuHistory.add(Uri.fromFile(file))
        azuHistoryPos = azuHistory.size - 1
        azuLoadStep()
    }

    private fun azuDeleteStepFile(stepUri: Uri) {
        stepUri.path?.let { File(it) }?.takeIf { it.parentFile == azuChainDir() }?.delete()
    }

    /** 改用目前這一步的圖當來源，各模式歸零（改動已經做進圖裡了） */
    private fun azuLoadStep() {
        uri = azuHistory[azuHistoryPos]

        // 濾鏡、調整
        filterInitialBitmap = null
        azuFilteredPreview = null
        azuAdjust.reset()
        azuBeforeAuto = null
        updateAzuAdjustUi()
        binding.bottomEditorFilterActions.bottomActionsFilterList.adapter = null

        // 裁切
        binding.cropImageView.resetCropRect()

        // 畫圖、拉直與梯形校正
        azuFullGen++
        azuFullBitmap = null
        wasDrawCanvasPositioned = false
        wasGeometryLoaded = false
        binding.editorDrawCanvas.clear()
        binding.azuGeometryView.clear()
        updateAzuGeometryUi()

        // 全部藏起來，之後再載入要顯示的模式
        binding.defaultImageView.beGone()
        binding.cropImageView.beGone()
        binding.editorDrawCanvas.beGone()
        binding.azuGeometryView.beGone()
    }

    /** 跳到第 pos 步，停在原本的模式 */
    private fun azuGoTo(pos: Int, view: View?) {
        azuHistoryPos = pos
        azuLoadStep()
        when (view) {
            binding.cropImageView -> loadCropImageView()
            binding.editorDrawCanvas -> loadDrawCanvas()
            binding.azuGeometryView -> azuLoadGeometryView()
            else -> loadDefaultImageView()
        }
        updatePrimaryActionButtons()
        azuUpdateHistoryButtons()
    }

    // ----- 上一步／下一步／重設（整個編輯過程） -----

    private fun azuUndo() {
        if (azuChaining) return
        val canvas = binding.editorDrawCanvas
        if (canvas.isVisible() && canvas.canUndo) {
            canvas.undo()   // 畫圖模式：一筆一筆退
            return
        }
        val view = azuVisibleEditorView()
        // 目前模式有改動：先把它記成一步（這樣按「下一步」還拿得回來），再退一步
        if (azuCommitPending { ok -> if (ok) azuGoTo(azuHistoryPos - 1, view) }) return
        if (azuHistoryPos == 0) {
            toast(R.string.azu_history_nothing_undo)
            return
        }
        azuGoTo(azuHistoryPos - 1, view)
    }

    private fun azuRedo() {
        if (azuChaining) return
        val canvas = binding.editorDrawCanvas
        if (canvas.isVisible() && canvas.canRedo) {
            canvas.redo()
            return
        }
        if (azuHistoryPos >= azuHistory.size - 1 || azuCurrentHasChanges()) {
            toast(R.string.azu_history_nothing_redo)
            return
        }
        azuGoTo(azuHistoryPos + 1, azuVisibleEditorView())
    }

    private fun azuReset() {
        if (azuChaining) return
        val view = azuVisibleEditorView()
        val goStart = {
            azuGoTo(0, view)
            toast(R.string.azu_history_reset_done)
        }
        if (azuCommitPending { ok -> if (ok) goStart() }) return
        if (azuHistoryPos == 0) {
            toast(R.string.azu_history_nothing_undo)
            return
        }
        goStart()
    }

    /** 上一步／下一步的圖示：不能按的時候變淡 */
    private fun azuUpdateHistoryButtons() {
        if (isCropIntent) return
        val menu = binding.editorToolbar.menu
        val pending = azuCurrentHasChanges()
        val canvas = binding.editorDrawCanvas
        val canUndo = azuHistoryPos > 0 || pending
        val canRedo = (canvas.isVisible() && canvas.canRedo) || (!pending && azuHistoryPos < azuHistory.size - 1)
        azuSetMenuIconAlpha(menu.findItem(R.id.azu_undo), if (canUndo) 255 else 90)
        azuSetMenuIconAlpha(menu.findItem(R.id.azu_redo), if (canRedo) 255 else 90)
    }

    private fun azuSetMenuIconAlpha(item: android.view.MenuItem?, alpha: Int) {
        val icon = item?.icon?.mutate() ?: return
        if (icon.alpha == alpha) return
        icon.alpha = alpha
        // 重新設定一次，工具列才會重畫（打開過「更多選項」之後，只改透明度畫面不會更新）
        item.icon = icon
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // 換模式時改動在背景處理，這段時間不讓手指再改畫布或裁切框（不然存進去的那一步可能不對）
        if (azuChaining) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            binding.root.postDelayed({ if (!isDestroyed) azuUpdateHistoryButtons() }, 150)
        }
        return handled
    }

    // ----- 調整 -----

    private fun azuAdjustChips() = binding.azuEditorAdjustActions.let {
        listOf(it.azuAdjBrightness, it.azuAdjContrast, it.azuAdjSaturation, it.azuAdjWarmth, it.azuAdjSharpness, it.azuAdjVignette)
    }

    private fun azuAdjustValue(key: Int) = when (key) {
        0 -> azuAdjust.brightness
        1 -> azuAdjust.contrast
        2 -> azuAdjust.saturation
        3 -> azuAdjust.warmth
        4 -> azuAdjust.sharpness
        else -> azuAdjust.vignette
    }

    private fun azuSetAdjustValue(key: Int, value: Int) {
        when (key) {
            0 -> azuAdjust.brightness = value
            1 -> azuAdjust.contrast = value
            2 -> azuAdjust.saturation = value
            3 -> azuAdjust.warmth = value
            4 -> azuAdjust.sharpness = value
            else -> azuAdjust.vignette = value
        }
    }

    /** 銳利度、暗角只能往上加（0～100），其他是 -100～100 */
    private fun azuAdjustIsOneSided(key: Int) = key >= 4

    private var azuAdjustUpdatingUi = false

    private fun setupAzuAdjust() {
        val actions = binding.azuEditorAdjustActions
        actions.azuAdjSeekbar.setColors(getProperTextColor(), getProperPrimaryColor(), getProperBackgroundColor())
        azuAdjustChips().forEachIndexed { index, chip ->
            chip.setOnClickListener {
                azuAdjustKey = index
                updateAzuAdjustUi()
            }
        }
        actions.azuAdjReset.setOnClickListener {
            azuAdjust.reset()
            azuBeforeAuto = null
            updateAzuAdjustUi()
            azuRefreshAdjustPreview()
        }
        actions.azuAdjAuto.setOnClickListener { azuAutoAdjust() }
        actions.azuAdjSeekbar.onSeekBarChangeListener { progress ->
            if (azuAdjustUpdatingUi) return@onSeekBarChangeListener
            azuBeforeAuto = null   // 自己動過滑桿，就不再提供「退回自動調整」
            val value = if (azuAdjustIsOneSided(azuAdjustKey)) progress else progress - 100
            azuSetAdjustValue(azuAdjustKey, value)
            actions.azuAdjValue.text = azuAdjustLabel(value)
            azuRefreshAdjustPreview()
        }
        updateAzuAdjustUi()
    }

    private fun azuAdjustLabel(value: Int) = if (value > 0) "+$value" else value.toString()

    /** 自動調整之前的數值；不是 null 表示現在是自動調整的結果，再點一次「自動」會退回 */
    private var azuBeforeAuto: AzuAdjustParams? = null

    /** 自動調整正在算（大圖要一點時間），這時再按「自動」不理它 */
    private var azuAutoBusy = false

    /** 一鍵自動調整：看預覽圖的亮度分布算亮度、對比、飽和度、色溫（銳利度、暗角不動）。再點一次退回 */
    private fun azuAutoAdjust() {
        azuBeforeAuto?.let { before ->
            azuApplyAdjustValues(before)
            azuBeforeAuto = null
            toast(R.string.azu_adj_auto_undone)
            return
        }
        if (azuAutoBusy) return
        val base = azuFilteredPreview ?: filterInitialBitmap ?: return
        val before = azuAdjust.copy()
        azuAutoBusy = true
        ensureBackgroundThread {
            val auto = try {
                AzuAdjust.auto(base)
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                azuAutoBusy = false
                if (auto == null || isDestroyed || isFinishing) return@runOnUiThread
                // 算的時候使用者已經按了「重設」或動了滑桿：以使用者的為準，不蓋掉
                if (!azuAdjust.sameAs(before)) return@runOnUiThread
                azuApplyAdjustValues(before.copy().also {
                    it.brightness = auto.brightness
                    it.contrast = auto.contrast
                    it.saturation = auto.saturation
                    it.warmth = auto.warmth
                })
                azuBeforeAuto = before
                toast(R.string.azu_adj_auto_done)
            }
        }
    }

    private fun azuApplyAdjustValues(values: AzuAdjustParams) {
        azuAdjust.brightness = values.brightness
        azuAdjust.contrast = values.contrast
        azuAdjust.saturation = values.saturation
        azuAdjust.warmth = values.warmth
        azuAdjust.sharpness = values.sharpness
        azuAdjust.vignette = values.vignette
        updateAzuAdjustUi()
        azuRefreshAdjustPreview()
    }

    /** 調整那排選項的背景：圓角 4dp、1dp 邊框，上下各內縮 4dp（外框 32dp 高，按得到的範圍還是整個 40dp），按下有水波紋 */
    private fun azuAdjustChipBackground(fill: Int, stroke: Int, ripple: Int): android.graphics.drawable.Drawable {
        val density = resources.displayMetrics.density
        val radius = 4 * density
        val inset = (4 * density).toInt()
        fun shape(color: Int, strokeColor: Int?) = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = radius
            setColor(color)
            if (strokeColor != null) setStroke(max(1, density.toInt()), strokeColor)
        }
        val content = android.graphics.drawable.InsetDrawable(shape(fill, stroke), 0, inset, 0, inset)
        val mask = android.graphics.drawable.InsetDrawable(shape(android.graphics.Color.WHITE, null), 0, inset, 0, inset)
        return android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(ripple), content, mask)
    }

    private fun updateAzuAdjustUi() {
        val actions = binding.azuEditorAdjustActions
        // azu24：每個選項有細邊框看得出是按鈕；選中的用主色填底、字加粗（字是黑或白，挑對比大的）。
        // 編輯器背景跟著主題（深色／淺色），邊框和分隔線用文字顏色加透明度，兩種主題都看得到
        val text = azuTopRowColor()
        val fill = AzuChipColors.selectedFill(getProperPrimaryColor())
        val onFill = AzuChipColors.onFill(fill)
        azuAdjustChips().forEachIndexed { index, chip ->
            val selected = index == azuAdjustKey
            chip.isSelected = selected
            chip.background = if (selected) {
                azuAdjustChipBackground(fill, fill, AzuChipColors.ripple(onFill))
            } else {
                azuAdjustChipBackground(android.graphics.Color.TRANSPARENT, AzuChipColors.border(text), AzuChipColors.ripple(text))
            }
            chip.setTextColor(if (selected) onFill else text)
            chip.typeface = android.graphics.Typeface.create(chip.typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        actions.azuAdjDivider.setBackgroundColor(AzuChipColors.divider(text))
        actions.azuAdjReset.setTextColor(text)
        actions.azuAdjAuto.setTextColor(getProperPrimaryColor())
        actions.azuAdjValue.setTextColor(azuTopRowColor())
        val value = azuAdjustValue(azuAdjustKey)
        azuAdjustUpdatingUi = true
        if (azuAdjustIsOneSided(azuAdjustKey)) {
            actions.azuAdjSeekbar.max = 100
            actions.azuAdjSeekbar.progress = value
        } else {
            actions.azuAdjSeekbar.max = 200
            actions.azuAdjSeekbar.progress = value + 100
        }
        azuAdjustUpdatingUi = false
        actions.azuAdjValue.text = azuAdjustLabel(value)
    }

    private var azuPreviewBusy = false
    private var azuPreviewPending = false

    /** 預覽：濾鏡之後再套用調整；拖滑桿時只算最新的一次 */
    private fun azuRefreshAdjustPreview() {
        val base = azuFilteredPreview ?: filterInitialBitmap ?: return
        if (azuPreviewBusy) {
            azuPreviewPending = true
            return
        }
        val seq = ++azuPreviewSeq
        if (azuAdjust.isIdentity) {
            binding.defaultImageView.setImageBitmap(base)
            return
        }
        azuPreviewBusy = true
        val params = azuAdjust.copy()
        ensureBackgroundThread {
            val out = try {
                AzuAdjust.apply(base, params)
            } catch (e: OutOfMemoryError) {
                null
            }
            runOnUiThread {
                azuPreviewBusy = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (out != null && seq == azuPreviewSeq && binding.defaultImageView.isVisible()) {
                    binding.defaultImageView.setImageBitmap(out)
                }
                if (azuPreviewPending) {
                    azuPreviewPending = false
                    azuRefreshAdjustPreview()
                }
            }
        }
    }

    // ----- 拉直與梯形校正 -----

    private fun azuLoadGeometryView() {
        binding.defaultImageView.beGone()
        binding.cropImageView.beGone()
        binding.editorDrawCanvas.beGone()
        binding.azuGeometryView.beVisible()
        if (!wasGeometryLoaded) {
            wasGeometryLoaded = true
            azuWithFullBitmap {
                binding.azuGeometryView.setImage(it)
                updateAzuGeometryUi()
            }
        }
    }

    private fun setupAzuGeometry() {
        val actions = binding.azuEditorGeometryActions
        val view = binding.azuGeometryView
        actions.azuGeoAngle.setColors(getProperTextColor(), getProperPrimaryColor(), getProperBackgroundColor())
        actions.azuGeoStraighten.setOnClickListener {
            view.mode = AzuGeometryView.Mode.STRAIGHTEN
            updateAzuGeometryUi()
        }
        actions.azuGeoPerspective.setOnClickListener {
            view.mode = AzuGeometryView.Mode.PERSPECTIVE
            updateAzuGeometryUi()
        }
        actions.azuGeoReset.setOnClickListener {
            view.reset()
            updateAzuGeometryUi()
        }
        actions.azuGeoAngle.onSeekBarChangeListener { progress ->
            view.angle = (progress - 450) / 10f
            actions.azuGeoAngleValue.text = String.format("%.1f°", view.angle)
        }
        updateAzuGeometryUi()
    }

    private fun updateAzuGeometryUi() {
        val actions = binding.azuEditorGeometryActions
        val view = binding.azuGeometryView
        val primary = getProperPrimaryColor()
        val straighten = view.mode == AzuGeometryView.Mode.STRAIGHTEN
        actions.azuGeoStraighten.setTextColor(if (straighten) primary else azuTopRowColor())
        actions.azuGeoPerspective.setTextColor(if (!straighten) primary else azuTopRowColor())
        actions.azuGeoReset.setTextColor(azuTopRowColor())
        actions.azuGeoAngleValue.setTextColor(azuTopRowColor())
        actions.azuGeoHint.setTextColor(azuTopRowColor())
        actions.azuGeoAngleHolder.beVisibleIf(straighten)
        actions.azuGeoHint.beVisibleIf(!straighten)
        val progress = (view.angle * 10).toInt() + 450
        if (actions.azuGeoAngle.progress != progress) actions.azuGeoAngle.progress = progress
        actions.azuGeoAngleValue.text = String.format("%.1f°", view.angle)
    }

    private fun azuSaveGeometryImage() {
        val view = binding.azuGeometryView
        if (!view.hasImage) {
            toast(R.string.azu_loading_image)
            return
        }
        toast(org.fossify.commons.R.string.saving)
        ensureBackgroundThread {
            val bitmap = try {
                view.render()
            } catch (e: OutOfMemoryError) {
                toast(org.fossify.commons.R.string.out_of_memory_error)
                null
            } ?: return@ensureBackgroundThread
            runOnUiThread {
                saveBitmap(overwrite = overwriteRequested, bitmap = bitmap, showSavingToast = false)
            }
        }
    }
}
