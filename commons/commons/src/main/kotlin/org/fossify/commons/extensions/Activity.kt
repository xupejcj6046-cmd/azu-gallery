package org.fossify.commons.extensions

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.Intent.EXTRA_STREAM
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.TransactionTooLargeException
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.biometric.BiometricPrompt
import androidx.biometric.auth.AuthPromptCallback
import androidx.biometric.auth.AuthPromptHost
import androidx.biometric.auth.Class2BiometricAuthPrompt
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fossify.commons.R
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.compose.extensions.DEVELOPER_PLAY_STORE_URL
import org.fossify.commons.databinding.DialogTitleBinding
import org.fossify.commons.dialogs.AppSideloadedDialog
import org.fossify.commons.dialogs.ConfirmationAdvancedDialog
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.CustomIntervalPickerDialog
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.dialogs.SecurityDialog
import org.fossify.commons.dialogs.WhatsNewDialog
import org.fossify.commons.dialogs.WritePermissionDialog
import org.fossify.commons.dialogs.WritePermissionDialog.WritePermissionDialogMode
import org.fossify.commons.helpers.EXTRA_SHOW_ADVANCED
import org.fossify.commons.helpers.IS_FROM_GALLERY
import org.fossify.commons.helpers.MINUTE_SECONDS
import org.fossify.commons.helpers.MyContentProvider.COL_LAST_UPDATED_TS
import org.fossify.commons.helpers.MyContentProvider.MY_CONTENT_URI
import org.fossify.commons.helpers.PERMISSION_CALL_PHONE
import org.fossify.commons.helpers.PERMISSION_READ_STORAGE
import org.fossify.commons.helpers.PROTECTION_FINGERPRINT
import org.fossify.commons.helpers.REAL_FILE_PATH
import org.fossify.commons.helpers.REQUEST_EDIT_IMAGE
import org.fossify.commons.helpers.REQUEST_SET_AS
import org.fossify.commons.helpers.SIDELOADING_FALSE
import org.fossify.commons.helpers.SIDELOADING_TRUE
import org.fossify.commons.helpers.SILENT
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isOnMainThread
import org.fossify.commons.helpers.isRPlus
import org.fossify.commons.helpers.isUpsideDownCakePlus
import org.fossify.commons.models.AlarmSound
import org.fossify.commons.models.Android30RenameFormat
import org.fossify.commons.models.FileDirItem
import org.fossify.commons.models.PhoneNumber
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.Release
import org.fossify.commons.views.MyTextView
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.TreeSet

fun Activity.appLaunched(appId: String) {
    baseConfig.internalStoragePath = getInternalStoragePath()
    updateSDCardPath()
    baseConfig.appId = appId
    if (baseConfig.appRunCount == 0) {
        baseConfig.wasOrangeIconChecked = true
        checkAppIconColor()
    } else if (!baseConfig.wasOrangeIconChecked) {
        baseConfig.wasOrangeIconChecked = true
        val primaryColor = resources.getColor(R.color.color_primary)
        if (baseConfig.appIconColor != primaryColor) {
            getAppIconColors().forEachIndexed { index, color ->
                toggleAppIconColor(appId, index, color, false)
            }

            val defaultClassName = "${baseConfig.appId.removeSuffix(".debug")}.activities.SplashActivity"
            packageManager.setComponentEnabledSetting(
                ComponentName(baseConfig.appId, defaultClassName),
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP
            )

            val orangeClassName = "${baseConfig.appId.removeSuffix(".debug")}.activities.SplashActivity.Green"
            packageManager.setComponentEnabledSetting(
                ComponentName(baseConfig.appId, orangeClassName),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )

            baseConfig.appIconColor = primaryColor
            baseConfig.lastIconColor = primaryColor
        }
    }

    baseConfig.appRunCount++
    showAutomaticSupportPromptIfEligible()
}

fun Activity.isAppInstalledOnSDCard(): Boolean = try {
    val appInfo = packageManager.getPackageInfo(packageName, 0).applicationInfo
    if (appInfo != null) {
        (appInfo.flags and ApplicationInfo.FLAG_EXTERNAL_STORAGE) == ApplicationInfo.FLAG_EXTERNAL_STORAGE
    } else {
        false
    }
} catch (e: Exception) {
    false
}

/**
 * azu27 第六輪（原則 1）：要不要問授權（只判斷，不顯示）和「輪到這個要求時顯示」分開：
 * 授權框、系統確認框一律排隊（見 AzuSystemAsk），輪到時再判斷一次（排在前面的同一個授權可能已經拿到了）。
 * 顯示的那一半一定讓要求結束：說明框按取消、系統畫面跳不出來都回報 NO，排在後面的才輪得到。
 */
fun BaseSimpleActivity.azuNeedsSAFDialog(path: String): Boolean =
    !isRPlus() && isPathOnSD(path) && !isSDCardSetAsDefaultStorage() && (baseConfig.sdTreeUri.isEmpty() || !hasProperStoredTreeUri(false))

fun BaseSimpleActivity.azuNeedsOTGDialog(path: String): Boolean =
    !isRPlus() && isPathOnOTG(path) && (baseConfig.OTGTreeUri.isEmpty() || !hasProperStoredTreeUri(true))

fun BaseSimpleActivity.azuNeedsSAFDialogSdk30(path: String): Boolean =
    isAccessibleWithSAFSdk30(path) && !hasProperStoredFirstParentUri(path)

fun BaseSimpleActivity.azuNeedsCreateDocumentDialogSdk30(path: String): Boolean = !hasProperStoredDocumentUriSdk30(path)

fun BaseSimpleActivity.azuNeedsAndroidSAFDialog(path: String): Boolean =
    isRestrictedSAFOnlyRoot(path) && (getAndroidTreeUri(path).isEmpty() || !hasProperStoredAndroidTreeUri(path))

/** 說明框按取消、系統畫面跳不出來：這次授權就算沒拿到（排隊中的下一個才輪得到） */
internal fun BaseSimpleActivity.azuPickerFailed(ask: org.fossify.commons.helpers.AzuSystemAsk.Ask) {
    org.fossify.commons.helpers.AzuSystemAsk.finish(ask, org.fossify.commons.helpers.AzuSystemAsk.Answer.NO)
}

/**
 * 打開系統的資料夾選擇畫面（第一次失敗改成不限檔案類型再試一次）；都跳不出來就回報沒拿到授權。
 * 排隊中的這個要求已經結束了（畫面關掉、等太久…）就不打開。
 * azu27 第七輪（原則 2；Codex 第 19 項）：請求碼帶這個要求自己的編號；真的要打開之前再確認一次這個畫面還在前面
 * （不在前面就讓位，回到前面時整個要求從頭再來，見 BaseSimpleActivity.azuMaySend）。
 */
private fun BaseSimpleActivity.azuStartPicker(
    ask: org.fossify.commons.helpers.AzuSystemAsk.Ask,
    intent: Intent,
    screen: org.fossify.commons.helpers.AzuAskCode.Screen,
    path: String,
) {
    if (!azuMaySend(ask)) return
    if (!org.fossify.commons.helpers.AzuSystemAsk.sending(ask)) return
    val requestCode = org.fossify.commons.helpers.AzuAskCode.make(ask.id, screen)
    try {
        startActivityForResult(intent, requestCode)
        if (path.isNotEmpty()) checkedDocumentPath = path
        return
    } catch (e: Exception) {
        intent.type = "*/*"
    }
    try {
        startActivityForResult(intent, requestCode)
        if (path.isNotEmpty()) checkedDocumentPath = path
    } catch (e: ActivityNotFoundException) {
        toast(R.string.system_service_disabled, Toast.LENGTH_LONG)
        azuPickerFailed(ask)
    } catch (e: Exception) {
        toast(R.string.unknown_error_occurred)
        azuPickerFailed(ask)
    }
}

/** 輪到時（主執行緒）：Android 8～10 記憶卡的資料夾授權 */
internal fun BaseSimpleActivity.azuShowSAFDialog(path: String, ask: org.fossify.commons.helpers.AzuSystemAsk.Ask) {
    // azu27 第八輪（Claude 小 3）：App 自己的說明框開著的期間，排在後面的系統要求不算等太久
    org.fossify.commons.helpers.AzuSystemAsk.askingUser(ask)
    WritePermissionDialog(this, WritePermissionDialogMode.SdCard, onCancel = { azuPickerFailed(ask) }) {
        azuStartPicker(
            ask, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply { putExtra(EXTRA_SHOW_ADVANCED, true) },
            org.fossify.commons.helpers.AzuAskCode.Screen.SD, path
        )
    }
}

/** 輪到時（主執行緒）：Android 11 以上的資料夾授權 */
@SuppressLint("InlinedApi")
internal fun BaseSimpleActivity.azuShowSAFDialogSdk30(path: String, ask: org.fossify.commons.helpers.AzuSystemAsk.Ask, showRationale: Boolean = true) {
    if (showRationale) {
        // azu27 第八輪（Claude 小 3）：App 自己的說明框開著的期間，排在後面的系統要求不算等太久
        org.fossify.commons.helpers.AzuSystemAsk.askingUser(ask)
        val level = getFirstParentLevel(path)
        WritePermissionDialog(this, WritePermissionDialogMode.OpenDocumentTreeSDK30(path.getFirstParentPath(this, level)), onCancel = { azuPickerFailed(ask) }) {
            openDocumentTreeSdk30(path, ask)
        }
    } else {
        openDocumentTreeSdk30(path, ask)
    }
}

@SuppressLint("NewApi")
private fun BaseSimpleActivity.openDocumentTreeSdk30(path: String, ask: org.fossify.commons.helpers.AzuSystemAsk.Ask) {
    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        putExtra(EXTRA_SHOW_ADVANCED, true)
        putExtra(DocumentsContract.EXTRA_INITIAL_URI, createFirstParentTreeUriUsingRootTree(path))
    }
    azuStartPicker(ask, intent, org.fossify.commons.helpers.AzuAskCode.Screen.TREE_SDK30, path)
}

/** 輪到時（主執行緒）：Android 11 以上在儲存空間根目錄建資料夾，要先「建立文件」 */
@SuppressLint("InlinedApi")
internal fun BaseSimpleActivity.azuShowCreateDocumentDialogSdk30(path: String, ask: org.fossify.commons.helpers.AzuSystemAsk.Ask) {
    // azu27 第八輪（Claude 小 3）：App 自己的說明框開著的期間，排在後面的系統要求不算等太久
    org.fossify.commons.helpers.AzuSystemAsk.askingUser(ask)
    WritePermissionDialog(this, WritePermissionDialogMode.CreateDocumentSDK30, onCancel = { azuPickerFailed(ask) }) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            type = DocumentsContract.Document.MIME_TYPE_DIR
            putExtra(EXTRA_SHOW_ADVANCED, true)
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(DocumentsContract.EXTRA_INITIAL_URI, buildDocumentUriSdk30(path.getParentPath()))
            putExtra(Intent.EXTRA_TITLE, path.getFilenameFromPath())
        }
        azuStartPicker(ask, intent, org.fossify.commons.helpers.AzuAskCode.Screen.CREATE_SDK30, path)
    }
}

