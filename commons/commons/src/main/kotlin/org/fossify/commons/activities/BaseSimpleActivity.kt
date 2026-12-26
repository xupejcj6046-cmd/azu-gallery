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
import org.fossify.commons.extensions.azuNeedsAndroidSAFDialog
import org.fossify.commons.extensions.azuNeedsCreateDocumentDialogSdk30
import org.fossify.commons.extensions.azuNeedsOTGDialog
import org.fossify.commons.extensions.azuNeedsSAFDialog
import org.fossify.commons.extensions.azuNeedsSAFDialogSdk30
import org.fossify.commons.extensions.azuShowAndroidSAFDialog
import org.fossify.commons.extensions.azuShowCreateDocumentDialogSdk30
import org.fossify.commons.extensions.azuShowOTGPermissionDialog
import org.fossify.commons.extensions.azuShowSAFDialog
import org.fossify.commons.extensions.azuShowSAFDialogSdk30
import org.fossify.commons.extensions.humanizePath
import org.fossify.commons.extensions.isAccessibleWithSAFSdk30
import org.fossify.commons.extensions.isAppInstalledOnSDCard
import org.fossify.commons.extensions.isPathOnOTG
import org.fossify.commons.extensions.isPathOnSD
import org.fossify.commons.extensions.isRecycleBinPath
import org.fossify.commons.extensions.isRestrictedSAFOnlyRoot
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
import org.fossify.commons.helpers.EXTERNAL_STORAGE_PROVIDER_AUTHORITY
import org.fossify.commons.helpers.MEDIUM_ALPHA
import org.fossify.commons.helpers.MyContextWrapper
import org.fossify.commons.helpers.NavigationIcon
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
        private const val AZU_CHECKED_PATH = "azu_checked_document_path"

        // azu27 第七輪（原則 2）：系統畫面不再用固定的請求碼（300～304、1000～1008），改成「要求的編號＋哪一種畫面」
        // （AzuAskCode），結果回來只認編號。「媒體管理權限」原本另外用一格共用回呼，也改成排隊（Codex 第 19 項）

        /*
         * azu27 第六輪（原則 1；Codex 第 1、3、14 項，Claude 必修 1）：授權框、系統確認框不再各用一格回呼。
         * 原本新的要求會把舊的換掉並通知它「沒成」，但舊的系統確認框其實還開著：使用者之後按「允許」系統照樣刪原檔，
         * App 卻已經把回收桶那份刪了。改成整個 App 一條隊伍（AzuSystemAsk），一次只送一個，結果照送出的畫面和種類對回去。
         */
        private val azuMain by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

        internal fun azuUseMainThreadForAsks(context: Context) {
            org.fossify.commons.helpers.AzuSystemAsk.post = { r -> azuMain.post(r) }
            // azu27 第七輪（原則 2）：等太久的要求要結束（定時檢查）；編號用存進設定檔的流水號
            org.fossify.commons.helpers.AzuSystemAsk.later = { delay, r -> azuMain.postDelayed(r, delay) }
            org.fossify.commons.helpers.AzuAskNumbers.install(context)
        }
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
        azuUseMainThreadForAsks(applicationContext)
        // azu27 第七輪：選資料夾的畫面開著時這個畫面被重建，回來的結果還要對得上當時問的是哪個路徑（授權照樣收下）
        savedInstanceState?.getString(AZU_CHECKED_PATH)?.let { if (checkedDocumentPath.isEmpty()) checkedDocumentPath = it }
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

    // azu27 第六輪（原則 1）：系統畫面（刪除確認、資料夾選擇）只在這個畫面在前面的時候打開。
    // 這樣送出去之後一定先被蓋住（onPause），結果（onActivityResult）一定在畫面回來（onResume）之前送到，
    // 畫面回來了還沒有結果就是結果丟了（AzuSystemAsk.ownerResumed）。
    // azu27 第七輪（原則 2；Claude 建議 3、小問題 6）：不在前面的時候不再「佔著隊伍等回來」，改成讓位（AzuSystemAsk.giveWay）：
    // 別的畫面的要求先走，這個畫面回到前面時從頭再輪一次。馬上要重建的畫面（recreate）也不准再送系統畫面
    private var azuResumed = false
    private var azuRecreating = false

    /** 這個畫面現在可以打開系統畫面嗎（在前面、沒有正要重建） */
    private fun azuCanShowSystemScreens(): Boolean = azuResumed && !azuRecreating && !isDestroyed && !isFinishing

    override fun recreate() {
        // 馬上要重建：這個畫面的要求不能再送出（送出去的結果會落在新的畫面上、對不回來）
        azuRecreating = true
        org.fossify.commons.helpers.AzuSystemAsk.ownerPaused(this)
        super.recreate()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (checkedDocumentPath.isNotEmpty()) outState.putString(AZU_CHECKED_PATH, checkedDocumentPath)
    }

    override fun onPause() {
        azuResumed = false
        org.fossify.commons.helpers.AzuSystemAsk.ownerPaused(this)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (useBinaryStorageUnits != baseConfig.useBinaryStorageUnits) {
            // azu27 第七輪（Claude 小問題 6）：先判斷要不要重建，再讓排隊中的系統畫面送出（原本先送出才重建）
            recreate()
            return
        }
        azuResumed = true
        if (!azuRecreating) org.fossify.commons.helpers.AzuSystemAsk.ownerResumed(this)
        if (useDynamicTheme) {
            setTheme(getThemeId(showTransparentTop = true))
            updateBackgroundColor(getProperBackgroundColor())
        }

        updateRecentsAppIcon()
        maybeLaunchAppUnlockActivity(requestCode = REQUEST_APP_UNLOCK)
    }

    override fun onDestroy() {
        super.onDestroy()
        // azu27 第六輪（原則 1、2）：這個畫面送出、還在等結果的系統確認收不到結果了（UNKNOWN：刪除類的兩份都留），
        // 排隊還沒送出的取消（NO）
        org.fossify.commons.helpers.AzuSystemAsk.ownerGone(this)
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
        if (org.fossify.commons.helpers.AzuAskCode.isOurs(requestCode)) {
            azuOnSystemResult(requestCode, resultCode, resultData)
        } else if (requestCode == SELECT_EXPORT_SETTINGS_FILE_INTENT && resultCode == RESULT_OK && resultData != null && resultData.data != null) {
            // 匯出設定只建立一個新的文字檔、不碰照片，不排進系統確認的隊伍（azu27 第七輪：原則 2 的範圍是會刪、改、搬照片或拿寫入授權的系統畫面）。
            // Codex 第 20 項：打不開輸出檔不能讓 App 當掉
            val outputStream = try {
                contentResolver.openOutputStream(resultData.data!!)
            } catch (e: Exception) {
                showErrorToast(e)
                return
            }
            exportSettingsTo(outputStream, configItemsToExport)
        }
    }

    /**
     * azu27 第七輪（原則 2；Codex 第 2、20 項）：系統畫面的結果只認編號。請求碼拆回「編號＋哪一種畫面」：
     * 編號對得上這個畫面送出、還在等結果的要求，才算它的結果；對不上（畫面重建後才送到、早就當成結果不明結束、
     * 上一個要求晚到的結果）不叫任何要求的回呼，只通知照編號記著那個請求的人（AzuSystemAsk.late）。
     *
     * azu27 第八輪（Codex 第 20、21、24 項）：對不上的結果**什麼都不動**——不收資料夾授權、不改設定。原本「使用者真的選了就照樣收下」，
     * 可是那時核對用的 checkedDocumentPath 可能已經是下一個要求的路徑，而且原本要接著做的事早就不會做了。
     * 連是哪一種系統畫面也要對。判斷在 AzuSystemAsk.onSystemResult（單元測試直接跑它）；收授權、改設定都在
     * [azuApplySystemResult]，只有對得上的要求才進得去。晚到的結果由 AzuSystemAsk.late 通知（使用者按了允許的話，App 會說操作中斷了）。
     */
    private fun azuOnSystemResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        val picked: Uri? = if (resultCode == RESULT_OK) resultData?.data else null
        org.fossify.commons.helpers.AzuSystemAsk.onSystemResult(this, requestCode, resultCode == RESULT_OK, picked != null) { ask, screen ->
            azuApplySystemResult(ask, screen, requestCode, resultCode, resultData, picked)
        }
    }

    /**
     * 這個畫面自己送出、還在等結果的要求 [ask] 的結果（只從 [azuOnSystemResult] 進來）：收授權、存設定、回覆。
     * 每一條路都會回覆，取授權出錯也算沒拿到、不會當掉。
     */
    private fun azuApplySystemResult(
        ask: org.fossify.commons.helpers.AzuSystemAsk.Ask,
        screen: org.fossify.commons.helpers.AzuAskCode.Screen,
        requestCode: Int,
        resultCode: Int,
        resultData: Intent?,
        picked: Uri?,
    ) {
        val id = ask.id
        val yes = org.fossify.commons.helpers.AzuSystemAsk.Answer.YES
        val no = org.fossify.commons.helpers.AzuSystemAsk.Answer.NO
        fun reply(answer: org.fossify.commons.helpers.AzuSystemAsk.Answer) {
            org.fossify.commons.helpers.AzuSystemAsk.result(this, id, answer, screen)
        }
        fun relaunch(intent: Intent) {
            // 選錯資料夾重開選擇畫面：同一個要求（同一個編號）繼續等；重開不了就算這次沒授權
            if (!org.fossify.commons.helpers.AzuSystemAsk.sending(ask)) return
            try {
                startActivityForResult(intent, requestCode)
            } catch (e: Exception) {
                showErrorToast(e)
                reply(no)
            }
        }
        fun take(uri: Uri): Boolean = try {
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            applicationContext.contentResolver.takePersistableUriPermission(uri, takeFlags)
            true
        } catch (e: Exception) {
            showErrorToast(e)
            false
        }
        val partition = try {
            checkedDocumentPath.substring(9, 18)
        } catch (e: Exception) {
            ""
        }
        val sdOtgPattern = Pattern.compile(SD_OTG_SHORT)
        fun properPartition(): Boolean = partition.isEmpty() || !sdOtgPattern.matcher(partition).matches() ||
            (sdOtgPattern.matcher(partition).matches() && resultData?.dataString?.contains(partition) == true)

        try {
            when (screen) {
                org.fossify.commons.helpers.AzuAskCode.Screen.CREATE_SDK30 -> {
                    if (picked == null) {
                        reply(no)
                    } else if (picked != buildDocumentUriSdk30(checkedDocumentPath)) {
                        toast(getString(R.string.wrong_folder_selected, checkedDocumentPath))
                        // 選錯資料夾這次就算沒授權
                        reply(no)
                    } else {
                        reply(if (take(picked)) yes else no)
                    }
                }

                org.fossify.commons.helpers.AzuAskCode.Screen.TREE_SDK30 -> {
                    if (picked == null) {
                        reply(no)
                    } else if (picked != createFirstParentTreeUri(checkedDocumentPath)) {
                        val level = getFirstParentLevel(checkedDocumentPath)
                        val firstParentPath = checkedDocumentPath.getFirstParentPath(this, level)
                        toast(getString(R.string.wrong_folder_selected, humanizePath(firstParentPath)))
                        // 選錯資料夾這次就算沒授權
                        reply(no)
                    } else {
                        reply(if (take(picked)) yes else no)
                    }
                }

                org.fossify.commons.helpers.AzuAskCode.Screen.ANDROID_DIR -> {
                    if (picked == null) {
                        reply(no)
                    } else if (isProperAndroidRoot(checkedDocumentPath, picked)) {
                        if (resultData?.dataString == baseConfig.OTGTreeUri || resultData?.dataString == baseConfig.sdTreeUri) {
                            val pathToSelect = createAndroidDataOrObbPath(checkedDocumentPath)
                            toast(getString(R.string.wrong_folder_selected, pathToSelect))
                            reply(no)
                        } else if (take(picked)) {
                            storeAndroidTreeUri(checkedDocumentPath, picked.toString())
                            reply(yes)
                        } else {
                            reply(no)
                        }
                    } else {
                        toast(getString(R.string.wrong_folder_selected, createAndroidDataOrObbPath(checkedDocumentPath)))
                        relaunch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                            if (isRPlus()) {
                                putExtra(DocumentsContract.EXTRA_INITIAL_URI, createAndroidDataOrObbUri(checkedDocumentPath))
                            }
                        })
                    }
                }

                org.fossify.commons.helpers.AzuAskCode.Screen.SD -> {
                    if (picked == null) {
                        reply(no)
                    } else if (isProperSDRootFolder(picked) && properPartition()) {
                        if (resultData?.dataString == baseConfig.OTGTreeUri) {
                            toast(R.string.sd_card_usb_same)
                            reply(no)
                        } else if (take(picked)) {
                            baseConfig.sdTreeUri = picked.toString()
                            reply(yes)
                        } else {
                            reply(no)
                        }
                    } else {
                        toast(R.string.wrong_root_selected)
                        relaunch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
                    }
                }

                org.fossify.commons.helpers.AzuAskCode.Screen.OTG -> {
                    if (picked == null) {
                        reply(no)
                    } else if (isProperOTGRootFolder(picked) && properPartition()) {
                        if (resultData?.dataString == baseConfig.sdTreeUri) {
                            toast(R.string.sd_card_usb_same)
                            reply(no)
                        } else if (take(picked)) {
                            baseConfig.OTGTreeUri = picked.toString()
                            baseConfig.OTGPartition = baseConfig.OTGTreeUri.removeSuffix("%3A").substringAfterLast('/').trimEnd('/')
                            updateOTGPathFromPartition()
                            reply(yes)
                        } else {
                            reply(no)
                        }
                    } else {
                        toast(R.string.wrong_root_selected_usb)
                        relaunch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
                    }
                }

                org.fossify.commons.helpers.AzuAskCode.Screen.DELETE,
                org.fossify.commons.helpers.AzuAskCode.Screen.TRASH,
                org.fossify.commons.helpers.AzuAskCode.Screen.WRITE,
                org.fossify.commons.helpers.AzuAskCode.Screen.RECOVERABLE -> reply(if (resultCode == RESULT_OK) yes else no)

                // 這個設定頁不回傳結果碼：回來了就讓呼叫端自己再查一次權限
                org.fossify.commons.helpers.AzuAskCode.Screen.MANAGE_MEDIA -> reply(yes)
            }
        } catch (e: Exception) {
            // 處理結果自己出錯（文件提供者丟例外…）：這次算沒拿到，要求一定要結束（Codex 第 20 項）
            showErrorToast(e)
            reply(no)
        }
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

    /*
     * azu27 第六輪（原則 1；Codex 第 1、3、14 項，Claude 必修 1）：要等系統確認的動作（授權框、建立文件、刪除確認、
     * 丟系統垃圾桶、寫入請求）一律排進同一條隊伍（AzuSystemAsk），一次只送一個，前一個有結果才送下一個。
     * 輪到時（主執行緒）再判斷一次要不要問（排在前面的同一個授權可能已經拿到了），而且只在這個畫面在前面時才打開。
     * 每一條路都會結束：拿到／按取消／跳不出來／畫面關掉（還沒送出＝沒做，已送出＝結果不明）。
     */
    private fun azuAsk(
        kind: org.fossify.commons.helpers.AzuSystemAsk.Kind,
        done: (org.fossify.commons.helpers.AzuSystemAsk.Answer) -> Unit,
        start: (org.fossify.commons.helpers.AzuSystemAsk.Ask) -> Unit,
    ) {
        org.fossify.commons.helpers.AzuSystemAsk.submit(this, kind, { ask ->
            when {
                isDestroyed || isFinishing ->
                    org.fossify.commons.helpers.AzuSystemAsk.finish(ask, org.fossify.commons.helpers.AzuSystemAsk.Answer.NO)
                // azu27 第七輪（原則 2；Claude 建議 3）：輪到了但這個畫面不在前面：讓位，別的畫面的要求先走；回到前面時從頭再輪一次
                !azuCanShowSystemScreens() -> org.fossify.commons.helpers.AzuSystemAsk.giveWay(ask)
                else -> start(ask)
            }
        }, done)
    }

    /**
     * 真的要打開系統畫面之前（主執行緒）最後確認一次：這個要求還有效、這個畫面還在前面。
     * 畫面不在前面（背景核對期間被切走、說明框按下去的同時被蓋住）：讓位，回到前面時整個要求從頭再來一次——
     * 送出前的核對會重做，不會拿切走之前的核對結果送出（azu27 第七輪 原則 3；Codex 第 4 項、Claude 建議 4）。
     */
    internal fun azuMaySend(ask: org.fossify.commons.helpers.AzuSystemAsk.Ask): Boolean {
        if (ask.isFinished) return false
        if (isDestroyed || isFinishing) {
            org.fossify.commons.helpers.AzuSystemAsk.finish(ask, org.fossify.commons.helpers.AzuSystemAsk.Answer.NO)
            return false
        }
        if (!azuCanShowSystemScreens()) {
            org.fossify.commons.helpers.AzuSystemAsk.giveWay(ask)
            return false
        }
        return true
    }

    private fun azuAskBool(
        kind: org.fossify.commons.helpers.AzuSystemAsk.Kind,
        callback: (success: Boolean) -> Unit,
        start: (org.fossify.commons.helpers.AzuSystemAsk.Ask) -> Unit,
    ) = azuAsk(kind, { callback(it == org.fossify.commons.helpers.AzuSystemAsk.Answer.YES) }, start)

    private fun azuEnd(ask: org.fossify.commons.helpers.AzuSystemAsk.Ask, yes: Boolean) =
        org.fossify.commons.helpers.AzuSystemAsk.finish(
            ask, if (yes) org.fossify.commons.helpers.AzuSystemAsk.Answer.YES else org.fossify.commons.helpers.AzuSystemAsk.Answer.NO
        )

    // synchronous return value determines only if we are showing the SAF dialog, callback result tells if the SD or OTG permission has been granted
    fun handleSAFDialog(path: String, callback: (success: Boolean) -> Unit): Boolean {
        hideKeyboard()
        return if (!isFossifyOrAzuPackage()) { // Azu 相簿
            callback(true)
            false
        } else if (azuNeedsSAFDialog(path) || azuNeedsOTGDialog(path)) {
            azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.SAF, callback) { ask ->
                when {
                    azuNeedsSAFDialog(path) -> azuShowSAFDialog(path, ask)
                    azuNeedsOTGDialog(path) -> azuShowOTGPermissionDialog(path, ask)
                    else -> azuEnd(ask, true) // 排在前面的已經拿到了
                }
            }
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
        } else if (azuNeedsSAFDialogSdk30(path)) {
            azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.SAF_SDK30, callback) { ask ->
                if (azuNeedsSAFDialogSdk30(path)) azuShowSAFDialogSdk30(path, ask, showRationale) else azuEnd(ask, true)
            }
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
        } else if (azuNeedsCreateDocumentDialogSdk30(path)) {
            azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.CREATE_DOCUMENT, callback) { ask ->
                if (azuNeedsCreateDocumentDialogSdk30(path)) azuShowCreateDocumentDialogSdk30(path, ask) else azuEnd(ask, true)
            }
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
        } else if (azuNeedsAndroidSAFDialog(path)) {
            // Android/data、obb 這類位置 App 拿不到授權，只能說明（原本回呼永遠等不到）。
            // azu27 第七輪（Claude 小問題 8）：說明框關掉才算這次沒授權、才輪下一個（原本一顯示就結束，後面的系統確認會疊上來）
            azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.SAF, callback) { ask ->
                if (azuNeedsAndroidSAFDialog(path)) azuShowAndroidSAFDialog(path, ask, openInSystemAppAllowed) else azuEnd(ask, true)
            }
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

        azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.SAF, callback) { ask ->
            if (baseConfig.OTGTreeUri.isNotEmpty()) azuEnd(ask, true) else azuShowOTGPermissionDialog("", ask)
        }
    }

    /** 送出系統確認畫面（主執行緒）；這個畫面不在前面就讓位（見 [azuMaySend]），送不出去就算沒做 */
    private fun azuSendIntentSender(
        ask: org.fossify.commons.helpers.AzuSystemAsk.Ask,
        screen: org.fossify.commons.helpers.AzuAskCode.Screen,
        build: () -> android.content.IntentSender,
    ) {
        if (!azuMaySend(ask)) return
        try {
            val sender = build()
            if (!org.fossify.commons.helpers.AzuSystemAsk.sending(ask)) return
            // azu27 第七輪（原則 2）：請求碼帶這個要求自己的編號，結果回來只認編號
            startIntentSenderForResult(sender, org.fossify.commons.helpers.AzuAskCode.make(ask.id, screen), null, 0, 0, 0)
        } catch (e: Exception) {
            showErrorToast(e)
            // 確認框跳不出來：系統沒看到這個要求，確定沒做
            azuEnd(ask, false)
        }
    }

    @SuppressLint("NewApi")
    fun deleteSDK30Uris(uris: List<Uri>, callback: (success: Boolean) -> Unit) {
        azuDeleteSDK30Uris(uris, null) { callback(it == org.fossify.commons.helpers.AzuSystemAsk.Answer.YES) }
    }

    /**
     * azu27 第六輪（原則 2、3）：送系統刪除確認，帶三種結果（[org.fossify.commons.helpers.AzuSystemAsk.Answer]）：
     * 按允許＝YES、按取消或送不出去＝NO、結果收不到（畫面被關掉、等太久）＝UNKNOWN——刪除類的呼叫端遇到 UNKNOWN
     * 不能當成「沒刪」去撤回（系統確認框可能還開著，使用者之後按允許照樣會刪）。
     * [beforeSend] 輪到這個要求、送出前最後一刻在背景再核對一次（例如回收桶那份跟原檔內容一樣），回傳真的要送的網址；
     * 一個都不剩就不送（NO）。
     */
    @SuppressLint("NewApi")
    fun azuDeleteSDK30Uris(
        uris: List<Uri>,
        beforeSend: (() -> List<Uri>)?,
        callback: (org.fossify.commons.helpers.AzuSystemAsk.Answer) -> Unit,
    ) {
        azuDeleteSDK30Request({ _ -> beforeSend?.invoke() ?: uris }) { answer, _, _ -> callback(answer) }
    }

    /**
     * azu27 第七輪（原則 1、2、3）：同 [azuDeleteSDK30Uris]，多帶這個系統請求的編號：
     * - [beforeSend] 的參數是編號（呼叫端可以先把「編號幾的系統請求管哪幾張」記下來，再讓它送出）；
     * - [callback] 帶結果、編號、有沒有真的送給系統過（結果不明又沒送出過 = 系統根本沒看到這個請求）。
     *
     * 核對（[beforeSend]）在背景做；核對完如果這個畫面已經不在前面，不留著舊的核對結果等回來：整個要求讓位，
     * 回到前面時從頭再來（[beforeSend] 重新核對一次才送；Codex 第 4 項、Claude 建議 4）。
     * azu27 第八輪（Codex 第 1 項）：核對的期間這個畫面離開過前面、核對完又已經回來的也一樣（只看「現在在不在前面」看不出來）：
     * 這一輪的核對結果不送，整個要求從頭再來（[org.fossify.commons.helpers.AzuSystemAsk.checkStillGood]）。
     * 核對完到使用者按下允許之間，原檔被別的程式換掉的話 App 沒辦法知道（系統畫面開著，App 碰不到）。
     */
    @SuppressLint("NewApi")
    fun azuDeleteSDK30Request(
        beforeSend: (requestId: Int) -> List<Uri>,
        callback: (answer: org.fossify.commons.helpers.AzuSystemAsk.Answer, requestId: Int, wasSent: Boolean) -> Unit,
    ) {
        hideKeyboard()
        if (!isRPlus()) {
            callback(org.fossify.commons.helpers.AzuSystemAsk.Answer.NO, 0, false)
            return
        }
        val delete = org.fossify.commons.helpers.AzuAskCode.Screen.DELETE
        // 這個要求輪到時才知道是哪一個（排隊中就被取消的沒有編號可報：它從來沒核對、沒送出）
        val mine = java.util.concurrent.atomic.AtomicReference<org.fossify.commons.helpers.AzuSystemAsk.Ask?>()
        azuAsk(org.fossify.commons.helpers.AzuSystemAsk.Kind.DELETE, { answer ->
            val ask = mine.get()
            callback(answer, ask?.id ?: 0, ask?.wasSent == true)
        }) { ask ->
            mine.set(ask)
            ensureBackgroundThread {
                val send = try {
                    beforeSend(ask.id)
                } catch (e: Exception) {
                    emptyList()
                }
                runOnUiThread {
                    if (send.isEmpty()) {
                        azuEnd(ask, false)
                    } else if (org.fossify.commons.helpers.AzuSystemAsk.checkStillGood(ask)) {
                        azuSendIntentSender(ask, delete) { MediaStore.createDeleteRequest(contentResolver, send).intentSender }
                    }
                    // 核對期間離開過前面：這一輪的清單不送，已經排回去從頭再來（beforeSend 會再叫一次）
                }
            }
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
            azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.TRASH, callback) { ask ->
                azuSendIntentSender(ask, org.fossify.commons.helpers.AzuAskCode.Screen.TRASH) {
                    MediaStore.createTrashRequest(contentResolver, uris, toTrash).intentSender
                }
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
            azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.WRITE, callback) { ask ->
                azuSendIntentSender(ask, org.fossify.commons.helpers.AzuAskCode.Screen.WRITE) {
                    MediaStore.createWriteRequest(contentResolver, uris).intentSender
                }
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
                val recoverableSecurityException =
                    securityException as? RecoverableSecurityException ?: throw securityException
                val intentSender = recoverableSecurityException.userAction.actionIntent.intentSender
                azuAskBool(org.fossify.commons.helpers.AzuSystemAsk.Kind.RECOVERABLE, callback) { ask ->
                    azuSendIntentSender(ask, org.fossify.commons.helpers.AzuAskCode.Screen.RECOVERABLE) { intentSender }
                }
            } else {
                callback(false)
            }
        }
    }

    /**
     * azu27 第七輪（Codex 第 19 項）：「媒體管理權限」設定頁也排隊、用自己的編號（原本直接打開，回呼放在整個 App 共用的一格，
     * 新的會蓋掉舊的）。回來了、打不開都會叫 [callback]（由它自己再查一次有沒有拿到權限）；
     * 這個畫面已經關掉的話不叫（[callback] 是接著做這個畫面的事，畫面沒了就沒有要接的）
     */
    @RequiresApi(Build.VERSION_CODES.S)
    fun launchMediaManagementIntent(callback: () -> Unit) {
        azuAsk(org.fossify.commons.helpers.AzuSystemAsk.Kind.MANAGE_MEDIA, { if (!isDestroyed && !isFinishing) callback() }) { ask ->
            if (!azuMaySend(ask)) return@azuAsk
            try {
                val intent = Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA).apply { data = "package:$packageName".toUri() }
                if (!org.fossify.commons.helpers.AzuSystemAsk.sending(ask)) return@azuAsk
                startActivityForResult(intent, org.fossify.commons.helpers.AzuAskCode.make(ask.id, org.fossify.commons.helpers.AzuAskCode.Screen.MANAGE_MEDIA))
            } catch (e: Exception) {
                showErrorToast(e)
                azuEnd(ask, false)
            }
        }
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
                                            // azu27 第九輪補修三：登記的是「原本的值」（original：隱藏資料夾裡非媒體那一筆的空值不算數，搬出來照系統算的）
                                            org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(
                                                newFile.absolutePath, takenBefore.original(oldFileDirItem.path), source = oldFileDirItem.path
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
