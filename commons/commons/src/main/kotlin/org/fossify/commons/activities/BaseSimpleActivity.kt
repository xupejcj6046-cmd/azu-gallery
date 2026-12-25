package org.fossify.commons.activities

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.RecoverableSecurityException
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import androidx.core.util.Pair
import androidx.core.view.LayoutInflaterCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.get
import androidx.core.view.size
import org.fossify.commons.R
import org.fossify.commons.asynctasks.CopyMoveTask
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.ExportSettingsDialog
import org.fossify.commons.dialogs.FileConflictDialog
import org.fossify.commons.dialogs.PermissionRequiredDialog
import org.fossify.commons.dialogs.WritePermissionDialog
import org.fossify.commons.dialogs.WritePermissionDialog.WritePermissionDialogMode
import org.fossify.commons.extensions.isFossifyOrAzuPackage
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.applyFontToTextView
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.buildDocumentUriSdk30
import org.fossify.commons.extensions.canManageMedia
import org.fossify.commons.extensions.createAndroidDataOrObbPath
import org.fossify.commons.extensions.createAndroidDataOrObbUri
import org.fossify.commons.extensions.createFirstParentTreeUri
import org.fossify.commons.extensions.deleteFromMediaStore
import org.fossify.commons.extensions.formatSize
import org.fossify.commons.extensions.getAppIconColors
import org.fossify.commons.extensions.getAvailableStorageB
import org.fossify.commons.extensions.getColoredDrawableWithColor
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getCurrentFormattedDateTime
import org.fossify.commons.extensions.getDoesFilePathExist
import org.fossify.commons.extensions.getFileUrisFromFileDirItems
import org.fossify.commons.extensions.getFirstParentLevel
import org.fossify.commons.extensions.getFirstParentPath
import org.fossify.commons.extensions.getPermissionString
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperStatusBarColor
import org.fossify.commons.extensions.getThemeId
import org.fossify.commons.extensions.hasAllPermissions
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.hideKeyboard
import org.fossify.commons.extensions.humanizePath
import org.fossify.commons.extensions.isAccessibleWithSAFSdk30
import org.fossify.commons.extensions.isAppInstalledOnSDCard
import org.fossify.commons.extensions.isPathOnOTG
import org.fossify.commons.extensions.isPathOnSD
import org.fossify.commons.extensions.isRecycleBinPath
import org.fossify.commons.extensions.isRestrictedSAFOnlyRoot
import org.fossify.commons.extensions.isShowingAndroidSAFDialog
import org.fossify.commons.extensions.isShowingOTGDialog
import org.fossify.commons.extensions.isShowingSAFCreateDocumentDialogSdk30
import org.fossify.commons.extensions.isShowingSAFDialog
import org.fossify.commons.extensions.isShowingSAFDialogSdk30
import org.fossify.commons.extensions.openDeviceSettings
import org.fossify.commons.extensions.openNotificationSettings
import org.fossify.commons.extensions.random
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.showModdedAppWarning
import org.fossify.commons.extensions.storeAndroidTreeUri
import org.fossify.commons.extensions.toast
import org.fossify.commons.extensions.updateOTGPathFromPartition
import org.fossify.commons.extensions.writeLn
import org.fossify.commons.helpers.APP_FAQ
import org.fossify.commons.helpers.APP_ICON_IDS
import org.fossify.commons.helpers.APP_LAUNCHER_NAME
import org.fossify.commons.helpers.APP_LICENSES
import org.fossify.commons.helpers.APP_NAME
import org.fossify.commons.helpers.APP_PACKAGE_NAME
import org.fossify.commons.helpers.APP_REPOSITORY_NAME
import org.fossify.commons.helpers.APP_VERSION_NAME
import org.fossify.commons.helpers.CONFLICT_KEEP_BOTH
import org.fossify.commons.helpers.CONFLICT_SKIP
import org.fossify.commons.helpers.CREATE_DOCUMENT_SDK_30
import org.fossify.commons.helpers.EXTERNAL_STORAGE_PROVIDER_AUTHORITY
import org.fossify.commons.helpers.MEDIUM_ALPHA
import org.fossify.commons.helpers.MyContextWrapper
import org.fossify.commons.helpers.NavigationIcon
import org.fossify.commons.helpers.OPEN_DOCUMENT_TREE_FOR_ANDROID_DATA_OR_OBB
import org.fossify.commons.helpers.OPEN_DOCUMENT_TREE_FOR_SDK_30
import org.fossify.commons.helpers.OPEN_DOCUMENT_TREE_OTG
import org.fossify.commons.helpers.OPEN_DOCUMENT_TREE_SD
import org.fossify.commons.helpers.PERMISSION_POST_NOTIFICATIONS
import org.fossify.commons.helpers.PERMISSION_READ_MEDIA_VISUAL_USER_SELECTED
import org.fossify.commons.helpers.REQUEST_APP_UNLOCK
import org.fossify.commons.helpers.REQUEST_CODE_SET_DEFAULT_CALLER_ID
import org.fossify.commons.helpers.REQUEST_CODE_SET_DEFAULT_DIALER
import org.fossify.commons.helpers.SD_OTG_SHORT
import org.fossify.commons.helpers.SELECT_EXPORT_SETTINGS_FILE_INTENT
import org.fossify.commons.helpers.SHOW_FAQ_BEFORE_MAIL
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.getConflictResolution
import org.fossify.commons.helpers.isQPlus
import org.fossify.commons.helpers.isRPlus
import org.fossify.commons.helpers.isTiramisuPlus
import org.fossify.commons.helpers.isUpsideDownCakePlus
import org.fossify.commons.helpers.sumByLong
import org.fossify.commons.interfaces.CopyMoveListener
import org.fossify.commons.models.FAQItem
import org.fossify.commons.models.FileDirItem
import org.fossify.commons.views.MyAppBarLayout
import java.io.File
import java.io.OutputStream
import java.util.regex.Pattern

abstract class BaseSimpleActivity : EdgeToEdgeActivity() {
    // azu27 審查（Codex 第 13 項）：拿掉 Activity 共用的複製／搬移回呼和結果欄位，改成每次複製／搬移自己的 listener（azuCopyMoveListener）
    var actionOnPermission: ((granted: Boolean) -> Unit)? = null
    var isAskingPermissions = false
    var useDynamicTheme = true
    var checkedDocumentPath = ""
    var configItemsToExport = LinkedHashMap<String, Any>()