/**
 * 輪到時（主執行緒）：Android/data、obb 這類 App 拿不到授權的位置，只能說明（可以順便打開系統的檔案管理）。
 * 這個說明不會有系統結果回來，一律算沒拿到授權（原本回呼一直等不到，會卡住後面排隊的要求）。
 * azu27 第七輪（Claude 小問題 8）：說明框關掉（確定、取消、返回鍵、點外面）才結束這個要求。原本一顯示就結束：
 * 說明框還開著，後面排隊的系統確認就疊上來。按「打開系統的檔案管理」、而且真的打開了的，記成已送出（跟送出系統畫面一樣）：
 * 使用者從檔案管理回來才結束（結果不明，照樣算沒拿到授權），中間不會有別的系統確認跳出來。打不開的照說明框關掉處理。
 * azu27 第八輪（Codex 第 23 項）：先確認這個要求還在進行中、記成已送出，才打開檔案管理（AzuSystemAsk.sendThenOpen）。
 * 原本先打開才問要求還算不算數：說明框放到逾時之後再按，照樣會打開，跟下一個要求的系統畫面疊在一起。
 */
internal fun BaseSimpleActivity.azuShowAndroidSAFDialog(path: String, ask: org.fossify.commons.helpers.AzuSystemAsk.Ask, openInSystemAppAllowed: Boolean = false) {
    var opened = false
    val closed = { if (!opened) azuPickerFailed(ask) }
    // azu27 第八輪（Claude 小 3）：App 自己的說明框開著的期間，排在後面的系統要求不算等太久
    org.fossify.commons.helpers.AzuSystemAsk.askingUser(ask)
    if (!openInSystemAppAllowed) {
        ConfirmationDialog(
            this,
            "",
            R.string.confirm_storage_access_restricted_text,
            positive = android.R.string.ok,
            negative = 0
        ) {}.onDismiss(closed)
    } else {
        ConfirmationAdvancedDialog(
            this,
            "",
            R.string.confirm_storage_access_restricted_text,
            R.string.confirm_storage_access_restricted_text_open_system,
            R.string.cancel
        ) { success ->
            if (success) {
                // 這個要求還在進行中、畫面還在前面，才打開；已經結束了（等太久…）就不打開
                val launched = azuMaySend(ask) && org.fossify.commons.helpers.AzuSystemAsk.sendThenOpen(ask) {
                    launchSystemFileManager(createAndroidDataOrObbUri(path))
                }
                if (launched) opened = true
            }
        }.onDismiss(closed)
    }
}

/**
 * Launch system file manager by testing different possible intents depending on the device
 * Each intent is tested in a OR condition which allows to stop at the first successful one
 * Azu 相簿（azu27 第七輪）：回傳有沒有打開（原本不回傳）
 */
fun BaseSimpleActivity.launchSystemFileManager(uri: Uri): Boolean {
    if (
        startIntentForUriAction(
            uri,
            "android.intent.action.VIEW",
            ComponentName("com.google.android.documentsui", "com.android.documentsui.files.FilesActivity")
        ) ||
        startIntentForUriAction(
            uri,
            "android.intent.action.VIEW",
            ComponentName("com.android.documentsui", "com.android.documentsui.files.FilesActivity")
        ) ||
        startIntentForUriAction(
            uri,
            "android.intent.action.VIEW",
            ComponentName("com.android.documentsui", "com.android.documentsui.FilesActivity")
        ) ||
        startIntentForUriAction(uri, "android.intent.action.VIEW", null) ||
        startIntentForUriAction(uri, "android.provider.action.BROWSE", null) ||
        startIntentForUriAction(uri, "android.provider.action.BROWSE_DOCUMENT_ROOT", null)
    ) {
        return true
    } else {
        toast(R.string.confirm_storage_access_restricted_text_not_found)
        return false
    }
}

/**
 * Start the intent
 * @param uri URI to pass to the intent
 * @param action Action of the intent
 * @param componentName Optional ComponentName
 * @return true if the intent was successful
 */
fun BaseSimpleActivity.startIntentForUriAction(
    uri: Uri,
    action: String,
    componentName: ComponentName?
): Boolean {
    val intent = Intent(action, uri)
    if (componentName != null) {
        intent.setComponent(componentName)
    }
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return try {
        startActivity(intent)
        true
    } catch (e: java.lang.Exception) {
        e.printStackTrace()
        false
    }
}

/** 輪到時（主執行緒）：Android 8～10 隨身碟（OTG）的資料夾授權 */
internal fun BaseSimpleActivity.azuShowOTGPermissionDialog(path: String, ask: org.fossify.commons.helpers.AzuSystemAsk.Ask) {
    // azu27 第八輪（Claude 小 3）：App 自己的說明框開著的期間，排在後面的系統要求不算等太久
    org.fossify.commons.helpers.AzuSystemAsk.askingUser(ask)
    WritePermissionDialog(this, WritePermissionDialogMode.Otg, onCancel = { azuPickerFailed(ask) }) {
        azuStartPicker(ask, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), org.fossify.commons.helpers.AzuAskCode.Screen.OTG, path)
    }
}

fun Activity.launchPurchaseThankYouIntent() {
    hideKeyboard()
    launchViewIntent(getString(R.string.thank_you_url))
}

fun Activity.launchMoreAppsFromUsIntent() {
    launchViewIntent(DEVELOPER_PLAY_STORE_URL)
}

fun Activity.launchViewIntent(id: Int) = launchViewIntent(getString(id))

fun Activity.launchViewIntent(url: String) {
    hideKeyboard()
    ensureBackgroundThread {
        Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                startActivity(this)
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_browser_found)
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }
}

fun Activity.launchAppRatingPage() {
    hideKeyboard()
    try {
        launchViewIntent("market://details?id=${packageName.removeSuffix(".debug")}")
    } catch (ignored: ActivityNotFoundException) {
        launchViewIntent(getStoreUrl())
    }
}