    private lateinit var backCallback: OnBackPressedCallback
    private var useBinaryStorageUnits = false

    companion object {
        private const val GENERIC_PERM_HANDLER = 100
        private const val DELETE_FILE_SDK_30_HANDLER = 300
        private const val RECOVERABLE_SECURITY_HANDLER = 301
        private const val UPDATE_FILE_SDK_30_HANDLER = 302
        private const val MANAGE_MEDIA_RC = 303
        private const val TRASH_FILE_SDK_30_HANDLER = 304

        var funAfterSAFPermission: ((success: Boolean) -> Unit)? = null
        var funAfterSdk30Action: ((success: Boolean) -> Unit)? = null
        var funAfterUpdate30File: ((success: Boolean) -> Unit)? = null
        var funAfterTrash30File: ((success: Boolean) -> Unit)? = null
        var funRecoverableSecurity: ((success: Boolean) -> Unit)? = null
        var funAfterManageMediaPermission: (() -> Unit)? = null

        /*
         * azu27 第五輪（Codex 第 12 項）：授權框、系統確認框的回呼各只有一格（靜態欄位）。
         * 新的要求進來時，前一個還在等的先回報「沒成」（false）：原本直接蓋掉，前一個操作永遠等不到結果
         * （畫面卡住、剛抄進回收桶的照片一直卡在處理中）。結果回來就拿走（清掉），不留著舊的回呼和 Activity。
         */
        fun azuSetSafCallback(callback: (success: Boolean) -> Unit) {
            val old = funAfterSAFPermission
            funAfterSAFPermission = callback
            org.fossify.commons.helpers.AzuCallbackSlot.abandon(old, callback)
        }

        fun azuSetSdk30Callback(callback: (success: Boolean) -> Unit) {
            val old = funAfterSdk30Action
            funAfterSdk30Action = callback
            org.fossify.commons.helpers.AzuCallbackSlot.abandon(old, callback)
        }

        fun azuTakeSafCallback(): ((success: Boolean) -> Unit)? = funAfterSAFPermission.also { funAfterSAFPermission = null }

        fun azuTakeSdk30Callback(): ((success: Boolean) -> Unit)? = funAfterSdk30Action.also { funAfterSdk30Action = null }
    }

    abstract fun getAppIconIDs(): ArrayList<Int>

    abstract fun getAppLauncherName(): String

    abstract fun getRepositoryName(): String?

    /** Return true if the back press was consumed. */
    protected open fun onBackPressedCompat(): Boolean = false

    /** Use when a screen needs to temporarily ignore back (e.g., during animations). */
    protected fun setBackHandlingEnabled(enabled: Boolean) {
        backCallback.isEnabled = enabled
    }

    /** If a subclass wants to explicitly trigger the default behaviour. */
    protected fun performDefaultBack() {
        backCallback.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        backCallback.isEnabled = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (useDynamicTheme) {
            setTheme(getThemeId(showTransparentTop = true))
        }

        installFontInflaterFactory()
        super.onCreate(savedInstanceState)
        useBinaryStorageUnits = baseConfig.useBinaryStorageUnits
        WindowCompat.enableEdgeToEdge(window)
        registerBackPressedCallback()

        if (!isFossifyOrAzuPackage()) { // Azu 相簿
            if ((0..50).random() == 10 || baseConfig.appRunCount % 100 == 0) {
                showModdedAppWarning()
            }
        }
    }

    private fun installFontInflaterFactory() {
        val inflater = layoutInflater
        if (inflater.factory2 != null) return

        val appCompatDelegate = delegate
        LayoutInflaterCompat.setFactory2(inflater, object : LayoutInflater.Factory2 {
            override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? {
                val view = appCompatDelegate.createView(parent, name, context, attrs)
                val textView = view as? TextView ?: return view
                applyFontToTextView(textView)
                return view
            }

            override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? {
                return onCreateView(null, name, context, attrs)
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (useBinaryStorageUnits != baseConfig.useBinaryStorageUnits) {
            recreate()
            return
        }
        if (useDynamicTheme) {
            setTheme(getThemeId(showTransparentTop = true))
            updateBackgroundColor(getProperBackgroundColor())
        }

        updateRecentsAppIcon()
        maybeLaunchAppUnlockActivity(requestCode = REQUEST_APP_UNLOCK)
    }

    override fun onDestroy() {
        super.onDestroy()
        funAfterSAFPermission = null
        actionOnPermission = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ViewCompat.requestApplyInsets(findViewById(android.R.id.content))
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> {
                hideKeyboard()
                finish()
            }

            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun attachBaseContext(newBase: Context) {
        if (newBase.baseConfig.useEnglish && !isTiramisuPlus()) {
            super.attachBaseContext(MyContextWrapper(newBase).wrap(newBase, "en"))
        } else {
            super.attachBaseContext(newBase)
        }
    }

    fun registerBackPressedCallback() {
        backCallback = onBackPressedDispatcher.addCallback(this) {
            if (onBackPressedCompat()) return@addCallback
            // fallback to system
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
            isEnabled = true
        }
    }

    fun updateBackgroundColor(color: Int = baseConfig.backgroundColor) {
        window.decorView.setBackgroundColor(color)
    }

    fun setupTopAppBar(
        topAppBar: MyAppBarLayout,
        navigationIcon: NavigationIcon = NavigationIcon.None,
        topBarColor: Int = getRequiredTopBarColor(),
        searchMenuItem: MenuItem? = null,
    ) {
        val contrastColor = topBarColor.getContrastColor()
        if (navigationIcon != NavigationIcon.None) {
            val drawableId = if (navigationIcon == NavigationIcon.Cross) {
                R.drawable.ic_cross_vector
            } else {
                R.drawable.ic_arrow_left_vector
            }

            topAppBar.toolbar?.navigationIcon =
                resources.getColoredDrawableWithColor(drawableId, contrastColor)
            topAppBar.toolbar?.setNavigationContentDescription(navigationIcon.accessibilityResId)
        }

        topAppBar.toolbar?.setNavigationOnClickListener {
            hideKeyboard()
            finish()
        }

        updateTopBarColors(topAppBar, topBarColor)

        if (!isSearchBarEnabled) {
            searchMenuItem?.actionView
                ?.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)
                ?.apply {
                    applyColorFilter(contrastColor)
                }

            searchMenuItem?.actionView
                ?.findViewById<EditText>(androidx.appcompat.R.id.search_src_text)
                ?.apply {
                    setTextColor(contrastColor)
                    setHintTextColor(contrastColor.adjustAlpha(MEDIUM_ALPHA))
                    hint = "${getString(R.string.search)}…"

                    if (isQPlus()) {
                        textCursorDrawable = null
                    }
                }

            // search underline
            searchMenuItem?.actionView
                ?.findViewById<View>(androidx.appcompat.R.id.search_plate)
                ?.apply {
                    background.setColorFilter(contrastColor, PorterDuff.Mode.MULTIPLY)
                }
        }
    }

    fun updateRecentsAppIcon() {
        if (baseConfig.isUsingModifiedAppIcon) {
            val appIconIDs = getAppIconIDs()
            val currentAppIconColorIndex = getCurrentAppIconColorIndex()
            if (appIconIDs.size - 1 < currentAppIconColorIndex) {
                return
            }

            val recentsIcon =
                BitmapFactory.decodeResource(resources, appIconIDs[currentAppIconColorIndex])
            val title = getAppLauncherName()
            val color = baseConfig.primaryColor

            val description = ActivityManager.TaskDescription(title, recentsIcon, color)
            setTaskDescription(description)
        }
    }

    fun updateMenuItemColors(
        menu: Menu?,
        baseColor: Int = getProperStatusBarColor(),
        forceWhiteIcons: Boolean = false
    ) {
        if (menu == null) {
            return
        }

        var color = baseColor.getContrastColor()
        if (forceWhiteIcons) {
            color = Color.WHITE
        }

        for (i in 0 until menu.size) {
            try {
                menu[i].icon?.mutate()?.setTint(color) // Azu 相簿：先 mutate，免得把別頁同一個圖示也染色
            } catch (ignored: Exception) {
            }
        }
    }

    private fun getCurrentAppIconColorIndex(): Int {
        val appIconColor = baseConfig.appIconColor
        getAppIconColors().forEachIndexed { index, color ->
            if (color == appIconColor) {
                return index
            }
        }
        return 0
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        val partition = try {
            checkedDocumentPath.substring(9, 18)
        } catch (e: Exception) {
            ""
        }

        val sdOtgPattern = Pattern.compile(SD_OTG_SHORT)
        if (requestCode == CREATE_DOCUMENT_SDK_30) {
            if (resultCode == RESULT_OK && resultData != null && resultData.data != null) {

                val treeUri = resultData.data
                val checkedUri = buildDocumentUriSdk30(checkedDocumentPath)

                if (treeUri != checkedUri) {
                    toast(getString(R.string.wrong_folder_selected, checkedDocumentPath))
                    // azu27 第五輪（Codex 第 12 項）：選錯資料夾這次就算沒授權（原本直接結束，等結果的操作永遠等不到）
                    azuTakeSdk30Callback()?.invoke(false)
                    return
                }

                val takeFlags =
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                applicationContext.contentResolver.takePersistableUriPermission(treeUri, takeFlags)
                val funAfter = funAfterSdk30Action
                funAfterSdk30Action = null
                funAfter?.invoke(true)
            } else {
                azuTakeSdk30Callback()?.invoke(false)
            }

        } else if (requestCode == OPEN_DOCUMENT_TREE_FOR_SDK_30) {
            if (resultCode == RESULT_OK && resultData != null && resultData.data != null) {
                val treeUri = resultData.data
                val checkedUri = createFirstParentTreeUri(checkedDocumentPath)

                if (treeUri != checkedUri) {
                    val level = getFirstParentLevel(checkedDocumentPath)
                    val firstParentPath = checkedDocumentPath.getFirstParentPath(this, level)
                    toast(getString(R.string.wrong_folder_selected, humanizePath(firstParentPath)))
                    // azu27 第五輪（Codex 第 12 項）：選錯資料夾這次就算沒授權（原本直接結束，等結果的操作永遠等不到）
                    azuTakeSdk30Callback()?.invoke(false)
                    return
                }

                val takeFlags =
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                applicationContext.contentResolver.takePersistableUriPermission(treeUri, takeFlags)
                val funAfter = funAfterSdk30Action
                funAfterSdk30Action = null
                funAfter?.invoke(true)
            } else {
                azuTakeSdk30Callback()?.invoke(false)
            }

        } else if (requestCode == OPEN_DOCUMENT_TREE_FOR_ANDROID_DATA_OR_OBB) {
            if (resultCode == RESULT_OK && resultData != null && resultData.data != null) {
                if (isProperAndroidRoot(checkedDocumentPath, resultData.data!!)) {
                    if (resultData.dataString == baseConfig.OTGTreeUri || resultData.dataString == baseConfig.sdTreeUri) {
                        val pathToSelect = createAndroidDataOrObbPath(checkedDocumentPath)
                        toast(getString(R.string.wrong_folder_selected, pathToSelect))
                        // azu27 第五輪（Codex 第 12 項）：選錯就算這次沒授權（原本直接結束，等結果的操作永遠等不到）
                        azuTakeSafCallback()?.invoke(false)
                        return
                    }

                    val treeUri = resultData.data
                    storeAndroidTreeUri(checkedDocumentPath, treeUri.toString())

                    val takeFlags =
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    applicationContext.contentResolver.takePersistableUriPermission(
                        treeUri!!,
                        takeFlags
                    )
                    azuTakeSafCallback()?.invoke(true)
                } else {
                    toast(
                        getString(
                            R.string.wrong_folder_selected,
                            createAndroidDataOrObbPath(checkedDocumentPath)
                        )
                    )
                    Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                        if (isRPlus()) {
                            putExtra(
                                DocumentsContract.EXTRA_INITIAL_URI,
                                createAndroidDataOrObbUri(checkedDocumentPath)
                            )
                        }

                        try {
                            startActivityForResult(this, requestCode)
                        } catch (e: Exception) {
                            showErrorToast(e)
                        }
                    }
                }
            } else {
                azuTakeSafCallback()?.invoke(false)
            }
        } else if (requestCode == OPEN_DOCUMENT_TREE_SD) {
            if (resultCode == RESULT_OK && resultData != null && resultData.data != null) {
                val isProperPartition = partition.isEmpty() || !sdOtgPattern.matcher(partition)
                    .matches() || (sdOtgPattern.matcher(partition)
                    .matches() && resultData.dataString!!.contains(partition))
                if (isProperSDRootFolder(resultData.data!!) && isProperPartition) {
                    if (resultData.dataString == baseConfig.OTGTreeUri) {
                        toast(R.string.sd_card_usb_same)
                        // azu27 第五輪（Codex 第 12 項）：選錯就算這次沒授權
                        azuTakeSafCallback()?.invoke(false)
                        return
                    }

                    saveTreeUri(resultData)
                    azuTakeSafCallback()?.invoke(true)
                } else {
                    toast(R.string.wrong_root_selected)
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)

                    try {
                        startActivityForResult(intent, requestCode)
                    } catch (e: Exception) {
                        showErrorToast(e)
                    }
                }
            } else {
                azuTakeSafCallback()?.invoke(false)
            }
        } else if (requestCode == OPEN_DOCUMENT_TREE_OTG) {
            if (resultCode == RESULT_OK && resultData != null && resultData.data != null) {
                val isProperPartition = partition.isEmpty() || !sdOtgPattern.matcher(partition)
                    .matches() || (sdOtgPattern.matcher(partition)
                    .matches() && resultData.dataString!!.contains(partition))
                if (isProperOTGRootFolder(resultData.data!!) && isProperPartition) {
                    if (resultData.dataString == baseConfig.sdTreeUri) {
                        azuTakeSafCallback()?.invoke(false)
                        toast(R.string.sd_card_usb_same)
                        return
                    }
                    baseConfig.OTGTreeUri = resultData.dataString!!
                    baseConfig.OTGPartition =
                        baseConfig.OTGTreeUri.removeSuffix("%3A").substringAfterLast('/')
                            .trimEnd('/')
                    updateOTGPathFromPartition()

                    val takeFlags =
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    applicationContext.contentResolver.takePersistableUriPermission(
                        resultData.data!!,
                        takeFlags
                    )

                    azuTakeSafCallback()?.invoke(true)
                } else {
                    toast(R.string.wrong_root_selected_usb)
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)

                    try {
                        startActivityForResult(intent, requestCode)
                    } catch (e: Exception) {
                        showErrorToast(e)
                    }
                }
            } else {
                azuTakeSafCallback()?.invoke(false)
            }
        } else if (requestCode == SELECT_EXPORT_SETTINGS_FILE_INTENT && resultCode == RESULT_OK && resultData != null && resultData.data != null) {
            val outputStream = contentResolver.openOutputStream(resultData.data!!)
            exportSettingsTo(outputStream, configItemsToExport)
        } else if (requestCode == DELETE_FILE_SDK_30_HANDLER) {
            // azu27 審查（Codex 第 12 項）：用過就清掉，之後別的結果不會叫到這次的回呼
            val funAfter = funAfterSdk30Action
            funAfterSdk30Action = null
            funAfter?.invoke(resultCode == RESULT_OK)
        } else if (requestCode == RECOVERABLE_SECURITY_HANDLER) {
            // azu27 第五輪（Codex 第 12 項）：先拿走再叫（回呼裡又要一次授權時，新的那個不會被這裡清掉）
            val funAfter = funRecoverableSecurity
            funRecoverableSecurity = null
            funAfter?.invoke(resultCode == RESULT_OK)
        } else if (requestCode == UPDATE_FILE_SDK_30_HANDLER) {
            // azu27 第五輪（Codex 第 12 項）：用過就清掉（原本一直留著，之後別的結果可能叫到這次的回呼）
            val funAfter = funAfterUpdate30File
            funAfterUpdate30File = null
            funAfter?.invoke(resultCode == RESULT_OK)
        } else if (requestCode == MANAGE_MEDIA_RC) {
            funAfterManageMediaPermission?.invoke()
        } else if (requestCode == TRASH_FILE_SDK_30_HANDLER) {
            val funAfter = funAfterTrash30File
            funAfterTrash30File = null
            funAfter?.invoke(resultCode == RESULT_OK)
        }
    }