fun Activity.sharePathIntent(path: String, applicationId: String) {
    ensureBackgroundThread {
        val newUri = getFinalUriFromPath(path, applicationId) ?: return@ensureBackgroundThread
        Intent().apply {
            action = Intent.ACTION_SEND
            putExtra(EXTRA_STREAM, newUri)
            type = getUriMimeType(path, newUri).normalizeMimeTypeForSharing()
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            grantUriPermission("android", newUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)

            try {
                startActivity(Intent.createChooser(this, getString(R.string.share_via)))
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_app_found)
            } catch (e: RuntimeException) {
                if (e.cause is TransactionTooLargeException) {
                    toast(R.string.maximum_share_reached)
                } else {
                    showErrorToast(e)
                }
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }
}

fun Activity.sharePathsIntent(paths: List<String>, applicationId: String) {
    ensureBackgroundThread {
        if (paths.size == 1) {
            sharePathIntent(paths.first(), applicationId)
        } else {
            val uriPaths = ArrayList<String>()
            val newUris = paths.map {
                val uri = getFinalUriFromPath(it, applicationId) ?: return@ensureBackgroundThread
                uriPaths.add(uri.path!!)
                uri
            } as ArrayList<Uri>

            var mimeType = uriPaths.getMimeType()
            if (mimeType.isEmpty() || mimeType == "*/*") {
                mimeType = paths.getMimeType()
            }
            mimeType = mimeType.normalizeMimeTypeForSharing()

            Intent().apply {
                action = Intent.ACTION_SEND_MULTIPLE
                type = mimeType
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putParcelableArrayListExtra(EXTRA_STREAM, newUris)

                try {
                    startActivity(Intent.createChooser(this, getString(R.string.share_via)))
                } catch (e: ActivityNotFoundException) {
                    toast(R.string.no_app_found)
                } catch (e: RuntimeException) {
                    if (e.cause is TransactionTooLargeException) {
                        toast(R.string.maximum_share_reached)
                    } else {
                        showErrorToast(e)
                    }
                } catch (e: Exception) {
                    showErrorToast(e)
                }
            }
        }
    }
}

fun Activity.setAsIntent(path: String, applicationId: String) {
    ensureBackgroundThread {
        val newUri = getFinalUriFromPath(path, applicationId) ?: return@ensureBackgroundThread
        Intent().apply {
            action = Intent.ACTION_ATTACH_DATA
            setDataAndType(newUri, getUriMimeType(path, newUri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // 阿梓相簿（Codex 審查 12/25 第 1 項）：一定經過選擇器、可能交給別的 App，所以不放內部代號；
            // 上鎖資料夾的照片設為桌布時，相簿的「設為桌布」畫面會再問一次密碼
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val chooser = Intent.createChooser(this, getString(R.string.set_as))

            try {
                startActivityForResult(chooser, REQUEST_SET_AS)
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_app_found)
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }
}

fun Activity.shareTextIntent(text: String) {
    ensureBackgroundThread {
        Intent().apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            try {
                startActivity(Intent.createChooser(this, getString(R.string.share_via)))
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_app_found)
            } catch (e: RuntimeException) {
                if (e.cause is TransactionTooLargeException) {
                    toast(R.string.maximum_share_reached)
                } else {
                    showErrorToast(e)
                }
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }
}

fun Activity.openEditorIntent(path: String, forceChooser: Boolean, applicationId: String, azuPreferOwnEditor: Boolean = false) {
    ensureBackgroundThread {
        val newUri = getFinalUriFromPath(path, applicationId) ?: return@ensureBackgroundThread
        Intent().apply {
            action = Intent.ACTION_EDIT
            setDataAndType(newUri, getUriMimeType(path, newUri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!isRPlus() || (isRPlus() && (hasProperStoredDocumentUriSdk30(path) || Environment.isExternalStorageManager()))) {
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }

            val parent = path.getParentPath()
            val newFilename = "${path.getFilenameFromPath().substringBeforeLast('.')}_1"
            val extension = path.getFilenameExtension()
            val newFilePath = File(parent, "$newFilename.$extension")

            val outputUri = if (isPathOnOTG(path)) newUri else getFinalUriFromPath("$newFilePath", applicationId)
            if (!isRPlus()) {
                val resInfoList = packageManager.queryIntentActivities(this, PackageManager.MATCH_DEFAULT_ONLY)
                for (resolveInfo in resInfoList) {
                    val packageName = resolveInfo.activityInfo.packageName
                    grantUriPermission(packageName, outputUri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }

            if (!isRPlus()) {
                putExtra(MediaStore.EXTRA_OUTPUT, outputUri)
            }

            putExtra(REAL_FILE_PATH, path)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            // Azu 相簿：「編輯」直接開自己的編輯器（「用其他 App 編輯」才跳選擇器）
            val ownEditorResolves = azuPreferOwnEditor && !forceChooser &&
                Intent(this).setPackage(packageName).resolveActivity(packageManager) != null
            if (org.fossify.commons.helpers.AzuEditorTarget.useOwnEditor(forceChooser, azuPreferOwnEditor, ownEditorResolves)) {
                setPackage(packageName)
            }
            // 阿梓相簿：確定是自己的編輯器接才放內部代號（自己的編輯器才認 REAL_FILE_PATH，見 AzuInternalPass）
            this@openEditorIntent.azuStampInternal(this, path, viaChooser = forceChooser)

            try {
                val chooser = Intent.createChooser(this, getString(R.string.edit_with))
                startActivityForResult(if (forceChooser) chooser else this, REQUEST_EDIT_IMAGE)
            } catch (e: ActivityNotFoundException) {
                toast(R.string.no_app_found)
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }
}

fun Activity.openPathIntent(
    path: String,
    forceChooser: Boolean,
    applicationId: String,
    forceMimeType: String = "",
    extras: HashMap<String, Boolean> = HashMap()
) {
    ensureBackgroundThread {
        val newUri = getFinalUriFromPath(path, applicationId) ?: return@ensureBackgroundThread
        val mimeType = forceMimeType.ifEmpty { getUriMimeType(path, newUri) }
        Intent().apply {
            action = Intent.ACTION_VIEW
            setDataAndType(newUri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

            if (isGalleryAppId(applicationId)) { // Azu 相簿
                putExtra(IS_FROM_GALLERY, true)
            }

            for ((key, value) in extras) {
                putExtra(key, value)
            }

            putExtra(REAL_FILE_PATH, path)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // 阿梓相簿：確定是自己的看圖頁接才放內部代號（自己的看圖頁才認 skip_authentication、REAL_FILE_PATH）
            this@openPathIntent.azuStampInternal(this, path, viaChooser = forceChooser)
            try {
                val chooser = Intent.createChooser(this, getString(R.string.open_with))
                startActivity(if (forceChooser) chooser else this)
            } catch (e: ActivityNotFoundException) {
                if (!tryGenericMimeType(this, mimeType, newUri)) {
                    toast(R.string.no_app_found)
                }
            } catch (e: Exception) {
                showErrorToast(e)
            }
        }
    }
}

fun Activity.launchViewContactIntent(uri: Uri) {
    Intent().apply {
        action = ContactsContract.QuickContact.ACTION_QUICK_CONTACT
        data = uri
        launchActivityIntent(this)
    }
}

fun BaseSimpleActivity.launchCallIntent(recipient: String, handle: PhoneAccountHandle? = null) {
    handlePermission(PERMISSION_CALL_PHONE) {
        val action = if (it) Intent.ACTION_CALL else Intent.ACTION_DIAL
        Intent(action).apply {
            data = Uri.fromParts("tel", recipient, null)

            if (handle != null) {
                putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
            }

            if (isDefaultDialer()) {
                val packageName = if (baseConfig.appId.contains(".debug", true)) "org.fossify.phone.debug" else "org.fossify.phone"
                val className = "org.fossify.phone.activities.DialerActivity"
                setClassName(packageName, className)
            }

            launchActivityIntent(this)
        }
    }
}

fun Activity.launchSendSMSIntent(recipient: String) {
    Intent(Intent.ACTION_SENDTO).apply {
        data = Uri.fromParts("smsto", recipient, null)
        launchActivityIntent(this)
    }
}

fun Activity.showLocationOnMap(coordinates: String) {
    val uriBegin = "geo:${coordinates.replace(" ", "")}"
    val encodedQuery = Uri.encode(coordinates)
    val uriString = "$uriBegin?q=$encodedQuery&z=16"
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString))
    launchActivityIntent(intent)
}

fun Activity.getFinalUriFromPath(path: String, applicationId: String): Uri? {
    val uri = try {
        ensurePublicUri(path, applicationId)
    } catch (e: Exception) {
        showErrorToast(e)
        return null
    }

    if (uri == null) {
        toast(R.string.unknown_error_occurred)
        return null
    }

    return uri
}

fun Activity.tryGenericMimeType(intent: Intent, mimeType: String, uri: Uri): Boolean {
    var genericMimeType = mimeType.getGenericMimeType()
    if (genericMimeType.isEmpty()) {
        genericMimeType = "*/*"
    }

    intent.setDataAndType(uri, genericMimeType)

    return try {
        startActivity(intent)
        true
    } catch (e: Exception) {
        false
    }
}

fun BaseSimpleActivity.checkWhatsNew(releases: List<Release>, currVersion: Int) {
    if (baseConfig.lastVersion == 0) {
        baseConfig.lastVersion = currVersion
        return
    }

    val newReleases = arrayListOf<Release>()
    releases.filterTo(newReleases) { it.id > baseConfig.lastVersion }

    if (newReleases.isNotEmpty()) {
        WhatsNewDialog(this, newReleases)
    }

    baseConfig.lastVersion = currVersion
}

fun BaseSimpleActivity.deleteFolders(folders: List<FileDirItem>, deleteMediaOnly: Boolean = true, callback: ((wasSuccess: Boolean) -> Unit)? = null) {
    ensureBackgroundThread {
        deleteFoldersBg(folders, deleteMediaOnly, callback)
    }
}

fun BaseSimpleActivity.deleteFoldersBg(folders: List<FileDirItem>, deleteMediaOnly: Boolean = true, callback: ((wasSuccess: Boolean) -> Unit)? = null) {
    var wasSuccess = false
    var needPermissionForPath = ""
    for (folder in folders) {
        if (needsStupidWritePermissions(folder.path) && baseConfig.sdTreeUri.isEmpty()) {
            needPermissionForPath = folder.path
            break
        }
    }

    handleSAFDialog(needPermissionForPath) {
        if (!it) {
            return@handleSAFDialog
        }

        folders.forEachIndexed { index, folder ->
            deleteFolderBg(folder, deleteMediaOnly) {
                if (it)
                    wasSuccess = true

                if (index == folders.size - 1) {
                    runOnUiThread {
                        callback?.invoke(wasSuccess)
                    }
                }
            }
        }
    }
}

fun BaseSimpleActivity.deleteFolder(folder: FileDirItem, deleteMediaOnly: Boolean = true, callback: ((wasSuccess: Boolean) -> Unit)? = null) {
    ensureBackgroundThread {
        deleteFolderBg(folder, deleteMediaOnly, callback)
    }
}

fun BaseSimpleActivity.deleteFolderBg(fileDirItem: FileDirItem, deleteMediaOnly: Boolean = true, callback: ((wasSuccess: Boolean) -> Unit)? = null) {
    val folder = File(fileDirItem.path)
    if (folder.exists()) {
        val filesArr = folder.listFiles()
        if (filesArr == null) {
            runOnUiThread {
                callback?.invoke(true)
            }
            return
        }

        val files = filesArr.toMutableList().filter { !deleteMediaOnly || it.isMediaFile() }
        for (file in files) {
            deleteFileBg(file.toFileDirItem(applicationContext), allowDeleteFolder = false, isDeletingMultipleFiles = false) { }
        }

        if (folder.listFiles()?.isEmpty() == true) {
            deleteFileBg(fileDirItem, allowDeleteFolder = true, isDeletingMultipleFiles = false) { }
        }
    }
    runOnUiThread {
        callback?.invoke(true)
    }
}

fun BaseSimpleActivity.deleteFile(file: FileDirItem, allowDeleteFolder: Boolean = false, callback: ((wasSuccess: Boolean) -> Unit)? = null) {
    deleteFiles(arrayListOf(file), allowDeleteFolder, callback = callback)
}

/**
 * azu27 第六輪（原則 2、3）：[watch] 給要分清楚每一張狀況的呼叫端（丟回收桶）：刪之前最後一刻的核對、
 * 「已經送系統確認但結果收不到」的那幾張（見 [org.fossify.commons.helpers.AzuDeleteWatch]）。
 * [callback] 的 true 只代表每一張都確定刪掉了。
 */
fun BaseSimpleActivity.deleteFiles(
    files: List<FileDirItem>,
    allowDeleteFolder: Boolean = false,
    watch: org.fossify.commons.helpers.AzuDeleteWatch? = null,
    callback: ((wasSuccess: Boolean) -> Unit)? = null,
) {
    ensureBackgroundThread {
        deleteFilesBg(files, allowDeleteFolder, watch, callback)
    }
}

fun BaseSimpleActivity.deleteFilesBg(
    files: List<FileDirItem>,
    allowDeleteFolder: Boolean = false,
    watch: org.fossify.commons.helpers.AzuDeleteWatch? = null,
    callback: ((wasSuccess: Boolean) -> Unit)? = null,
) {
    if (files.isEmpty()) {
        runOnUiThread {
            callback?.invoke(true)
        }
        return
    }

    val firstFile = files.first()
    val firstFilePath = firstFile.path
    handleSAFDialog(firstFilePath) {
        if (!it) {
            // azu27 第五輪（Codex 第 18 項）：授權框按取消也要回報（沒刪），等結果的地方才不會一直等
            runOnUiThread { callback?.invoke(false) }
            return@handleSAFDialog
        }

        checkManageMediaOrHandleSAFDialogSdk30(firstFilePath) {
            if (!it) {
                runOnUiThread { callback?.invoke(false) }
                return@checkManageMediaOrHandleSAFDialogSdk30
            }

            val recycleBinPath = firstFile.isRecycleBinPath(this)
            if (canManageMedia() && !recycleBinPath && !firstFilePath.doesThisOrParentHaveNoMedia(HashMap(), null)) {
                azuDeleteSDK30Paths(files, watch) { answer, allSent ->
                    runOnUiThread {
                        callback?.invoke(answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.YES && allSent)
                    }
                }
            } else {
                // azu27 第七輪（Codex 第 24 項）：授權框真的跳出來過的話，這裡是主執行緒；刪之前的核對要整份讀檔算雜湊，一律回背景做
                ensureBackgroundThread { deleteFilesCasual(files, allowDeleteFolder, callback, watch) }
            }
        }
    }
}

/**
 * azu27 第六輪（原則 2、3）：用系統刪除確認刪這幾張。有 [watch] 時，輪到這個要求、送出前一刻才逐張核對、查網址
 * （只用媒體庫裡路徑完全對得上的那一筆），結果收不到（UNKNOWN）的那幾張記進 [org.fossify.commons.helpers.AzuDeleteWatch.unknown]。
 * azu27 第七輪（原則 1、2；Claude 小問題 7）：
 * - 核對過的那幾張先交給 [watch]（帶這個系統請求的編號，讓呼叫端照編號記下來），它說可以的才送；
 * - 結果回來時告訴 [watch] 這個請求是不是確定結束了；
 * - [callback] 的第二個值：是不是每一張都送出了。有跳過的（媒體庫查不到、核對不過、記不下來）就不能算全部成功。
 */
private fun BaseSimpleActivity.azuDeleteSDK30Paths(
    files: List<FileDirItem>,
    watch: org.fossify.commons.helpers.AzuDeleteWatch?,
    callback: (answer: org.fossify.commons.helpers.AzuSystemAsk.Answer, allSent: Boolean) -> Unit,
) {
    if (watch == null) {
        deleteSDK30Uris(getFileUrisFromFileDirItems(files)) { success ->
            callback(if (success) org.fossify.commons.helpers.AzuSystemAsk.Answer.YES else org.fossify.commons.helpers.AzuSystemAsk.Answer.NO, true)
        }
        return
    }
    val sent = java.util.Collections.synchronizedList(ArrayList<String>())
    azuDeleteSDK30Request(beforeSend = { requestId ->
        // 輪到（或讓位後重新輪到）才做：每一次都從頭查、從頭核對，不用上一次的結果
        sent.clear()
        // azu27 第八輪（Claude 小 4）：上一輪記的「跳過」也不留——上一輪沒過、這一輪過了也送出去的那一張，
        // 原本還留在 skipped 裡，之後要補刪時會被略過、整批顯示成失敗
        watch.retrying(files.map { it.path })
        // azu27 第七輪（原則 3；Codex 第 4 項）：只認媒體庫裡路徑完全一樣、只有一筆的；逐張核對；
        // 整批核對完、送出前每一張再很快看一眼（一批很多大檔時，第一張核對完到這裡可能隔了好幾分鐘），見 AzuDeletePlan
        val plan = org.fossify.commons.helpers.AzuDeletePlan.plan(
            files.map { it.path },
            pathOf = { it },
            ids = { paths -> queryExactMediaStoreIds(this, paths) },
            verify = {
                // 核對可能要算很久的雜湊：每一張都回報一次「還在做事」，不被當成卡住，排在後面的也先不算逾時
                org.fossify.commons.helpers.AzuSystemAsk.beat()
                watch.passes(it)
            },
            glance = { watch.glances(it) },
        )
        val ids = plan.toMap()
        val allowed = watch.requesting(requestId, plan.map { it.first })
        val uris = ArrayList<android.net.Uri>()
        allowed.forEach { path ->
            val id = ids[path] ?: return@forEach
            uris.add(android.content.ContentUris.withAppendedId(getFileUri(path), id))
            sent.add(path)
        }
        uris
    }) { answer, requestId, wasSent ->
        val unknown = answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.UNKNOWN
        // 「結果不明」只算真的送給系統的：等太久、畫面被關掉但從來沒送出去的，系統沒看過這個要求，確定沒刪
        // （不然這幾張會被當成「系統可能還會刪」一直留著兩份）
        if (unknown && wasSent) watch.markUnknown(ArrayList(sent))
        if (answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.YES) watch.markAllowed(ArrayList(sent))
        // 系統回了允許或取消、或根本沒送出去：這個系統請求確定結束了。送出去卻收不到結果的不算結束
        if (requestId != 0) watch.requestDone(requestId, !unknown || !wasSent)
        callback(answer, sent.size == files.size)
    }
}

/**
 * azu27 第五輪（Codex 第 18 項）：每一張的結果只算一次（同一張回呼兩次不重算），全部回來了才結算；
 * 原本看「最後一張」回來就結算（前面的可能還沒回來），而且只要有一張刪掉就回報成功。
 * 現在回報 true 只代表每一張都刪掉了；呼叫的地方要知道哪幾張刪掉了，請逐張看檔案還在不在。
 * azu27 第六輪：核對不過（[watch] 的 skipped）、已經送過系統確認但結果不明的，不再送第二次系統刪除。
 */
private fun BaseSimpleActivity.deleteFilesCasual(
    files: List<FileDirItem>,
    allowDeleteFolder: Boolean = false,
    callback: ((wasSuccess: Boolean) -> Unit)? = null,
    watch: org.fossify.commons.helpers.AzuDeleteWatch? = null,
) {
    val done = org.fossify.commons.helpers.AzuBatchDone(files) { failed ->
        val retry = if (watch == null) failed else failed.filter { it.path !in watch.skipped && it.path !in watch.unknown }
        if (isRPlus() && retry.isNotEmpty()) {
            azuDeleteSDK30Paths(retry, watch) { answer, allSent ->
                runOnUiThread {
                    callback?.invoke(answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.YES && allSent && retry.size == failed.size)
                }
            }
        } else {
            runOnUiThread {
                callback?.invoke(failed.isEmpty())
            }
        }
    }
    files.forEachIndexed { index, file ->
        deleteFileBg(file, allowDeleteFolder, true, watch) { done.report(index, file, it) }
    }
}

fun BaseSimpleActivity.deleteFile(
    fileDirItem: FileDirItem,
    allowDeleteFolder: Boolean = false,
    isDeletingMultipleFiles: Boolean,
    callback: ((wasSuccess: Boolean) -> Unit)? = null
) {
    ensureBackgroundThread {
        deleteFileBg(fileDirItem, allowDeleteFolder, isDeletingMultipleFiles, callback = callback)
    }
}

/** 有核對（watch）的刪除：這個檔要不要跳過「先核對、直接刪」那一步（見 [deleteFileBg]）。單元測試直接測這個 */
fun azuSkipDirectDelete(isRPlus: Boolean, onOtg: Boolean, exists: Boolean, canWrite: Boolean): Boolean =
    isRPlus && !onOtg && exists && !canWrite

fun BaseSimpleActivity.deleteFileBg(
    fileDirItem: FileDirItem,
    allowDeleteFolder: Boolean = false,
    isDeletingMultipleFiles: Boolean,
    watch: org.fossify.commons.helpers.AzuDeleteWatch? = null,
    callback: ((wasSuccess: Boolean) -> Unit)? = null,
) {
    val path = fileDirItem.path
    // azu27 第六輪（原則 3）：刪之前最後一刻核對（例如回收桶那份跟原檔一樣、原檔沒被換掉），不過就不刪。
    // azu27 第七輪（原則 3；Codex 第 3 項）：每一個真的刪的動作都包在 guarded 裡——核對通過就馬上刪，
    // 中間不會被「這次刪除作廢」（等授權等太久，見 AzuDeleteWatch.close）插進來；作廢之後不管哪一條路回來都不刪
    fun guarded(delete: () -> Boolean): Boolean = org.fossify.commons.helpers.AzuDeleteWatch.guarded(watch, path, delete)
    if (isRestrictedSAFOnlyRoot(path)) {
        callback?.invoke(guarded {
            var deleted = false
            deleteAndroidSAFDirectory(path, allowDeleteFolder) { deleted = it }
            deleted
        })
    } else {
        val file = File(path)
        if (!isRPlus() && file.absolutePath.startsWith(internalStoragePath) && !file.canWrite()) {
            callback?.invoke(false)
            return
        }
        val onOtg = isPathOnOTG(path)
        // azu27 第七輪（原則 7；Claude 建議 5）：Android 11 以上、這個 App 寫不了的檔（不是自己建的、也沒有「所有檔案」權限），
        // 直接刪一定失敗，最後還是要送系統確認——那裡送出前會核對一次。這裡就不白白先核對一次（大檔每核對一次要整份讀過），
        // 也不試著直接刪（沒核對就不刪），直接往下走到要授權、要系統確認的那幾條路（每一條刪之前都會核對）。
        // 呼叫端剛剛已經核對過、試過直接刪的（搬移，見 AzuDeleteWatch.directTried）也一樣跳過。
        val skipDirect = watch != null && (watch.directTried || azuSkipDirectDelete(isRPlus(), onOtg, file.exists(), file.canWrite()))

        var fileDeleted = false
        // 隨身碟本來就不直接刪：核對留到授權回來之後、真的刪之前（原本這裡先核對一次、後面再核對一次）
        if (!skipDirect && !onOtg) {
            if (!file.exists() && file.length() == 0L) {
                // 已經不在了：沒有東西要刪
                fileDeleted = true
            } else if (watch == null) {
                fileDeleted = file.delete()
            } else {
                // 核對通過就馬上直接刪。null = 核對不過（或這次刪除已經作廢）：整個不刪
                val removed = watch.deleteIfPasses<Boolean?>(path, null) { file.delete() }
                if (removed == null) {
                    callback?.invoke(false)
                    return
                }
                if (removed) {
                    fileDeleted = true
                    // 自己刪成功的記下來：呼叫端看不到原檔的時候（沒有完整讀取權）拿來當「原檔不在了」的證據
                    watch.markDeleted(path)
                }
            }
        }
        if (fileDeleted) {
            deleteFromMediaStore(path) { needsRescan ->
                if (needsRescan) {
                    rescanAndDeletePath(path) {
                        runOnUiThread {
                            callback?.invoke(true)
                        }
                    }
                } else {
                    runOnUiThread {
                        callback?.invoke(true)
                    }
                }
            }
        } else {
            // 有核對的刪除（丟回收桶、搬移刪來源）只刪檔案，不走整個資料夾連裡面一起刪的這條路
            if (watch == null && getIsPathDirectory(file.absolutePath) && allowDeleteFolder) {
                fileDeleted = deleteRecursively(file, this)
            }

            if (!fileDeleted) {
                // azu27 第五輪（Codex 第 11、18 項）：每一條路都要回報結果（授權框按取消＝沒刪），等結果的地方才不會一直等
                // azu27 第六輪：授權框之後（可能過了很久、在主執行緒）回到背景再核對一次才刪
                if (needsStupidWritePermissions(path)) {
                    handleSAFDialog(path) {
                        if (it) {
                            ensureBackgroundThread {
                                callback?.invoke(guarded {
                                    var deleted = false
                                    trySAFFileDelete(fileDirItem, allowDeleteFolder) { ok -> deleted = ok }
                                    deleted
                                })
                            }
                        } else {
                            callback?.invoke(false)
                        }
                    }
                } else if (isAccessibleWithSAFSdk30(path)) {
                    if (canManageMedia()) {
                        deleteSdk30(fileDirItem, callback, watch)
                    } else {
                        handleSAFDialogSdk30(path) {
                            if (it) {
                                ensureBackgroundThread {
                                    callback?.invoke(guarded {
                                        var deleted = false
                                        deleteDocumentWithSAFSdk30(fileDirItem, allowDeleteFolder) { ok -> deleted = ok }
                                        deleted
                                    })
                                }
                            } else {
                                callback?.invoke(false)
                            }
                        }
                    }
                } else if (isRPlus() && !isDeletingMultipleFiles) {
                    deleteSdk30(fileDirItem, callback, watch)
                } else {
                    callback?.invoke(false)
                }
            }
        }
    }
}

private fun BaseSimpleActivity.deleteSdk30(
    fileDirItem: FileDirItem,
    callback: ((wasSuccess: Boolean) -> Unit)?,
    watch: org.fossify.commons.helpers.AzuDeleteWatch? = null,
) {
    azuDeleteSDK30Paths(arrayListOf(fileDirItem), watch) { answer, allSent ->
        runOnUiThread {
            callback?.invoke(answer == org.fossify.commons.helpers.AzuSystemAsk.Answer.YES && allSent)
        }
    }
}

private fun deleteRecursively(file: File, context: Context): Boolean {
    if (file.isDirectory) {
        val files = file.listFiles() ?: return file.delete()
        for (child in files) {
            deleteRecursively(child, context)
        }
    }

    val deleted = file.delete()
    if (deleted) {
        context.deleteFromMediaStore(file.absolutePath)
    }
    return deleted
}

fun Activity.scanFileRecursively(file: File, callback: (() -> Unit)? = null) {
    applicationContext.scanFileRecursively(file, callback)
}

fun Activity.scanPathRecursively(path: String, callback: (() -> Unit)? = null) {
    applicationContext.scanPathRecursively(path, callback)
}

fun Activity.scanFilesRecursively(files: List<File>, callback: (() -> Unit)? = null) {
    applicationContext.scanFilesRecursively(files, callback)
}

fun Activity.scanPathsRecursively(paths: List<String>, callback: (() -> Unit)? = null) {
    applicationContext.scanPathsRecursively(paths, callback)
}

fun Activity.rescanPath(path: String, callback: (() -> Unit)? = null) {
    applicationContext.rescanPath(path, callback)
}

fun Activity.rescanPaths(paths: List<String>, callback: (() -> Unit)? = null) {
    applicationContext.rescanPaths(paths, callback)
}

fun BaseSimpleActivity.renameFile(
    oldPath: String,
    newPath: String,
    isRenamingMultipleFiles: Boolean,
    callback: ((success: Boolean, android30RenameFormat: Android30RenameFormat) -> Unit)? = null
) {
    if (isRestrictedSAFOnlyRoot(oldPath)) {
        handleAndroidSAFDialog(oldPath) {
            if (!it) {
                runOnUiThread {
                    callback?.invoke(false, Android30RenameFormat.NONE)
                }
                return@handleAndroidSAFDialog
            }

            try {
                ensureBackgroundThread {
                    val success = renameAndroidSAFDocument(oldPath, newPath)
                    runOnUiThread {
                        callback?.invoke(success, Android30RenameFormat.NONE)
                    }
                }
            } catch (e: Exception) {
                showErrorToast(e)
                runOnUiThread {
                    callback?.invoke(false, Android30RenameFormat.NONE)
                }
            }
        }
    } else if (isAccessibleWithSAFSdk30(oldPath)) {
        if (canManageMedia() && !File(oldPath).isDirectory && isPathOnInternalStorage(oldPath)) {
            renameCasually(oldPath, newPath, isRenamingMultipleFiles, callback)
        } else {
            handleSAFDialogSdk30(oldPath) {
                if (!it) {
                    return@handleSAFDialogSdk30
                }

                try {
                    ensureBackgroundThread {
                        val success = renameDocumentSdk30(oldPath, newPath)
                        if (success) {
                            updateInMediaStore(oldPath, newPath)
                            rescanPath(newPath) {
                                runOnUiThread {
                                    callback?.invoke(true, Android30RenameFormat.NONE)
                                }
                                if (!oldPath.equals(newPath, true)) {
                                    azuDeleteStaleFromMediaStore(oldPath)
                                }
                                scanPathRecursively(newPath)
                            }
                        } else {
                            runOnUiThread {
                                callback?.invoke(false, Android30RenameFormat.NONE)
                            }
                        }
                    }
                } catch (e: Exception) {
                    showErrorToast(e)
                    runOnUiThread {
                        callback?.invoke(false, Android30RenameFormat.NONE)
                    }
                }
            }
        }
    } else if (needsStupidWritePermissions(newPath)) {
        handleSAFDialog(newPath) {
            if (!it) {
                return@handleSAFDialog
            }

            val document = getSomeDocumentFile(oldPath)
            if (document == null || (File(oldPath).isDirectory != document.isDirectory)) {
                runOnUiThread {
                    toast(R.string.unknown_error_occurred)
                    callback?.invoke(false, Android30RenameFormat.NONE)
                }
                return@handleSAFDialog
            }

            try {
                ensureBackgroundThread {
                    // azu27 審查（Codex 第 14 項）：記憶卡（Android 8～10 走 SAF）改名也保留拍攝時間：改名前在背景查好，
                    // 確定新名字真的在了才登記到新路徑，掃描完放回原值（原本沒登記，掃描會重算、可能差 8 小時）
                    val azuIsFile = File(oldPath).isFile
                    val takenBefore = if (azuIsFile) org.fossify.commons.helpers.AzuTakenKeep.before(applicationContext, oldPath) else null
                    if (takenBefore != null && org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore)) {
                        // 重試過還是查不到原本的值：改了就放不回去，先不改（照片原封不動）
                        toast(getString(R.string.azu_taken_unknown_skipped, 1))
                        // azu27 第五輪（Codex 第 20 項）：回呼一律在主執行緒（原本失敗的在背景執行緒、成功的在主執行緒）
                        runOnUiThread { callback?.invoke(false, Android30RenameFormat.NONE) }
                        return@ensureBackgroundThread
                    }
                    val azuNewName = newPath.getFilenameFromPath()
                    val azuSizeBefore = if (azuIsFile) File(oldPath).length() else 0L
                    // azu27 第七輪（Codex 第 29 項）：改名前先記下檔案身分；只改大小寫的（新舊路徑在記憶卡上多半是同一個位置）另外證明
                    val azuIdBefore = if (azuIsFile) org.fossify.commons.helpers.AzuTakenKeep.fileId(oldPath) else null
                    val azuCaseOnly = oldPath != newPath && oldPath.equals(newPath, ignoreCase = true)
                    // azu27 第六輪（Codex 第 19 項）：新名字原本就有檔案（只改大小寫的除外）就不改：系統會自己換成別的名字，
                    // 查不到實際名字時，分不出新路徑上那張是不是這張（會把這張的拍攝時間登記到別張）
                    val azuNewWasFree = oldPath.equals(newPath, ignoreCase = true) || !getDoesFilePathExist(newPath)
                    if (!azuNewWasFree) {
                        toast(String.format(getString(R.string.file_already_exists), newPath.getFilenameFromPath()))
                        runOnUiThread { callback?.invoke(false, Android30RenameFormat.NONE) }
                        return@ensureBackgroundThread
                    }
                    val azuRenamed = try {
                        DocumentsContract.renameDocument(applicationContext.contentResolver, document.uri, azuNewName)
                    } catch (ignored: FileNotFoundException) {
                        // FileNotFoundException is thrown in some weird cases, but renaming works just fine
                        null
                    } catch (e: Exception) {
                        showErrorToast(e)
                        runOnUiThread { callback?.invoke(false, Android30RenameFormat.NONE) }
                        return@ensureBackgroundThread
                    }
                    if (azuIsFile) {
                        // azu27 第五輪（Codex 第 20 項）：核對真的改成這個名字、是同一張（見 AzuRenameCheck；原本只看新名字在不在）。
                        // 系統自己換成別的名字的改回原名；沒改成就不登記、不動媒體庫
                        val azuActualName = azuRenamed?.let { uri ->
                            try {
                                androidx.documentfile.provider.DocumentFile.fromSingleUri(applicationContext, uri)?.name
                            } catch (e: Exception) {
                                null
                            }
                        }
                        val azuOldGone = oldPath.equals(newPath, ignoreCase = true) || !getDoesFilePathExist(oldPath)
                        val azuNewExists = getDoesFilePathExist(newPath)
                        val azuNewSize = if (azuNewExists) File(newPath).length() else 0L
                        // azu27 第七輪（Codex 第 29 項）：系統沒回報名字、或只改大小寫時，「新路徑在、一樣大、舊路徑不在」證明不了
                        // 是同一張、真的改成了這個名字：一般改名看新路徑上的是不是原本那個檔；只改大小寫看資料夾裡實際列出來的名字
                        // （大小寫要完全一樣、舊名字要不在了）。證明不了就當沒改成：不登記拍攝時間、不改媒體庫的路徑
                        val azuSameFile = org.fossify.commons.helpers.AzuRenameCheck.sameFile(azuIdBefore, org.fossify.commons.helpers.AzuTakenKeep.fileId(newPath))
                        val azuExactName = if (azuActualName == null || azuCaseOnly) {
                            val azuListed = try {
                                File(newPath).parentFile?.list()
                            } catch (e: Exception) {
                                null
                            }
                            org.fossify.commons.helpers.AzuRenameCheck.listedExactly(azuListed, azuNewName, if (azuCaseOnly) oldPath.getFilenameFromPath() else null)
                        } else {
                            null
                        }
                        if (!org.fossify.commons.helpers.AzuRenameCheck.renamedAsAsked(azuNewName, azuActualName, azuNewExists, azuNewSize, azuSizeBefore, azuOldGone, azuNewWasFree, azuSameFile, azuExactName, azuCaseOnly)) {
                            if (azuRenamed != null && azuActualName != null && azuActualName != azuNewName) {
                                try {
                                    DocumentsContract.renameDocument(applicationContext.contentResolver, azuRenamed, oldPath.getFilenameFromPath())
                                } catch (e: Exception) {
                                }
                            }
                            toast(R.string.unknown_error_occurred)
                            runOnUiThread { callback?.invoke(false, Android30RenameFormat.NONE) }
                            return@ensureBackgroundThread
                        }
                    }
                    if (takenBefore != null) org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(newPath, takenBefore, source = oldPath)

                    updateInMediaStore(oldPath, newPath)
                    rescanPaths(arrayListOf(oldPath, newPath)) {
                        if (!baseConfig.keepLastModified) {
                            updateLastModified(newPath, System.currentTimeMillis())
                        }
                        azuDeleteStaleFromMediaStore(oldPath)
                        // Azu 相簿 12/30 走查：記憶卡上的資料夾改名，裡面照片的紀錄也搬到新路徑（只有資料夾才有東西可搬）
                        if (!azuIsFile) azuMoveDirChildrenInMediaStore(oldPath, newPath)
                        runOnUiThread {
                            callback?.invoke(true, Android30RenameFormat.NONE)
                        }
                    }
                }
            } catch (e: Exception) {
                showErrorToast(e)
                runOnUiThread {
                    callback?.invoke(false, Android30RenameFormat.NONE)
                }
            }
        }
    } else renameCasually(oldPath, newPath, isRenamingMultipleFiles, callback)
}

private fun BaseSimpleActivity.renameCasually(
    oldPath: String,
    newPath: String,
    isRenamingMultipleFiles: Boolean,
    callback: ((success: Boolean, android30RenameFormat: Android30RenameFormat) -> Unit)?
) {
    // Azu 相簿（12/25，azu27 審查）：改名前先在背景查好媒體庫原本的拍攝時間（不在主執行緒查，Android 8～10 也查），
    // 回到原本的執行緒照舊改名；確定改成功才登記到新名字（失敗、卡住、取消授權都不登記）
    if (!File(oldPath).isFile) {
        azuRenameCasually(oldPath, newPath, isRenamingMultipleFiles, null, callback)
    } else if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
        // 本來就在背景（批次改名）：直接查，接著在同一個執行緒改名
        val takenBefore = org.fossify.commons.helpers.AzuTakenKeep.before(applicationContext, oldPath)
        if (azuStopForUnknownTaken(takenBefore, callback)) return
        azuRenameCasually(oldPath, newPath, isRenamingMultipleFiles, takenBefore, callback)
    } else {
        org.fossify.commons.helpers.ensureBackgroundThread {
            val takenBefore = org.fossify.commons.helpers.AzuTakenKeep.before(applicationContext, oldPath)
            runOnUiThread {
                if (azuStopForUnknownTaken(takenBefore, callback)) return@runOnUiThread
                azuRenameCasually(oldPath, newPath, isRenamingMultipleFiles, takenBefore, callback)
            }
        }
    }
}

/**
 * azu27 審查（Codex 第 7 項）：Android 8～10 重試過還是查不到原本的拍攝時間，改名後掃描就放不回去（可能差 8 小時）：
 * 先不改（照片原封不動），跳提示、回報失敗。回傳 true 表示停手了
 */
private fun BaseSimpleActivity.azuStopForUnknownTaken(
    takenBefore: org.fossify.commons.helpers.AzuTakenKeep.Taken,
    callback: ((success: Boolean, android30RenameFormat: Android30RenameFormat) -> Unit)?
): Boolean {
    if (!org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore)) return false
    toast(getString(R.string.azu_taken_unknown_skipped, 1))
    callback?.invoke(false, Android30RenameFormat.NONE)
    return true
}

private fun BaseSimpleActivity.azuRenameCasually(
    oldPath: String,
    newPath: String,
    isRenamingMultipleFiles: Boolean,
    takenBefore: org.fossify.commons.helpers.AzuTakenKeep.Taken?,
    callback: ((success: Boolean, android30RenameFormat: Android30RenameFormat) -> Unit)?
) {
    val oldFile = File(oldPath)
    val newFile = File(newPath)
    // Azu 相簿：目標名稱已經有檔案時直接停手，不要蓋掉別人的檔案（大小寫不同的改名除外）
    if (newFile.exists() && !oldPath.equals(newPath, ignoreCase = true)) {
        toast(String.format(getString(R.string.file_already_exists), newPath.getFilenameFromPath()))
        callback?.invoke(false, Android30RenameFormat.NONE)
        return
    }
    // Azu 相簿（azu23）：Android 11 以上直接改名（只改大小寫也是），不先建空白暫存檔再蓋過去（實測偶爾讓照片變成 0 位元組，見 AzuRenameMode）。
    // 媒體庫：系統改名時自己會更新；舊的 updateInMediaStore 在 11 上一定失敗，照路徑刪舊紀錄可能刪到之後重用這個路徑的檔案，
    // 所以只重新掃描新舊兩個路徑（掃描不會刪檔），各掃一次就好（不另外發廣播，批次改名時通知才不會太多）。
    // 直接改名沒成功（例如沒開全部檔案存取權、照片是別的 App 的）照片原封不動，往下走舊做法：會跳系統的授權對話框
    val azuDirect = org.fossify.commons.helpers.AzuRenameMode.tryDirect(android.os.Build.VERSION.SDK_INT, oldFile, newFile)
    if (azuDirect == org.fossify.commons.helpers.AzuRenameMode.Result.STUCK) {
        toast(R.string.unknown_error_occurred)
        callback?.invoke(false, Android30RenameFormat.NONE)
        return
    }
    // azu27 第九輪（Codex 抽查第 7 項）：只改大小寫要先搬到暫時名，改名紀錄建不起來就沒有開始（照片原封不動）：說一聲就停，不再試別的做法
    if (azuDirect == org.fossify.commons.helpers.AzuRenameMode.Result.NO_RECORD) {
        toast(R.string.azu_rename_no_record, Toast.LENGTH_LONG)
        callback?.invoke(false, Android30RenameFormat.NONE)
        return
    }
    if (azuDirect == org.fossify.commons.helpers.AzuRenameMode.Result.RENAMED) {
        if (!baseConfig.keepLastModified) {
            newFile.setLastModified(System.currentTimeMillis())
        }
        // 改名成功才登記拍攝時間（綁這次操作和新檔的身分）
        if (takenBefore != null) org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(newPath, takenBefore, source = oldPath)
        // 只改大小寫時新舊是同一個檔（大小寫不分），只掃新路徑，免得多出一筆舊大小寫的紀錄
        val azuScan = if (oldPath.equals(newPath, ignoreCase = true)) listOf(newPath) else listOf(newPath, oldPath)
        // 掃描（含放回拍攝時間）一律走 rescanPaths：背景查媒體庫、只掃一次
        rescanPaths(azuScan) {
            runOnUiThread {
                callback?.invoke(true, Android30RenameFormat.NONE)
            }
        }
        return
    }
    val tempFile = try {
        createTempFile(oldFile) ?: return
    } catch (exception: Exception) {
        if (isRPlus() && exception is java.nio.file.FileSystemException) {
            // if we are renaming multiple files at once, we should give the Android 30+ permission dialog all uris together, not one by one
            if (isRenamingMultipleFiles) {
                callback?.invoke(false, Android30RenameFormat.CONTENT_RESOLVER)
            } else {
                val fileUris = getFileUrisFromFileDirItems(arrayListOf(File(oldPath).toFileDirItem(this)))
                updateSDK30Uris(fileUris) { success ->
                    if (success) {
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, newPath.getFilenameFromPath())
                        }

                        try {
                            contentResolver.update(fileUris.first(), values, null, null)
                            callback?.invoke(true, Android30RenameFormat.NONE)
                        } catch (e: Exception) {
                            showErrorToast(e)
                            callback?.invoke(false, Android30RenameFormat.NONE)
                        }
                    } else {
                        callback?.invoke(false, Android30RenameFormat.NONE)
                    }
                }
            }
        } else {
            if (exception is IOException && File(oldPath).isDirectory && isRestrictedWithSAFSdk30(oldPath)) {
                toast(R.string.cannot_rename_folder)
            } else {
                showErrorToast(exception)
            }
            callback?.invoke(false, Android30RenameFormat.NONE)
        }
        return
    }

    // Azu 相簿：兩步中間被關掉時，下次開 App 照這筆紀錄修好（AzuRenameJournal）
    val azuJournal = org.fossify.commons.helpers.AzuRenameJournal.begin(oldPath, tempFile.absolutePath, newPath)
    // azu27 第九輪（Codex 抽查第 7 項）：紀錄建不起來（例如手機儲存空間滿了）就不搬，原檔不動；剛建的空白暫存檔收掉。
    // 原本照樣搬：搬到暫存名之後被砍掉，照片就停在沒有副檔名的暫存名上（相簿看不到），沒有紀錄可以修
    if (azuJournal == null) {
        org.fossify.commons.helpers.AzuRenameJournal.dropPlaceholder(tempFile)
        toast(R.string.azu_rename_no_record, Toast.LENGTH_LONG)
        callback?.invoke(false, Android30RenameFormat.NONE)
        return
    }
    val oldToTempSucceeds = oldFile.renameTo(tempFile)
    // Azu 相簿：原檔沒搬到暫存名時，不要把空的暫存檔搬到新名字上
    val tempToNewSucceeds = oldToTempSucceeds && tempFile.renameTo(newFile)
    if (oldToTempSucceeds && tempToNewSucceeds) {
        org.fossify.commons.helpers.AzuRenameJournal.end(azuJournal)
        if (newFile.isDirectory) {
            updateInMediaStore(oldPath, newPath)
            rescanPath(newPath) {
                runOnUiThread {
                    callback?.invoke(true, Android30RenameFormat.NONE)
                }
                if (!oldPath.equals(newPath, true)) {
                    azuDeleteStaleFromMediaStore(oldPath)
                }
                // Azu 相簿 12/30 走查：Android 8～10 裡面照片的紀錄原本留在舊路徑（平板實測），先搬到新路徑再掃
                org.fossify.commons.helpers.ensureBackgroundThread {
                    azuMoveDirChildrenInMediaStore(oldPath, newPath)
                    scanPathRecursively(newPath)
                }
            }
        } else {
            if (!baseConfig.keepLastModified) {
                newFile.setLastModified(System.currentTimeMillis())
            }
            // Azu 相簿（12/25）：Android 8～10 也保留拍攝時間：改名成功才登記；先改好媒體庫的路徑再掃描（原本兩件事同時跑）
            if (takenBefore != null) org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(newPath, takenBefore, source = oldPath)
            org.fossify.commons.helpers.ensureBackgroundThread {
                updateInMediaStoreSync(oldPath, newPath)
                scanPathsRecursively(arrayListOf(newPath)) {
                    if (!oldPath.equals(newPath, true)) {
                        azuDeleteStaleFromMediaStore(oldPath)
                    }
                    runOnUiThread {
                        callback?.invoke(true, Android30RenameFormat.NONE)
                    }
                }
            }
        }
    } else {
        // Azu 相簿：原本這裡是 tempFile.delete() + newFile.delete()。
        // 當「原檔→暫存名」成功、「暫存名→新名字」失敗時，tempFile 就是使用者的原檔，刪掉就是把照片刪了。
        if (oldToTempSucceeds) {
            if (!tempFile.renameTo(oldFile)) {
                // 搬不回原名也絕不刪除；檔案留在暫存名，至少還在（紀錄留著，下次開 App 再試著修）
                toast(R.string.unknown_error_occurred)
                callback?.invoke(false, Android30RenameFormat.NONE)
                return
            }
        } else {
            tempFile.delete() // 這時 tempFile 只是剛建立的空白暫存檔
        }
        org.fossify.commons.helpers.AzuRenameJournal.end(azuJournal)
        if (isRPlus()) {
            // if we are renaming multiple files at once, we should give the Android 30+ permission dialog all uris together, not one by one
            if (isRenamingMultipleFiles) {
                callback?.invoke(false, Android30RenameFormat.SAF)
            } else {
                val fileUris = getFileUrisFromFileDirItems(arrayListOf(File(oldPath).toFileDirItem(this)))
                updateSDK30Uris(fileUris) { success ->
                    if (!success) {
                        return@updateSDK30Uris
                    }
                    // azu27 第七輪（原則 7）：抄檔、整份讀回比對在背景做（原本在主執行緒抄，大影片會把畫面卡住）；結果回主執行緒交出去
                    org.fossify.commons.helpers.ensureBackgroundThread {
                        azuRenameByCopy(oldPath, newPath, fileUris) { ok ->
                            runOnUiThread { callback?.invoke(ok, Android30RenameFormat.NONE) }
                        }
                    }
                }
            }
        } else {
            toast(R.string.unknown_error_occurred)
            callback?.invoke(false, Android30RenameFormat.NONE)
        }
    }
}

/**
 * Android 11 以上直接改名改不動（照片是別的 App 的、沒開所有檔案存取權），使用者在系統的授權框按了允許之後：
 * 抄到新名字（只建新的、整份讀回比對），抄好才用授權把原檔刪掉。
 * 在背景執行緒叫（azu27 第七輪 原則 7）；[done] 帶成不成功，也在背景叫。
 *
 * azu27 第八輪（Codex 第 3、4 項）：抄好之後的每一步都看結果（[azuRenameCopyThenDelete]，順序在 AzuRenameCopy.run）：
 * 刪原檔之前再比一次原檔的內容雜湊（抄好之後被別的程式改過就不刪）；刪完原檔真的不在了、暫存名真的改成新名字了，才回報改名成功。
 * 原本刪除不看結果、暫存名改不成新名字也回報成功。沒改成的照實際情況說一句（[azuTellRenameCopy]）。
 */
private fun BaseSimpleActivity.azuRenameByCopy(oldPath: String, newPath: String, fileUris: List<android.net.Uri>, done: (Boolean) -> Unit) {
    try {
        val newFile = File(newPath)
        val sourceUri = fileUris.first()
        val sourceFile = File(oldPath).toFileDirItem(this)
        // 改好了（原檔真的不在了、新名字那一份整份核對過）才做的事；其他結果都說一句、回報沒成功
        fun finish(result: org.fossify.commons.helpers.AzuRenameCopy.Result) {
            if (result == org.fossify.commons.helpers.AzuRenameCopy.Result.DONE) {
                if (!baseConfig.keepLastModified) {
                    newFile.setLastModified(System.currentTimeMillis())
                }
                updateInMediaStore(oldPath, newPath)
                scanPathsRecursively(arrayListOf(newPath)) { done(true) }
            } else {
                azuTellRenameCopy(listOf(result))
                done(false)
            }
        }

        if (oldPath.equals(newPath, true)) {
            val tempDestination = try {
                createTempFile(File(sourceFile.path))
            } catch (exception: Exception) {
                showErrorToast(exception)
                null
            }
            if (tempDestination == null) {
                done(false)
                return
            }

            // Azu 相簿：刪掉原檔後、改成新名字前被關掉，照片會停在暫時檔名；記一筆，下次開 App 修好。
            // azu27 第九輪（Codex 抽查第 7 項）：紀錄建好了才開始抄、才刪原檔（AzuRenameCopy.viaTemp，單元測試直接跑它）；
            // 建不起來就不做，原檔不動、空白暫存檔收掉。照片停在暫存名、或兩份都留著的紀錄留著，下次開 App 照它補完
            val result = org.fossify.commons.helpers.AzuRenameCopy.viaTemp(
                begin = { org.fossify.commons.helpers.AzuRenameJournal.begin(oldPath, tempDestination.absolutePath, newPath) },
                dropTemp = { org.fossify.commons.helpers.AzuRenameJournal.dropPlaceholder(tempDestination) },
                work = {
                    // 只有這條路的目的檔是自己剛建的空白暫存檔（ownTemp）；原檔真的不在了才把暫存名改成新名字
                    azuRenameCopyThenDelete(sourceFile, tempDestination.toFileDirItem(this), sourceUri, ownTemp = true) {
                        tempDestination.renameTo(File(newPath))
                    }
                },
                end = { org.fossify.commons.helpers.AzuRenameJournal.end(it) },
            )
            if (result == null) {
                toast(R.string.azu_rename_no_record, Toast.LENGTH_LONG)
                done(false)
            } else {
                finish(result)
            }
        } else {
            val destinationFile = FileDirItem(
                newPath,
                newPath.getFilenameFromPath(),
                sourceFile.isDirectory,
                sourceFile.children,
                sourceFile.size,
                sourceFile.modified
            )
            finish(azuRenameCopyThenDelete(sourceFile, destinationFile, sourceUri))
        }
    } catch (e: Exception) {
        showErrorToast(e)
        done(false)
    }
}

fun Activity.createTempFile(file: File): File? {
    return if (file.isDirectory) {
        val dir = File.createTempFile("temp", "${System.currentTimeMillis()}", file.parentFile)
        dir.delete()
        if (dir.mkdir()) {
            return dir
        } else {
            throw IOException("Unable to create temporary directory $dir.")
        }
    } else {
        if (isRPlus()) {
            // this can throw FileSystemException, lets catch and handle it at the place calling this function
            kotlin.io.path.createTempFile(file.parentFile.toPath(), "temp", "${System.currentTimeMillis()}").toFile()
        } else {
            File.createTempFile("temp", "${System.currentTimeMillis()}", file.parentFile)
        }
    }
}

fun Activity.hideKeyboard() {
    if (isOnMainThread()) {
        hideKeyboardSync()
    } else {
        Handler(Looper.getMainLooper()).post {
            hideKeyboardSync()
        }
    }
}

fun Activity.hideKeyboardSync() {
    val inputMethodManager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    inputMethodManager.hideSoftInputFromWindow((currentFocus ?: View(this)).windowToken, 0)
    window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    currentFocus?.clearFocus()
}

fun Activity.showKeyboard(et: EditText) {
    et.requestFocus()
    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
}

fun Activity.hideKeyboard(view: View) {
    val inputMethodManager = getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager
    inputMethodManager.hideSoftInputFromWindow(view.windowToken, 0)
}

fun BaseSimpleActivity.getFileOutputStream(fileDirItem: FileDirItem, allowCreatingNewFile: Boolean = false, callback: (outputStream: OutputStream?) -> Unit) {
    val targetFile = File(fileDirItem.path)
    when {
        isRestrictedSAFOnlyRoot(fileDirItem.path) -> {
            handleAndroidSAFDialog(fileDirItem.path) {
                if (!it) {
                    // azu27 第六輪（Codex 第 14 項）：授權沒拿到也要回呼（原本直接 return，呼叫端永遠等不到、存檔按鈕卡住）
                    callback(null)
                    return@handleAndroidSAFDialog
                }

                val uri = getAndroidSAFUri(fileDirItem.path)
                if (!getDoesFilePathExist(fileDirItem.path)) {
                    createAndroidSAFFile(fileDirItem.path)
                }
                callback.invoke(applicationContext.contentResolver.openOutputStream(uri, "wt"))
            }
        }

        needsStupidWritePermissions(fileDirItem.path) -> {
            handleSAFDialog(fileDirItem.path) {
                if (!it) {
                    // azu27 第六輪（Codex 第 14 項）：授權沒拿到也要回呼（原本直接 return，呼叫端永遠等不到、存檔按鈕卡住）
                    callback(null)
                    return@handleSAFDialog
                }

                var document = getDocumentFile(fileDirItem.path)
                if (document == null && allowCreatingNewFile) {
                    document = getDocumentFile(fileDirItem.getParentPath())
                }

                if (document == null) {
                    showFileCreateError(fileDirItem.path)
                    callback(null)
                    return@handleSAFDialog
                }

                if (!getDoesFilePathExist(fileDirItem.path)) {
                    document = getDocumentFile(fileDirItem.path) ?: document.createFile("", fileDirItem.name)
                }

                if (document?.exists() == true) {
                    try {
                        callback(applicationContext.contentResolver.openOutputStream(document.uri, "wt"))
                    } catch (e: FileNotFoundException) {
                        showErrorToast(e)
                        callback(null)
                    }
                } else {
                    showFileCreateError(fileDirItem.path)
                    callback(null)
                }
            }
        }

        isAccessibleWithSAFSdk30(fileDirItem.path) -> {
            handleSAFDialogSdk30(fileDirItem.path) {
                if (!it) {
                    // azu27 第六輪（Codex 第 14 項）：授權沒拿到也要回呼（原本直接 return，呼叫端永遠等不到、存檔按鈕卡住）
                    callback(null)
                    return@handleSAFDialogSdk30
                }

                callback.invoke(
                    try {
                        val uri = createDocumentUriUsingFirstParentTreeUri(fileDirItem.path)
                        if (!getDoesFilePathExist(fileDirItem.path)) {
                            createSAFFileSdk30(fileDirItem.path)
                        }
                        applicationContext.contentResolver.openOutputStream(uri, "wt")
                    } catch (e: Exception) {
                        null
                    } ?: createCasualFileOutputStream(this, targetFile)
                )
            }
        }

        isRestrictedWithSAFSdk30(fileDirItem.path) -> {
            callback.invoke(
                try {
                    val fileUri = getFileUrisFromFileDirItems(arrayListOf(fileDirItem))
                    applicationContext.contentResolver.openOutputStream(fileUri.first(), "wt")
                } catch (e: Exception) {
                    null
                } ?: createCasualFileOutputStream(this, targetFile)
            )
        }

        else -> {
            callback.invoke(createCasualFileOutputStream(this, targetFile))
        }
    }
}

private fun createCasualFileOutputStream(activity: BaseSimpleActivity, targetFile: File): OutputStream? {
    if (targetFile.parentFile?.exists() == false) {
        targetFile.parentFile?.mkdirs()
    }

    return try {
        FileOutputStream(targetFile)
    } catch (e: Exception) {
        activity.showErrorToast(e)
        null
    }
}

fun Activity.performSecurityCheck(
    protectionType: Int,
    requiredHash: String,
    successCallback: ((String, Int) -> Unit)? = null,
    failureCallback: (() -> Unit)? = null
) {
    if (protectionType == PROTECTION_FINGERPRINT && isRPlus()) {
        showBiometricPrompt(successCallback, failureCallback)
    } else {
        SecurityDialog(
            activity = this,
            requiredHash = requiredHash,
            showTabIndex = protectionType,
            callback = { hash, type, success ->
                if (success) {
                    successCallback?.invoke(hash, type)
                } else {
                    failureCallback?.invoke()
                }
            }
        )
    }
}

fun Activity.showBiometricPrompt(
    successCallback: ((String, Int) -> Unit)? = null,
    failureCallback: (() -> Unit)? = null
) {
    Class2BiometricAuthPrompt.Builder(getText(R.string.authenticate), getText(R.string.cancel))
        .build()
        .startAuthentication(
            AuthPromptHost(this as FragmentActivity),
            object : AuthPromptCallback() {
                override fun onAuthenticationSucceeded(activity: FragmentActivity?, result: BiometricPrompt.AuthenticationResult) {
                    successCallback?.invoke("", PROTECTION_FINGERPRINT)
                }

                override fun onAuthenticationError(activity: FragmentActivity?, errorCode: Int, errString: CharSequence) {
                    val isCanceledByUser = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON || errorCode == BiometricPrompt.ERROR_USER_CANCELED
                    if (!isCanceledByUser) {
                        toast(errString.toString())
                    }
                    failureCallback?.invoke()
                }

                override fun onAuthenticationFailed(activity: FragmentActivity?) {
                    toast(R.string.authentication_failed)
                    failureCallback?.invoke()
                }
            }
        )
}

fun Activity.handleHiddenFolderPasswordProtection(callback: () -> Unit) {
    if (baseConfig.isHiddenPasswordProtectionOn) {
        SecurityDialog(this, baseConfig.hiddenPasswordHash, baseConfig.hiddenProtectionType) { _, _, success ->
            if (success) {
                callback()
            }
        }
    } else {
        callback()
    }
}

fun Activity.handleAppPasswordProtection(callback: (success: Boolean) -> Unit) {
    if (baseConfig.isAppPasswordProtectionOn) {
        SecurityDialog(this, baseConfig.appPasswordHash, baseConfig.appProtectionType) { _, _, success ->
            callback(success)
        }
    } else {
        callback(true)
    }
}

fun Activity.handleDeletePasswordProtection(callback: () -> Unit) {
    if (baseConfig.isDeletePasswordProtectionOn) {
        SecurityDialog(this, baseConfig.deletePasswordHash, baseConfig.deleteProtectionType) { _, _, success ->
            if (success) {
                callback()
            }
        }
    } else {
        callback()
    }
}

/**
 * 阿梓相簿（Codex 審查 12/25 第 1 項）：只有確定會由相簿自己接的 Intent 才放內部代號（[org.fossify.commons.helpers.AzuInternalPass]）。
 * 經過選擇器、或預設會交給別的 App（例如外部影片播放器）的一律不放，代號才不會落到別的 App 手上。
 * 確定是自己接的，順便指定只給自己的套件，避免送出前預設 App 被換掉。
 */
fun Context.azuStampInternal(intent: Intent, path: String, viaChooser: Boolean) {
    intent.removeExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA)
    if (viaChooser) return
    val target = intent.component?.packageName ?: intent.`package` ?: try {
        intent.resolveActivity(packageManager)?.packageName
    } catch (e: Exception) {
        null
    }
    if (target != packageName) return
    if (intent.component == null) intent.setPackage(packageName)
    intent.putExtra(org.fossify.commons.helpers.AzuInternalPass.EXTRA, org.fossify.commons.helpers.AzuInternalPass.issue(path))
}

/**
 * 阿梓相簿：別的 App 帶進來的檔案路徑——路徑正規化、一路往上查，任何一層上鎖就先問那一層的密碼（紅隊 12/25 第 4 項）。
 * 相簿自己的資料夾畫面照舊用 [handleLockedFolderOpening]（只看那一層）。
 */
fun Activity.azuHandleLockedFilePath(filePath: String, callback: (success: Boolean) -> Unit) {
    val locked = azuLockedFolderFor(listOf(filePath))
    if (locked == AZU_REFUSED_PATH) {
        callback(false)
    } else if (locked == null) {
        callback(true)
    } else {
        handleLockedFolderOpening(locked, callback)
    }
}

/** [azuLockedFolderFor] 回傳這個值：路徑看不出真正指到哪（/proc 底下），不收 */
const val AZU_REFUSED_PATH = "\u0000refused"

/**
 * 阿梓相簿：這些外來路徑裡第一個落在上鎖資料夾的那個上鎖資料夾；字串之外也用 canonicalPath 解開符號連結再查一次
 * （審查 12/25 G2：/proc/self/root/… 之類）。看不出指到哪的路徑回傳 [AZU_REFUSED_PATH]；都沒上鎖回傳 null。
 */
fun Context.azuLockedFolderFor(paths: Collection<String>): String? {
    val folders = baseConfig.azuProtectedFolders()
    for (path in paths) {
        val canonical = try {
            java.io.File(path).canonicalPath
        } catch (e: Exception) {
            null
        }
        val spellings = listOfNotNull(path, canonical)
        if (spellings.any { org.fossify.commons.helpers.AzuLockedPath.refused(it) }) return AZU_REFUSED_PATH
        spellings.firstNotNullOfOrNull { org.fossify.commons.helpers.AzuLockedPath.lockedFolderFor(it, folders) }?.let { return it }
    }
    return null
}

fun Activity.handleLockedFolderOpening(path: String, callback: (success: Boolean) -> Unit) {
    if (baseConfig.isFolderProtected(path)) {
        SecurityDialog(this, baseConfig.getFolderProtectionHash(path), baseConfig.getFolderProtectionType(path)) { _, _, success ->
            callback(success)
        }
    } else {
        callback(true)
    }
}

fun Activity.updateGlobalConfig(contentValues: ContentValues) {
    ensureBackgroundThread {
        try {
            contentValues.put(COL_LAST_UPDATED_TS, System.currentTimeMillis() / 1000)
            applicationContext.contentResolver.update(MY_CONTENT_URI, contentValues, null, null)
        } catch (e: Exception) {
            showErrorToast(e)
        }
    }
}

fun Activity.setupDialogStuff(
    view: View,
    dialog: AlertDialog.Builder,
    titleId: Int = 0,
    titleText: String = "",
    cancelOnTouchOutside: Boolean = true,
    callback: ((alertDialog: AlertDialog) -> Unit)? = null
) {
    if (isDestroyed || isFinishing) {
        return
    }

    val textColor = getProperTextColor()
    val backgroundColor = getProperBackgroundColor()
    val primaryColor = getProperPrimaryColor()
    if (view is ViewGroup) {
        updateTextColors(view)
    } else if (view is MyTextView) {
        view.setColors(textColor, primaryColor, backgroundColor)
    }

    if (dialog is MaterialAlertDialogBuilder) {
        dialog.create().apply {
            if (titleId != 0) {
                setTitle(titleId)
            } else if (titleText.isNotEmpty()) {
                setTitle(titleText)
            }

            setView(view)
            setCancelable(cancelOnTouchOutside)
            if (!isFinishing) {
                show()
            }
            getButton(Dialog.BUTTON_POSITIVE)?.apply {
                setTextColor(primaryColor)
                applyFontToTextView(this)
            }
            getButton(Dialog.BUTTON_NEGATIVE)?.apply {
                setTextColor(primaryColor)
                applyFontToTextView(this)
            }
            getButton(Dialog.BUTTON_NEUTRAL)?.apply {
                setTextColor(primaryColor)
                applyFontToTextView(this)
            }

            applyFontToViewRecursively(view)
            callback?.invoke(this)
        }
    } else {
        var title: DialogTitleBinding? = null
        if (titleId != 0 || titleText.isNotEmpty()) {
            title = DialogTitleBinding.inflate(layoutInflater, null, false)
            title.dialogTitleTextview.apply {
                if (titleText.isNotEmpty()) {
                    text = titleText
                } else {
                    setText(titleId)
                }
                setTextColor(textColor)
                applyFontToTextView(this)
            }
        }

        // if we use the same primary and background color, use the text color for dialog confirmation buttons
        val dialogButtonColor = if (primaryColor == baseConfig.backgroundColor) {
            textColor
        } else {
            primaryColor
        }

        dialog.create().apply {
            setView(view)
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCustomTitle(title?.root)
            setCanceledOnTouchOutside(cancelOnTouchOutside)
            if (!isFinishing) {
                show()
            }
            getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                setTextColor(dialogButtonColor)
                applyFontToTextView(this)
            }
            getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                setTextColor(dialogButtonColor)
                applyFontToTextView(this)
            }
            getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
                setTextColor(dialogButtonColor)
                applyFontToTextView(this)
            }

            applyFontToViewRecursively(view)

            val bgDrawable = when {
                isBlackAndWhiteTheme() -> resources.getDrawable(R.drawable.black_dialog_background, theme)
                isDynamicTheme() -> resources.getDrawable(R.drawable.dialog_you_background, theme)
                else -> resources.getColoredDrawableWithColor(R.drawable.dialog_bg, baseConfig.backgroundColor)
            }

            window?.setBackgroundDrawable(bgDrawable)
            callback?.invoke(this)
        }
    }
}

fun Activity.getAlertDialogBuilder() = if (isDynamicTheme()) {
    MaterialAlertDialogBuilder(this)
} else {
    AlertDialog.Builder(this)
}

fun Activity.showPickSecondsDialogHelper(
    curMinutes: Int, isSnoozePicker: Boolean = false, showSecondsAtCustomDialog: Boolean = false, showDuringDayOption: Boolean = false,
    cancelCallback: (() -> Unit)? = null, callback: (seconds: Int) -> Unit
) {
    val seconds = if (curMinutes == -1) curMinutes else curMinutes * 60
    showPickSecondsDialog(seconds, isSnoozePicker, showSecondsAtCustomDialog, showDuringDayOption, cancelCallback, callback)
}

fun Activity.showPickSecondsDialog(
    curSeconds: Int, isSnoozePicker: Boolean = false, showSecondsAtCustomDialog: Boolean = false, showDuringDayOption: Boolean = false,
    cancelCallback: (() -> Unit)? = null, callback: (seconds: Int) -> Unit
) {
    hideKeyboard()
    val seconds = TreeSet<Int>()
    seconds.apply {
        if (!isSnoozePicker) {
            add(-1)
            add(0)
        }
        add(1 * MINUTE_SECONDS)
        add(5 * MINUTE_SECONDS)
        add(10 * MINUTE_SECONDS)
        add(30 * MINUTE_SECONDS)
        add(60 * MINUTE_SECONDS)
        add(curSeconds)
    }

    val items = ArrayList<RadioItem>(seconds.size + 1)
    seconds.mapIndexedTo(items) { index, value ->
        RadioItem(index, getFormattedSeconds(value, !isSnoozePicker), value)
    }

    var selectedIndex = 0
    seconds.forEachIndexed { index, value ->
        if (value == curSeconds) {
            selectedIndex = index
        }
    }

    items.add(RadioItem(-2, getString(R.string.custom)))

    if (showDuringDayOption) {
        items.add(RadioItem(-3, getString(R.string.during_day_at_hh_mm)))
    }

    RadioGroupDialog(this, items, selectedIndex, showOKButton = isSnoozePicker, cancelCallback = cancelCallback) {
        when (it) {
            -2 -> {
                CustomIntervalPickerDialog(this, showSeconds = showSecondsAtCustomDialog) {
                    callback(it)
                }
            }

            -3 -> {
                TimePickerDialog(
                    this, getTimePickerDialogTheme(),
                    { view, hourOfDay, minute -> callback(hourOfDay * -3600 + minute * -60) },
                    curSeconds / 3600, curSeconds % 3600, baseConfig.use24HourFormat
                ).show()
            }

            else -> {
                callback(it as Int)
            }
        }
    }
}