    private fun saveTreeUri(resultData: Intent) {
        val treeUri = resultData.data
        baseConfig.sdTreeUri = treeUri.toString()

        val takeFlags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        applicationContext.contentResolver.takePersistableUriPermission(treeUri!!, takeFlags)
    }

    private fun isProperSDRootFolder(uri: Uri): Boolean {
        return isExternalStorageDocument(uri) && isRootUri(uri) && !isInternalStorage(uri)
    }

    private fun isProperSDFolder(uri: Uri): Boolean {
        return isExternalStorageDocument(uri) && !isInternalStorage(uri)
    }

    private fun isProperOTGRootFolder(uri: Uri): Boolean {
        return isExternalStorageDocument(uri) && isRootUri(uri) && !isInternalStorage(uri)
    }

    private fun isProperOTGFolder(uri: Uri): Boolean {
        return isExternalStorageDocument(uri) && !isInternalStorage(uri)
    }

    private fun isRootUri(uri: Uri) = uri.lastPathSegment?.endsWith(":") ?: false

    private fun isInternalStorage(uri: Uri): Boolean {
        return isExternalStorageDocument(uri) && DocumentsContract.getTreeDocumentId(uri)
            .contains("primary")
    }

    private fun isAndroidDir(uri: Uri): Boolean {
        return isExternalStorageDocument(uri) && DocumentsContract.getTreeDocumentId(uri)
            .contains(":Android")
    }

    private fun isInternalStorageAndroidDir(uri: Uri): Boolean {
        return isInternalStorage(uri) && isAndroidDir(uri)
    }

    private fun isOTGAndroidDir(uri: Uri): Boolean {
        return isProperOTGFolder(uri) && isAndroidDir(uri)
    }

    private fun isSDAndroidDir(uri: Uri): Boolean {
        return isProperSDFolder(uri) && isAndroidDir(uri)
    }

    private fun isExternalStorageDocument(uri: Uri): Boolean {
        return EXTERNAL_STORAGE_PROVIDER_AUTHORITY == uri.authority
    }

    private fun isProperAndroidRoot(path: String, uri: Uri): Boolean {
        return when {
            isPathOnOTG(path) -> isOTGAndroidDir(uri)
            isPathOnSD(path) -> isSDAndroidDir(uri)
            else -> isInternalStorageAndroidDir(uri)
        }
    }

    fun startAboutActivity(
        appNameId: Int,
        licenseMask: Long,
        versionName: String,
        faqItems: ArrayList<FAQItem>,
        showFAQBeforeMail: Boolean
    ) {
        hideKeyboard()
        Intent(applicationContext, AboutActivity::class.java).apply {
            putExtra(APP_ICON_IDS, getAppIconIDs())
            putExtra(APP_LAUNCHER_NAME, getAppLauncherName())
            putExtra(APP_NAME, getString(appNameId))
            putExtra(APP_REPOSITORY_NAME, getRepositoryName())
            putExtra(APP_LICENSES, licenseMask)
            putExtra(APP_VERSION_NAME, versionName)
            putExtra(APP_PACKAGE_NAME, baseConfig.appId)
            putExtra(APP_FAQ, faqItems)
            putExtra(SHOW_FAQ_BEFORE_MAIL, showFAQBeforeMail)
            startActivity(this)
        }
    }

    fun startCustomizationActivity() {
        if (!packageName.contains("yfissof".reversed(), true)) {
            if (baseConfig.appRunCount > 100) {
                showModdedAppWarning()
                return
            }
        }

        Intent(applicationContext, CustomizationActivity::class.java).apply {
            putExtra(APP_ICON_IDS, getAppIconIDs())
            putExtra(APP_LAUNCHER_NAME, getAppLauncherName())
            startActivity(this)
        }
    }

    fun launchCustomizeNotificationsIntent() {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            startActivity(this)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun launchChangeAppLanguageIntent() {
        try {
            Intent(Settings.ACTION_APP_LOCALE_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
                startActivity(this)
            }
        } catch (e: Exception) {
            openDeviceSettings()
        }
    }

    // synchronous return value determines only if we are showing the SAF dialog, callback result tells if the SD or OTG permission has been granted
    fun handleSAFDialog(path: String, callback: (success: Boolean) -> Unit): Boolean {
        hideKeyboard()
        return if (!isFossifyOrAzuPackage()) { // Azu 相簿
            callback(true)
            false
        } else if (isShowingSAFDialog(path) || isShowingOTGDialog(path)) {
            azuSetSafCallback(callback)
            true
        } else {
            callback(true)
            false
        }
    }

    fun handleSAFDialogSdk30(
        path: String,
        showRationale: Boolean = true,
        callback: (success: Boolean) -> Unit
    ): Boolean {
        hideKeyboard()
        return if (!isFossifyOrAzuPackage()) { // Azu 相簿
            callback(true)
            false
        } else if (isShowingSAFDialogSdk30(path, showRationale)) {
            azuSetSdk30Callback(callback)
            true
        } else {
            callback(true)
            false
        }
    }

    fun checkManageMediaOrHandleSAFDialogSdk30(
        path: String,
        callback: (success: Boolean) -> Unit
    ): Boolean {
        hideKeyboard()
        return if (canManageMedia()) {
            callback(true)
            false
        } else {
            handleSAFDialogSdk30(path = path, callback = callback)
        }
    }

    fun handleSAFCreateDocumentDialogSdk30(
        path: String,
        callback: (success: Boolean) -> Unit
    ): Boolean {
        hideKeyboard()
        return if (!isFossifyOrAzuPackage()) { // Azu 相簿
            callback(true)
            false
        } else if (isShowingSAFCreateDocumentDialogSdk30(path)) {
            azuSetSdk30Callback(callback)
            true
        } else {
            callback(true)
            false
        }
    }

    fun handleAndroidSAFDialog(
        path: String,
        openInSystemAppAllowed: Boolean = false,
        callback: (success: Boolean) -> Unit
    ): Boolean {
        hideKeyboard()
        return if (!isFossifyOrAzuPackage()) { // Azu 相簿
            callback(true)
            false
        } else if (isShowingAndroidSAFDialog(path, openInSystemAppAllowed)) {
            azuSetSafCallback(callback)
            true
        } else {
            callback(true)
            false
        }
    }

    fun handleOTGPermission(callback: (success: Boolean) -> Unit) {
        hideKeyboard()
        if (baseConfig.OTGTreeUri.isNotEmpty()) {
            callback(true)
            return
        }

        azuSetSafCallback(callback)
        WritePermissionDialog(this, WritePermissionDialogMode.Otg) {
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                try {
                    startActivityForResult(this, OPEN_DOCUMENT_TREE_OTG)
                    return@apply
                } catch (e: Exception) {
                    type = "*/*"
                }

                try {
                    startActivityForResult(this, OPEN_DOCUMENT_TREE_OTG)
                } catch (e: ActivityNotFoundException) {
                    toast(R.string.system_service_disabled, Toast.LENGTH_LONG)
                } catch (e: Exception) {
                    toast(R.string.unknown_error_occurred)
                }
            }
        }
    }

    @SuppressLint("NewApi")
    fun deleteSDK30Uris(uris: List<Uri>, callback: (success: Boolean) -> Unit) {
        hideKeyboard()
        if (isRPlus()) {
            azuSetSdk30Callback(callback)
            try {
                val deleteRequest =
                    MediaStore.createDeleteRequest(contentResolver, uris).intentSender
                startIntentSenderForResult(deleteRequest, DELETE_FILE_SDK_30_HANDLER, null, 0, 0, 0)
            } catch (e: Exception) {
                showErrorToast(e)
                // azu27 審查（Codex 第 12 項）：確認框跳不出來也要回報（沒刪），等結果的地方才不會一直等
                funAfterSdk30Action = null
                callback(false)
            }
        } else {
            callback(false)
        }
    }

    @SuppressLint("NewApi")
    fun trashSDK30Uris(
        uris: List<Uri>,
        toTrash: Boolean,
        callback: (success: Boolean) -> Unit
    ) {
        hideKeyboard()
        if (isRPlus()) {
            funAfterTrash30File = callback
            try {
                val trashRequest =
                    MediaStore.createTrashRequest(contentResolver, uris, toTrash).intentSender
                startIntentSenderForResult(trashRequest, TRASH_FILE_SDK_30_HANDLER, null, 0, 0, 0)
            } catch (e: Exception) {
                showErrorToast(e)
                // azu27 第五輪（Codex 第 12 項）：確認框跳不出來也要回報（沒成），等結果的地方才不會一直等
                funAfterTrash30File = null
                callback(false)
            }
        } else {
            callback(false)
        }
    }