fun BaseSimpleActivity.getAlarmSounds(type: Int, callback: (ArrayList<AlarmSound>) -> Unit) {
    val alarms = ArrayList<AlarmSound>()
    val manager = RingtoneManager(this)
    manager.setType(type)

    try {
        val cursor = manager.cursor
        var curId = 1
        val defaultAlarmSound = getDefaultAlarmSound(type)
        val defaultAlarm = AlarmSound(curId++, defaultAlarmSound.title, defaultAlarmSound.uri)
        alarms.add(defaultAlarm)
        val silentAlarm = AlarmSound(curId++, getString(R.string.no_sound), SILENT)
        alarms.add(silentAlarm)

        while (cursor.moveToNext()) {
            val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX)
            var uri = cursor.getString(RingtoneManager.URI_COLUMN_INDEX)
            val id = cursor.getString(RingtoneManager.ID_COLUMN_INDEX)
            if (!uri.endsWith(id)) {
                uri += "/$id"
            }

            val alarmSound = AlarmSound(curId++, title, uri)
            alarms.add(alarmSound)
        }
        callback(alarms)
    } catch (e: Exception) {
        if (e is SecurityException) {
            handlePermission(PERMISSION_READ_STORAGE) {
                if (it) {
                    getAlarmSounds(type, callback)
                } else {
                    showErrorToast(e)
                    callback(ArrayList())
                }
            }
        } else {
            showErrorToast(e)
            callback(ArrayList())
        }
    }
}