    @SuppressLint("NewApi")
    fun updateSDK30Uris(
        uris: List<Uri>,
        callback: (success: Boolean) -> Unit
    ) {
        hideKeyboard()
        if (isRPlus()) {
            funAfterUpdate30File = callback
            try {
                val writeRequest = MediaStore.createWriteRequest(contentResolver, uris).intentSender
                startIntentSenderForResult(writeRequest, UPDATE_FILE_SDK_30_HANDLER, null, 0, 0, 0)
            } catch (e: Exception) {
                showErrorToast(e)
                // azu27 第五輪（Codex 第 12 項）：確認框跳不出來也要回報（沒成），等結果的地方才不會一直等
                funAfterUpdate30File = null
                callback(false)
            }
        } else {
            callback(false)
        }
    }

    @SuppressLint("NewApi")
    fun handleRecoverableSecurityException(callback: (success: Boolean) -> Unit) {
        try {
            callback.invoke(true)
        } catch (securityException: SecurityException) {
            if (isQPlus()) {
                funRecoverableSecurity = callback
                val recoverableSecurityException =
                    securityException as? RecoverableSecurityException ?: throw securityException
                val intentSender = recoverableSecurityException.userAction.actionIntent.intentSender
                startIntentSenderForResult(
                    intent = intentSender,
                    requestCode = RECOVERABLE_SECURITY_HANDLER,
                    fillInIntent = null,
                    flagsMask = 0,
                    flagsValues = 0,
                    extraFlags = 0
                )
            } else {
                callback(false)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun launchMediaManagementIntent(callback: () -> Unit) {
        Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA).apply {
            data = "package:$packageName".toUri()
            try {
                startActivityForResult(this, MANAGE_MEDIA_RC)
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
        funAfterManageMediaPermission = callback
    }

    fun copyMoveFilesTo(
        fileDirItems: ArrayList<FileDirItem>,
        source: String,
        destination: String,
        isCopyOperation: Boolean,
        copyPhotoVideoOnly: Boolean,
        copyHidden: Boolean,
        callback: (destinationPath: String, results: List<kotlin.Pair<String, String>>, keptSources: Set<String>) -> Unit,
    ) {
        val copyMoveListener = azuCopyMoveListener(callback)
        if (source == destination) {
            toast(R.string.source_and_destination_same)
            return
        }

        if (!getDoesFilePathExist(destination)) {
            toast(R.string.invalid_destination)
            return
        }

        handleSAFDialog(destination) {
            if (!it) {
                copyMoveListener.copyFailed()
                return@handleSAFDialog
            }

            handleSAFDialogSdk30(destination) {
                if (!it) {
                    copyMoveListener.copyFailed()
                    return@handleSAFDialogSdk30
                }

                var fileCountToCopy = fileDirItems.size
                if (isCopyOperation) {
                    val recycleBinPath = fileDirItems.first().isRecycleBinPath(this)
                    if (canManageMedia() && !recycleBinPath) {
                        // azu27 審查（Codex 第 18 項）：網址在背景查
                        ensureBackgroundThread {
                            val fileUris = getFileUrisFromFileDirItems(fileDirItems)
                            runOnUiThread {
                                updateSDK30Uris(fileUris) { sdk30UriSuccess ->
                                    if (sdk30UriSuccess) {
                                        startCopyMove(
                                            files = fileDirItems,
                                            destinationPath = destination,
                                            isCopyOperation = isCopyOperation,
                                            copyPhotoVideoOnly = copyPhotoVideoOnly,
                                            copyHidden = copyHidden,
                                            listener = copyMoveListener
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        startCopyMove(
                            files = fileDirItems,
                            destinationPath = destination,
                            isCopyOperation = isCopyOperation,
                            copyPhotoVideoOnly = copyPhotoVideoOnly,
                            copyHidden = copyHidden,
                            listener = copyMoveListener
                        )
                    }
                } else {
                    if (isPathOnOTG(source) || isPathOnOTG(destination) || isPathOnSD(source) || isPathOnSD(
                            destination
                        ) ||
                        isRestrictedSAFOnlyRoot(source) || isRestrictedSAFOnlyRoot(destination) ||
                        isAccessibleWithSAFSdk30(source) || isAccessibleWithSAFSdk30(destination) ||
                        fileDirItems.first().isDirectory
                    ) {
                        handleSAFDialog(source) { safSuccess ->
                            if (safSuccess) {
                                val recycleBinPath = fileDirItems.first().isRecycleBinPath(this)
                                if (canManageMedia() && !recycleBinPath) {
                                    // azu27 審查（Codex 第 18 項）：網址在背景查
                                    ensureBackgroundThread {
                                        val fileUris = getFileUrisFromFileDirItems(fileDirItems)
                                        runOnUiThread {
                                            updateSDK30Uris(fileUris) { sdk30UriSuccess ->
                                                if (sdk30UriSuccess) {
                                                    startCopyMove(
                                                        files = fileDirItems,
                                                        destinationPath = destination,
                                                        isCopyOperation = isCopyOperation,
                                                        copyPhotoVideoOnly = copyPhotoVideoOnly,
                                                        copyHidden = copyHidden,
                                                        listener = copyMoveListener
                                                    )
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    startCopyMove(
                                        files = fileDirItems,
                                        destinationPath = destination,
                                        isCopyOperation = isCopyOperation,
                                        copyPhotoVideoOnly = copyPhotoVideoOnly,
                                        copyHidden = copyHidden,
                                        listener = copyMoveListener
                                    )
                                }
                            }
                        }
                    } else {
                        try {
                            checkConflicts(fileDirItems, destination, 0, LinkedHashMap()) {
                                toast(R.string.moving)
                                ensureBackgroundThread {
                                    val updatedPaths = ArrayList<String>(fileDirItems.size)
                                    val destinationFolder = File(destination)
                                    // Azu 相簿（12/25）：搬之前記下媒體庫的拍攝時間，新路徑掃描完放回同一個值（舊路徑那筆馬上會被刪掉）
                                    val takenBefore = org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, fileDirItems.map { it.path })
                                    val moved = ArrayList<kotlin.Pair<String, String>>()
                                    var azuUnknownTaken = 0
                                    for (oldFileDirItem in fileDirItems) {
                                        // azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的拍攝時間，搬完就放不回去，這一張不搬（原檔不動）
                                        if (org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(oldFileDirItem.path))) {
                                            azuUnknownTaken++
                                            continue
                                        }
                                        var newFile = File(destinationFolder, oldFileDirItem.name)
                                        if (newFile.exists()) {
                                            when {
                                                getConflictResolution(it, newFile.absolutePath) == CONFLICT_SKIP -> fileCountToCopy--
                                                getConflictResolution(it, newFile.absolutePath) == CONFLICT_KEEP_BOTH -> newFile = getAlternativeFile(newFile)
                                                // Azu 相簿：原本選「覆蓋」會先把目的地那張別的照片直接刪掉（不進回收桶）。改成一律跳過，絕不刪別的檔
                                                else -> fileCountToCopy--
                                            }
                                        }

                                        if (!newFile.exists() && File(oldFileDirItem.path).renameTo(newFile)) {
                                            if (!baseConfig.keepLastModified) {
                                                newFile.setLastModified(System.currentTimeMillis())
                                            }
                                            // 搬成功才登記（綁這次操作和新檔的身分）
                                            org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(
                                                newFile.absolutePath, takenBefore.taken(oldFileDirItem.path), source = oldFileDirItem.path
                                            )
                                            updatedPaths.add(newFile.absolutePath)
                                            // 「保留兩者」改了名字的也照實際路徑交回去，呼叫的地方用這份掃描、搬日期和收藏
                                            moved.add(oldFileDirItem.path to newFile.absolutePath)
                                            deleteFromMediaStore(oldFileDirItem.path)
                                        }
                                    }
                                    if (azuUnknownTaken > 0) toast(getString(R.string.azu_taken_unknown_skipped, azuUnknownTaken))

                                    runOnUiThread {
                                        if (updatedPaths.isEmpty()) {
                                            copyMoveListener.copySucceededWithResults(
                                                copyOnly = false,
                                                copiedAll = fileCountToCopy == 0,
                                                destinationPath = destination,
                                                wasCopyingOneFileOnly = false,
                                                results = moved,
                                            )
                                        } else {
                                            copyMoveListener.copySucceededWithResults(
                                                copyOnly = false,
                                                copiedAll = fileCountToCopy <= updatedPaths.size,
                                                destinationPath = destination,
                                                wasCopyingOneFileOnly = updatedPaths.size == 1,
                                                results = moved,
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            showErrorToast(e)
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("DefaultLocale")
    fun getAlternativeFile(file: File): File {
        var fileIndex = 1
        var newFile: File?
        do {
            val newName =
                String.format("%s(%d).%s", file.nameWithoutExtension, fileIndex, file.extension)
            newFile = File(file.parent, newName)
            fileIndex++
        } while (getDoesFilePathExist(newFile!!.absolutePath))
        return newFile
    }

    private fun startCopyMove(
        files: ArrayList<FileDirItem>,
        destinationPath: String,
        isCopyOperation: Boolean,
        copyPhotoVideoOnly: Boolean,
        copyHidden: Boolean,
        listener: CopyMoveListener,
    ) {
        val availableSpace = destinationPath.getAvailableStorageB()
        val sumToCopy = files.sumByLong { it.getProperSize(applicationContext, copyHidden) }
        if (availableSpace == -1L || sumToCopy < availableSpace) {
            checkConflicts(files, destinationPath, 0, LinkedHashMap()) {
                toast(if (isCopyOperation) R.string.copying else R.string.moving)
                val pair = Pair(files, destinationPath)
                // Azu 相簿：原本不允許通知就不給複製／搬移（只跳「需要權限」）。
                // 通知只是用來顯示進度，所以改成不允許也照樣做，只是通知列不會有進度。
                handleNotificationPermission { _ ->
                    CopyMoveTask(
                        activity = this,
                        copyOnly = isCopyOperation,
                        copyMediaOnly = copyPhotoVideoOnly,
                        conflictResolutions = it,
                        listener = listener,
                        copyHidden = copyHidden
                    ).execute(pair)
                }
            }
        } else {
            val text = String.format(
                getString(R.string.no_space),
                sumToCopy.formatSize(),
                availableSpace.formatSize()
            )
            toast(text, Toast.LENGTH_LONG)
        }
    }

    fun checkConflicts(
        files: ArrayList<FileDirItem>,
        destinationPath: String,
        index: Int,
        conflictResolutions: LinkedHashMap<String, Int>,
        callback: (resolutions: LinkedHashMap<String, Int>) -> Unit,
    ) {
        if (index == files.size) {
            callback(conflictResolutions)
            return
        }

        val file = files[index]
        val newFileDirItem = FileDirItem(
            path = "$destinationPath/${file.name}",
            name = file.name,
            isDirectory = file.isDirectory
        )
        ensureBackgroundThread {
            if (getDoesFilePathExist(newFileDirItem.path)) {
                runOnUiThread {
                    FileConflictDialog(
                        activity = this,
                        fileDirItem = newFileDirItem,
                        showApplyToAllCheckbox = files.size > 1
                    ) { resolution, applyForAll ->
                        if (applyForAll) {
                            conflictResolutions.clear()
                            conflictResolutions[""] = resolution
                            checkConflicts(
                                files = files,
                                destinationPath = destinationPath,
                                index = files.size,
                                conflictResolutions = conflictResolutions,
                                callback = callback
                            )
                        } else {
                            conflictResolutions[newFileDirItem.path] = resolution
                            checkConflicts(
                                files = files,
                                destinationPath = destinationPath,
                                index = index + 1,
                                conflictResolutions = conflictResolutions,
                                callback = callback
                            )
                        }
                    }
                }
            } else {
                runOnUiThread {
                    checkConflicts(
                        files = files,
                        destinationPath = destinationPath,
                        index = index + 1,
                        conflictResolutions = conflictResolutions,
                        callback = callback
                    )
                }
            }
        }
    }

    fun handlePermission(
        permissionId: Int,
        callback: (granted: Boolean) -> Unit
    ) {
        actionOnPermission = null
        if (hasPermission(permissionId)) {
            callback(true)
        } else {
            isAskingPermissions = true
            actionOnPermission = callback
            ActivityCompat.requestPermissions(
                this,
                arrayOf(getPermissionString(permissionId)),
                GENERIC_PERM_HANDLER
            )
        }
    }

    fun handlePartialMediaPermissions(
        permissionIds: Collection<Int>,
        force: Boolean = false,
        callback: (granted: Boolean) -> Unit
    ) {
        actionOnPermission = null
        if (isUpsideDownCakePlus()) {
            if (hasPermission(PERMISSION_READ_MEDIA_VISUAL_USER_SELECTED) && !force) {
                callback(true)
            } else {
                isAskingPermissions = true
                actionOnPermission = callback
                ActivityCompat.requestPermissions(
                    this,
                    permissionIds.map { getPermissionString(it) }.toTypedArray(),
                    GENERIC_PERM_HANDLER
                )
            }
        } else {
            if (hasAllPermissions(permissionIds)) {
                callback(true)
            } else {
                isAskingPermissions = true
                actionOnPermission = callback
                ActivityCompat.requestPermissions(
                    this,
                    permissionIds.map { getPermissionString(it) }.toTypedArray(),
                    GENERIC_PERM_HANDLER
                )
            }
        }
    }

    fun handleNotificationPermission(callback: (granted: Boolean) -> Unit) {
        if (!isTiramisuPlus()) {
            callback(true)
        } else {
            handlePermission(PERMISSION_POST_NOTIFICATIONS) { granted ->
                callback(granted)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        isAskingPermissions = false
        if (requestCode == GENERIC_PERM_HANDLER && grantResults.isNotEmpty()) {
            actionOnPermission?.invoke(grantResults[0] == 0)
        }
    }

    /**
     * azu27 審查（Codex 第 13 項）：每次複製／搬移各有自己的 listener，直接帶著這次的回呼和結果。
     * 原本回呼和結果放在 Activity 共用的欄位，兩批同時做會互相蓋掉（第一批複製完拿到第二批搬移的回呼，
     * 把複製當成搬移，收藏、標籤、日期被搬走）。
     */
    private fun azuCopyMoveListener(
        callback: (destinationPath: String, results: List<kotlin.Pair<String, String>>, keptSources: Set<String>) -> Unit
    ): CopyMoveListener = object : CopyMoveListener {
        override fun copySucceededWithResults(
            copyOnly: Boolean, copiedAll: Boolean, destinationPath: String, wasCopyingOneFileOnly: Boolean,
            results: List<kotlin.Pair<String, String>>, keptSources: Set<String>
        ) {
            if (keptSources.isNotEmpty()) {
                toast(getString(R.string.azu_move_kept_sources, keptSources.size), Toast.LENGTH_LONG)
            } else {
                toastCopyMoveDone(copyOnly, copiedAll, wasCopyingOneFileOnly)
            }
            callback(destinationPath, results, keptSources)
        }

        override fun copySucceeded(
            copyOnly: Boolean,
            copiedAll: Boolean,
            destinationPath: String,
            wasCopyingOneFileOnly: Boolean
        ) {
            copySucceededWithResults(copyOnly, copiedAll, destinationPath, wasCopyingOneFileOnly, emptyList(), emptySet())
        }

        override fun copyFailed() {
            toast(R.string.copy_move_failed)
        }
    }

    private fun toastCopyMoveDone(copyOnly: Boolean, copiedAll: Boolean, wasCopyingOneFileOnly: Boolean) {
        run {
            if (copyOnly) {
                toast(
                    if (copiedAll) {
                        if (wasCopyingOneFileOnly) {
                            R.string.copying_success_one
                        } else {
                            R.string.copying_success
                        }
                    } else {
                        R.string.copying_success_partial
                    }
                )
            } else {
                toast(
                    if (copiedAll) {
                        if (wasCopyingOneFileOnly) {
                            R.string.moving_success_one
                        } else {
                            R.string.moving_success
                        }
                    } else {
                        R.string.moving_success_partial
                    }
                )
            }
        }
    }

    fun checkAppOnSDCard() {
        if (!baseConfig.wasAppOnSDShown && isAppInstalledOnSDCard()) {
            baseConfig.wasAppOnSDShown = true
            ConfirmationDialog(
                activity = this,
                message = "",
                messageId = R.string.app_on_sd_card,
                positive = R.string.ok,
                negative = 0
            ) {}
        }
    }

    fun exportSettings(configItems: LinkedHashMap<String, Any>) {
        configItemsToExport = configItems
        ExportSettingsDialog(
            activity = this,
            defaultFilename = getExportSettingsFilename(),
            hidePath = true
        ) { path, filename ->
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TITLE, filename)
                addCategory(Intent.CATEGORY_OPENABLE)

                try {
                    startActivityForResult(this, SELECT_EXPORT_SETTINGS_FILE_INTENT)
                } catch (e: ActivityNotFoundException) {
                    toast(R.string.system_service_disabled, Toast.LENGTH_LONG)
                } catch (e: Exception) {
                    showErrorToast(e)
                }
            }
        }
    }

    private fun exportSettingsTo(
        outputStream: OutputStream?,
        configItems: LinkedHashMap<String, Any>
    ) {
        if (outputStream == null) {
            toast(R.string.unknown_error_occurred)
            return
        }

        ensureBackgroundThread {
            outputStream.bufferedWriter().use { out ->
                for ((key, value) in configItems) {
                    out.writeLn("$key=$value")
                }
            }

            toast(R.string.settings_exported_successfully)
        }
    }

    private fun getExportSettingsFilename(): String {
        val appName = baseConfig.appId.removeSuffix(".debug")
            .removePrefix("org.fossify.")
        return "$appName-settings_${getCurrentFormattedDateTime()}"
    }

    @SuppressLint("InlinedApi")
    protected fun launchSetDefaultDialerIntent() {
        if (isQPlus()) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (
                roleManager!!.isRoleAvailable(RoleManager.ROLE_DIALER)
                && !roleManager.isRoleHeld(RoleManager.ROLE_DIALER)
            ) {
                val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_DIALER)
                startActivityForResult(intent, REQUEST_CODE_SET_DEFAULT_DIALER)
            }
        } else {
            Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER)
                .putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName)
                .apply {
                    try {
                        startActivityForResult(this, REQUEST_CODE_SET_DEFAULT_DIALER)
                    } catch (e: ActivityNotFoundException) {
                        toast(R.string.no_app_found)
                    } catch (e: Exception) {
                        showErrorToast(e)
                    }
                }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    fun setDefaultCallerIdApp() {
        val roleManager = getSystemService(RoleManager::class.java)
        if (
            roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)
            && !roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        ) {
            val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
            startActivityForResult(intent, REQUEST_CODE_SET_DEFAULT_CALLER_ID)
        }
    }
}