fun BaseSimpleActivity.showModdedAppWarning() {
    val label =
        "You are using a fake version of the app. For your own safety " +
                "download the original one from www.fossify.org. Thanks"
    ConfirmationDialog(
        activity = this,
        message = label,
        positive = R.string.ok,
        negative = 0
    ) {
        launchViewIntent(DEVELOPER_PLAY_STORE_URL)
    }
}

fun Activity.checkAppSideloading(): Boolean {
    val isSideloaded = when (baseConfig.appSideloadingStatus) {
        SIDELOADING_TRUE -> true
        SIDELOADING_FALSE -> false
        else -> isAppSideloaded()
    }

    baseConfig.appSideloadingStatus = if (isSideloaded) SIDELOADING_TRUE else SIDELOADING_FALSE
    if (isSideloaded) {
        showSideloadingDialog()
    }

    return isSideloaded
}

fun Activity.isAppSideloaded(): Boolean {
    return try {
        getDrawable(R.drawable.ic_camera_vector)
        false
    } catch (e: Exception) {
        true
    }
}

fun Activity.showSideloadingDialog() {
    AppSideloadedDialog(this) {
        finish()
    }
}

fun Activity.onApplyWindowInsets(callback: (WindowInsetsCompat) -> Unit) {
    window.decorView.setOnApplyWindowInsetsListener { view, insets ->
        callback(WindowInsetsCompat.toWindowInsetsCompat(insets))
        view.onApplyWindowInsets(insets)
        insets
    }
}

fun Activity.overrideActivityTransition(enterAnim: Int, exitAnim: Int, exiting: Boolean = false) {
    if (isUpsideDownCakePlus()) {
        val overrideType = if (exiting) Activity.OVERRIDE_TRANSITION_CLOSE else Activity.OVERRIDE_TRANSITION_OPEN
        overrideActivityTransition(overrideType, enterAnim, exitAnim)
    } else {
        @Suppress("DEPRECATION")
        overridePendingTransition(enterAnim, exitAnim)
    }
}

fun Activity.maybeShowNumberPickerDialog(
    phoneNumbers: List<PhoneNumber>,
    respectPrimary: Boolean = false,
    callback: (number: PhoneNumber) -> Unit
) {
    when {
        phoneNumbers.size == 1 -> callback(phoneNumbers.first())
        phoneNumbers.size > 1 -> {
            if (respectPrimary) {
                val primaryNumber = phoneNumbers.find { it.isPrimary }
                if (primaryNumber != null) {
                    callback(primaryNumber)
                    return
                }
            }

            val items = phoneNumbers.mapIndexed { index, phoneNumber ->
                val type = getPhoneNumberTypeText(phoneNumber.type, phoneNumber.label)
                RadioItem(
                    id = index,
                    title = "${phoneNumber.value} ($type)",
                    value = phoneNumber
                )
            }

            RadioGroupDialog(
                activity = this,
                items = ArrayList(items),
            ) { selectedPhoneNumber ->
                callback(selectedPhoneNumber as PhoneNumber)
            }
        }

        else -> {
            toast(R.string.no_phone_number_found)
        }
    }
}
