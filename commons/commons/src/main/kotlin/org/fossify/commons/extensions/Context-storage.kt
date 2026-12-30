package org.fossify.commons.extensions

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore.*
import android.text.TextUtils
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import org.fossify.commons.R
import org.fossify.commons.helpers.*
import org.fossify.commons.models.FileDirItem
import java.io.*
import java.net.URLDecoder
import java.util.*
import java.util.regex.Pattern

private const val ANDROID_DATA_DIR = "/Android/data/"
private const val ANDROID_OBB_DIR = "/Android/obb/"
val DIRS_ACCESSIBLE_ONLY_WITH_SAF = listOf(ANDROID_DATA_DIR, ANDROID_OBB_DIR)
val Context.recycleBinPath: String get() = filesDir.absolutePath

// http://stackoverflow.com/a/40582634/1967672
fun Context.getSDCardPath(): String {
    val directories = getStorageDirectories().filter {
        !it.equals(getInternalStoragePath()) && !it.equals(
            "/storage/emulated/0",
            true
        ) && (baseConfig.OTGPartition.isEmpty() || !it.endsWith(baseConfig.OTGPartition))
    }

    val fullSDpattern = Pattern.compile(SD_OTG_PATTERN)
    var sdCardPath = directories.firstOrNull { fullSDpattern.matcher(it).matches() }
        ?: directories.firstOrNull { !physicalPaths.contains(it.lowercase(Locale.getDefault())) } ?: ""

    // on some devices no method retrieved any SD card path, so test if its not sdcard1 by any chance. It happened on an Android 5.1
    if (sdCardPath.trimEnd('/').isEmpty()) {
        val file = File("/storage/sdcard1")
        if (file.exists()) {
            return file.absolutePath
        }

        sdCardPath = directories.firstOrNull() ?: ""
    }

    if (sdCardPath.isEmpty()) {
        val SDpattern = Pattern.compile(SD_OTG_SHORT)
        try {
            File("/storage").listFiles()?.forEach {
                if (SDpattern.matcher(it.name).matches()) {
                    sdCardPath = "/storage/${it.name}"
                }
            }
        } catch (e: Exception) {
        }
    }

    val finalPath = sdCardPath.trimEnd('/')
    baseConfig.sdCardPath = finalPath
    return finalPath
}

fun Context.hasExternalSDCard() = sdCardPath.isNotEmpty()

fun Context.hasOTGConnected(): Boolean {
    return try {
        (getSystemService(Context.USB_SERVICE) as UsbManager).deviceList.any {
            it.value.getInterface(0).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE
        }
    } catch (e: Exception) {
        false
    }
}

fun Context.getStorageDirectories(): Array<String> {
    val paths = HashSet<String>()
    val rawSecondaryStoragesStr = System.getenv("SECONDARY_STORAGE")
    val rawEmulatedStorageTarget = System.getenv("EMULATED_STORAGE_TARGET")
    if (rawEmulatedStorageTarget.isNullOrEmpty()) {
        val androidData = "Android/data"
        getExternalFilesDirs(null)
            .filterNotNull()
            .mapTo(paths) { it.absolutePath.substringBefore(androidData) }
    } else {
        val path = Environment.getExternalStorageDirectory().absolutePath
        val folders = Pattern.compile("/").split(path)
        val lastFolder = folders[folders.size - 1]
        var isDigit = false
        try {
            Integer.valueOf(lastFolder)
            isDigit = true
        } catch (ignored: NumberFormatException) {
        }

        val rawUserId = if (isDigit) lastFolder else ""
        if (TextUtils.isEmpty(rawUserId)) {
            paths.add(rawEmulatedStorageTarget)
        } else {
            paths.add(rawEmulatedStorageTarget + File.separator + rawUserId)
        }
    }

    if (!rawSecondaryStoragesStr.isNullOrEmpty()) {
        val rawSecondaryStorages = rawSecondaryStoragesStr
            .split(File.pathSeparator.toRegex()).dropLastWhile(String::isEmpty).toTypedArray()
        Collections.addAll(paths, *rawSecondaryStorages)
    }
    return paths.map { it.trimEnd('/') }.toTypedArray()
}

fun Context.getHumanReadablePath(path: String): String {
    return getString(
        when (path) {
            "/" -> R.string.root
            internalStoragePath -> R.string.internal
            otgPath -> R.string.usb
            else -> R.string.sd_card
        }
    )
}

fun Context.humanizePath(path: String): String {
    val trimmedPath = path.trimEnd('/')
    val basePath = path.getBasePath(this)
    return when (basePath) {
        "/" -> "${getHumanReadablePath(basePath)}$trimmedPath"
        else -> trimmedPath.replaceFirst(basePath, getHumanReadablePath(basePath))
    }
}

fun Context.getInternalStoragePath() =
    if (File("/storage/emulated/0").exists()) "/storage/emulated/0" else Environment.getExternalStorageDirectory().absolutePath.trimEnd('/')

fun Context.isPathOnSD(path: String) = sdCardPath.isNotEmpty() && path.startsWith(sdCardPath)

fun Context.isPathOnOTG(path: String) = otgPath.isNotEmpty() && path.startsWith(otgPath)

fun Context.isPathOnInternalStorage(path: String) = internalStoragePath.isNotEmpty() && path.startsWith(internalStoragePath)

fun Context.getSAFOnlyDirs(): List<String> {
    return DIRS_ACCESSIBLE_ONLY_WITH_SAF.map { "$internalStoragePath$it" } +
        DIRS_ACCESSIBLE_ONLY_WITH_SAF.map { "$sdCardPath$it" }
}

fun Context.isSAFOnlyRoot(path: String): Boolean {
    return getSAFOnlyDirs().any { "${path.trimEnd('/')}/".startsWith(it) }
}

fun Context.isRestrictedSAFOnlyRoot(path: String): Boolean {
    return isRPlus() && isSAFOnlyRoot(path)
}

// no need to use DocumentFile if an SD card is set as the default storage
fun Context.needsStupidWritePermissions(path: String) = (!isRPlus() && isPathOnSD(path) && !isSDCardSetAsDefaultStorage()) || isPathOnOTG(path)

fun Context.isSDCardSetAsDefaultStorage() = sdCardPath.isNotEmpty() && Environment.getExternalStorageDirectory().absolutePath.equals(sdCardPath, true)

fun Context.hasProperStoredTreeUri(isOTG: Boolean): Boolean {
    val uri = if (isOTG) baseConfig.OTGTreeUri else baseConfig.sdTreeUri
    val hasProperUri = contentResolver.persistedUriPermissions.any { it.uri.toString() == uri }
    if (!hasProperUri) {
        if (isOTG) {
            baseConfig.OTGTreeUri = ""
        } else {
            baseConfig.sdTreeUri = ""
        }
    }
    return hasProperUri
}

fun Context.hasProperStoredAndroidTreeUri(path: String): Boolean {
    val uri = getAndroidTreeUri(path)
    val hasProperUri = contentResolver.persistedUriPermissions.any { it.uri.toString() == uri }
    if (!hasProperUri) {
        storeAndroidTreeUri(path, "")
    }
    return hasProperUri
}

fun Context.getAndroidTreeUri(path: String): String {
    return when {
        isPathOnOTG(path) -> if (isAndroidDataDir(path)) baseConfig.otgAndroidDataTreeUri else baseConfig.otgAndroidObbTreeUri
        isPathOnSD(path) -> if (isAndroidDataDir(path)) baseConfig.sdAndroidDataTreeUri else baseConfig.sdAndroidObbTreeUri
        else -> if (isAndroidDataDir(path)) baseConfig.primaryAndroidDataTreeUri else baseConfig.primaryAndroidObbTreeUri
    }
}

fun isAndroidDataDir(path: String): Boolean {
    val resolvedPath = "${path.trimEnd('/')}/"
    return resolvedPath.contains(ANDROID_DATA_DIR)
}

fun Context.storeAndroidTreeUri(path: String, treeUri: String) {
    return when {
        isPathOnOTG(path) -> if (isAndroidDataDir(path)) baseConfig.otgAndroidDataTreeUri = treeUri else baseConfig.otgAndroidObbTreeUri = treeUri
        isPathOnSD(path) -> if (isAndroidDataDir(path)) baseConfig.sdAndroidDataTreeUri = treeUri else baseConfig.sdAndroidObbTreeUri = treeUri
        else -> if (isAndroidDataDir(path)) baseConfig.primaryAndroidDataTreeUri = treeUri else baseConfig.primaryAndroidObbTreeUri = treeUri
    }
}

fun Context.getSAFStorageId(fullPath: String): String {
    return if (fullPath.startsWith('/')) {
        when {
            fullPath.startsWith(internalStoragePath) -> "primary"
            else -> fullPath.substringAfter("/storage/", "").substringBefore('/')
        }
    } else {
        fullPath.substringBefore(':', "").substringAfterLast('/')
    }
}

fun Context.createDocumentUriFromRootTree(fullPath: String): Uri {
    val storageId = getSAFStorageId(fullPath)

    val relativePath = when {
        fullPath.startsWith(internalStoragePath) -> fullPath.substring(internalStoragePath.length).trim('/')
        else -> fullPath.substringAfter(storageId).trim('/')
    }

    val treeUri = DocumentsContract.buildTreeDocumentUri(EXTERNAL_STORAGE_PROVIDER_AUTHORITY, "$storageId:")
    val documentId = "${storageId}:$relativePath"
    return DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
}

fun Context.createAndroidDataOrObbPath(fullPath: String): String {
    return if (isAndroidDataDir(fullPath)) {
        fullPath.getBasePath(this).trimEnd('/').plus(ANDROID_DATA_DIR)
    } else {
        fullPath.getBasePath(this).trimEnd('/').plus(ANDROID_OBB_DIR)
    }
}

fun Context.createAndroidDataOrObbUri(fullPath: String): Uri {
    val path = createAndroidDataOrObbPath(fullPath)
    return createDocumentUriFromRootTree(path)
}

fun Context.getStorageRootIdForAndroidDir(path: String) =
    getAndroidTreeUri(path).removeSuffix(if (isAndroidDataDir(path)) "%3AAndroid%2Fdata" else "%3AAndroid%2Fobb").substringAfterLast('/').trimEnd('/')

fun Context.isAStorageRootFolder(path: String): Boolean {
    val trimmed = path.trimEnd('/')
    return trimmed.isEmpty() || trimmed.equals(internalStoragePath, true) || trimmed.equals(sdCardPath, true) || trimmed.equals(otgPath, true)
}

fun Context.getMyFileUri(file: File): Uri {
    return if (isNougatPlus()) {
        FileProvider.getUriForFile(this, "$packageName.provider", file)
    } else {
        Uri.fromFile(file)
    }
}

fun Context.tryFastDocumentDelete(path: String, allowDeleteFolder: Boolean): Boolean {
    val document = getFastDocumentFile(path)
    return if (document?.isFile == true || allowDeleteFolder) {
        try {
            DocumentsContract.deleteDocument(contentResolver, document?.uri!!)
        } catch (e: Exception) {
            false
        }
    } else {
        false
    }
}

fun Context.getFastDocumentFile(path: String): DocumentFile? {
    if (isPathOnOTG(path)) {
        return getOTGFastDocumentFile(path)
    }

    if (baseConfig.sdCardPath.isEmpty()) {
        return null
    }

    val relativePath = Uri.encode(path.substring(baseConfig.sdCardPath.length).trim('/'))
    val externalPathPart = baseConfig.sdCardPath.split("/").lastOrNull(String::isNotEmpty)?.trim('/') ?: return null
    val fullUri = "${baseConfig.sdTreeUri}/document/$externalPathPart%3A$relativePath"
    return DocumentFile.fromSingleUri(this, Uri.parse(fullUri))
}

fun Context.getOTGFastDocumentFile(path: String, otgPathToUse: String? = null): DocumentFile? {
    if (baseConfig.OTGTreeUri.isEmpty()) {
        return null
    }

    val otgPath = otgPathToUse ?: baseConfig.OTGPath
    if (baseConfig.OTGPartition.isEmpty()) {
        baseConfig.OTGPartition = baseConfig.OTGTreeUri.removeSuffix("%3A").substringAfterLast('/').trimEnd('/')
        updateOTGPathFromPartition()
    }

    val relativePath = Uri.encode(path.substring(otgPath.length).trim('/'))
    val fullUri = "${baseConfig.OTGTreeUri}/document/${baseConfig.OTGPartition}%3A$relativePath"
    return DocumentFile.fromSingleUri(this, Uri.parse(fullUri))
}

fun Context.getDocumentFile(path: String): DocumentFile? {
    val isOTG = isPathOnOTG(path)
    var relativePath = path.substring(if (isOTG) otgPath.length else sdCardPath.length)
    if (relativePath.startsWith(File.separator)) {
        relativePath = relativePath.substring(1)
    }

    return try {
        val treeUri = Uri.parse(if (isOTG) baseConfig.OTGTreeUri else baseConfig.sdTreeUri)
        var document = DocumentFile.fromTreeUri(applicationContext, treeUri)
        val parts = relativePath.split("/").filter { it.isNotEmpty() }
        for (part in parts) {
            document = document?.findFile(part)
        }
        document
    } catch (ignored: Exception) {
        null
    }
}

fun Context.getSomeDocumentFile(path: String) = getFastDocumentFile(path) ?: getDocumentFile(path)

fun Context.scanFileRecursively(file: File, callback: (() -> Unit)? = null) {
    scanFilesRecursively(arrayListOf(file), callback)
}

fun Context.scanPathRecursively(path: String, callback: (() -> Unit)? = null) {
    scanPathsRecursively(arrayListOf(path), callback)
}

fun Context.scanFilesRecursively(files: List<File>, callback: (() -> Unit)? = null) {
    val allPaths = ArrayList<String>()
    for (file in files) {
        allPaths.addAll(getPaths(file))
    }
    rescanPaths(allPaths, callback)
}

fun Context.scanPathsRecursively(paths: List<String>, callback: (() -> Unit)? = null) {
    val allPaths = ArrayList<String>()
    for (path in paths) {
        allPaths.addAll(getPaths(File(path)))
    }
    rescanPaths(allPaths, callback)
}

fun Context.rescanPath(path: String, callback: (() -> Unit)? = null) {
    rescanPaths(arrayListOf(path), callback)
}

// avoid calling this multiple times in row, it can delete whole folder contents
fun Context.rescanPaths(paths: List<String>, callback: (() -> Unit)? = null) {
    if (paths.isEmpty()) {
        callback?.invoke()
        return
    }

    // Azu 相簿（12/25，azu27 審查）：
    // - 只用 MediaScannerConnection 掃一次、等它回呼。原本同時發 ACTION_MEDIA_SCANNER_SCAN_FILE 廣播，那次掃描沒有回呼，
    //   可能在拍攝時間寫回之後才到，把剛寫回的值又蓋掉。
    // - 掃描前記下媒體庫的拍攝時間、掃完放回原本的值並讀回確認（EXIF 沒寫時區時 Android 9 掃描會差 8 小時，見 AzuTakenKeep）。
    // - 查媒體庫不在主執行緒做：整段搬到背景，callback 跟原本一樣在掃描的執行緒上呼叫。
    val app = applicationContext
    val list = paths.toList()
    org.fossify.commons.helpers.ensureBackgroundThread {
        val takenBefore = org.fossify.commons.helpers.AzuTakenKeep.beforeScan(app, list)
        val left = java.util.concurrent.atomic.AtomicInteger(list.size)
        MediaScannerConnection.scanFile(app, list.toTypedArray(), null) { _, _ ->
            if (left.decrementAndGet() == 0) {
                org.fossify.commons.helpers.AzuTakenKeep.afterScan(app, list, takenBefore)
                callback?.invoke()
            }
        }
    }
}

fun getPaths(file: File): ArrayList<String> {
    val paths = arrayListOf<String>(file.absolutePath)
    if (file.isDirectory) {
        val files = file.listFiles() ?: return paths
        for (curFile in files) {
            paths.addAll(getPaths(curFile))
        }
    }
    return paths
}

fun Context.getFileUri(path: String) = when {
    path.isImageSlow() -> Images.Media.EXTERNAL_CONTENT_URI
    path.isVideoSlow() -> Video.Media.EXTERNAL_CONTENT_URI
    path.isAudioSlow() -> Audio.Media.EXTERNAL_CONTENT_URI
    else -> Files.getContentUri("external")
}

// these functions update the mediastore instantly, MediaScannerConnection.scanFileRecursively takes some time to really get applied
fun Context.deleteFromMediaStore(path: String, callback: ((needsRescan: Boolean) -> Unit)? = null) {
    if (getIsPathDirectory(path)) {
        callback?.invoke(false)
        return
    }

    ensureBackgroundThread {
        try {
            // azu27 第六輪（Codex 第 6 項）：這個路徑上現在又有檔案了（還原了同名照片、別的 App 建了同名檔）就不刪那筆：
            // Android 11 以上刪媒體庫的紀錄會連那個路徑上的檔案一起刪（刪到的是那張新照片）。改成重新掃描，讓紀錄對上現在的檔案
            if (getDoesFilePathExist(path)) {
                rescanPaths(arrayListOf(path))
                callback?.invoke(false)
                return@ensureBackgroundThread
            }
            val where = "${MediaColumns.DATA} = ?"
            val args = arrayOf(path)
            val needsRescan = contentResolver.delete(getFileUri(path), where, args) != 1
            callback?.invoke(needsRescan)
        } catch (ignored: Exception) {
            callback?.invoke(true)
        }
    }
}

/**
 * Azu 相簿：改名後把舊檔名從系統媒體庫拿掉。
 * Android 11 以上，刪媒體庫的紀錄會連那個路徑上的檔案一起刪。批次改名時，舊檔名可能已經被同一批的另一張照片拿去用了
 * （實測：同一個格式連續改名三次，六張變五張，少的那張不在回收桶）。
 * 所以那個路徑現在有檔案就不刪，改成重新掃描，讓紀錄對上現在的檔案。
 */
fun Context.azuDeleteStaleFromMediaStore(path: String) {
    if (File(path).exists()) {
        rescanPaths(arrayListOf(path))
    } else {
        deleteFromMediaStore(path)
    }
}

/**
 * Azu 相簿 12/30 走查：Android 8～10 資料夾改名後，把媒體庫裡舊資料夾底下的紀錄搬到新路徑（見 AzuDirMove）。
 * 系統只改了資料夾自己那一筆，裡面的照片原本一直留在舊路徑。在背景執行緒叫；Android 11 以上系統自己會改，不做。
 */
fun Context.azuMoveDirChildrenInMediaStore(oldDir: String, newDir: String) {
    if (isRPlus() || oldDir.equals(newDir, ignoreCase = true)) return
    try {
        val uri = Files.getContentUri("external")
        fun rowsUnder(dir: String): List<Pair<Long, String>> {
            val out = ArrayList<Pair<Long, String>>()
            contentResolver.query(
                uri, arrayOf(MediaColumns._ID, MediaColumns.DATA), "${MediaColumns.DATA} LIKE ? ESCAPE '\\'", arrayOf(AzuDirMove.likeChildren(dir)), null
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    out.add(c.getLong(0) to path)
                }
            }
            return out
        }

        val rows = rowsUnder(oldDir)
        if (rows.isEmpty()) return
        val listed = rowsUnder(newDir).mapTo(HashSet()) { it.second }
        AzuDirMove.plan(rows, oldDir, newDir, listed) { File(it).exists() }.forEach { action ->
            try {
                when (action) {
                    is AzuDirMove.Action.Move -> contentResolver.update(
                        ContentUris.withAppendedId(uri, action.id), ContentValues().apply { put(MediaColumns.DATA, action.newPath) }, null, null
                    )

                    is AzuDirMove.Action.Drop -> contentResolver.delete(ContentUris.withAppendedId(uri, action.id), null, null)
                }
            } catch (ignored: Exception) {
            }
        }
    } catch (ignored: Exception) {
    }
}

fun Context.rescanAndDeletePath(path: String, callback: () -> Unit) {
    val SCAN_FILE_MAX_DURATION = 1000L
    val scanFileHandler = Handler(Looper.getMainLooper())
    // azu27 第五輪（Codex 第 18 項）：逾時和掃描完成只算一次（掃描超過 1 秒時原本會回報兩次「刪好了」）
    val done = java.util.concurrent.atomic.AtomicBoolean(false)
    scanFileHandler.postDelayed({
        if (done.compareAndSet(false, true)) callback()
    }, SCAN_FILE_MAX_DURATION)

    MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null) { scannedPath, uri ->
        scanFileHandler.removeCallbacksAndMessages(null)
        try {
            // azu27 第六輪（Codex 第 6 項）：掃描可能很晚才回來，這時同一路徑可能已經有一張新照片（還原、別的 App 建的）：
            // 回來的網址就是那張新照片的，刪了會連檔案一起刪。路徑上現在有檔案就不刪（掃描已經讓紀錄對上它了）
            if (uri != null && !getDoesFilePathExist(scannedPath ?: path)) applicationContext.contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
        }
        if (done.compareAndSet(false, true)) callback()
    }
}

fun Context.updateInMediaStore(oldPath: String, newPath: String) {
    ensureBackgroundThread {
        updateInMediaStoreSync(oldPath, newPath)
    }
}

/** Azu 相簿（12/25）：同步版（改名時要先改好媒體庫的路徑，再掃描、放回拍攝時間；背景執行緒呼叫） */
fun Context.updateInMediaStoreSync(oldPath: String, newPath: String) {
    run {
        val values = ContentValues().apply {
            put(MediaColumns.DATA, newPath)
            put(MediaColumns.DISPLAY_NAME, newPath.getFilenameFromPath())
            put(MediaColumns.TITLE, newPath.getFilenameFromPath())
        }
        val uri = getFileUri(oldPath)
        val selection = "${MediaColumns.DATA} = ?"
        val selectionArgs = arrayOf(oldPath)

        try {
            contentResolver.update(uri, values, selection, selectionArgs)
        } catch (ignored: Exception) {
        }
    }
}

fun Context.updateLastModified(path: String, lastModified: Long) {
    val values = ContentValues().apply {
        put(MediaColumns.DATE_MODIFIED, lastModified / 1000)
    }
    File(path).setLastModified(lastModified)
    // Azu 相簿（azu27 第九輪，Android 8 模擬器實測）：這裡只改修改時間。原本一律照類型選網址（圖片就是「圖片」網址），
    // Android 8 的媒體庫會因此自己把拍攝時間改成「修改時間 × 1000」。Android 8～10 改走「檔案」網址，拍攝時間不動
    // （見 AzuTakenKeep.modifiedOnlyViaFiles）
    val uri = if (AzuTakenKeep.modifiedOnlyViaFiles()) Files.getContentUri("external") else getFileUri(path)
    val selection = "${MediaColumns.DATA} = ?"
    val selectionArgs = arrayOf(path)

    try {
        contentResolver.update(uri, values, selection, selectionArgs)
    } catch (ignored: Exception) {
    }
}

fun Context.getOTGItems(path: String, shouldShowHidden: Boolean, getProperFileSize: Boolean, callback: (ArrayList<FileDirItem>) -> Unit) {
    val items = ArrayList<FileDirItem>()
    val OTGTreeUri = baseConfig.OTGTreeUri
    var rootUri = try {
        DocumentFile.fromTreeUri(applicationContext, Uri.parse(OTGTreeUri))
    } catch (e: Exception) {
        showErrorToast(e)
        baseConfig.OTGPath = ""
        baseConfig.OTGTreeUri = ""
        baseConfig.OTGPartition = ""
        null
    }

    if (rootUri == null) {
        callback(items)
        return
    }

    val parts = path.split("/").dropLastWhile { it.isEmpty() }
    for (part in parts) {
        if (path == otgPath) {
            break
        }

        if (part == "otg:" || part == "") {
            continue
        }

        val file = rootUri!!.findFile(part)
        if (file != null) {
            rootUri = file
        }
    }

    val files = rootUri!!.listFiles().filter { it.exists() }

    val basePath = "${baseConfig.OTGTreeUri}/document/${baseConfig.OTGPartition}%3A"
    for (file in files) {
        val name = file.name ?: continue
        if (!shouldShowHidden && name.startsWith(".")) {
            continue
        }

        val isDirectory = file.isDirectory
        val filePath = file.uri.toString().substring(basePath.length)
        val decodedPath = otgPath + "/" + URLDecoder.decode(filePath, "UTF-8")
        val fileSize = when {
            getProperFileSize -> file.getItemSize(shouldShowHidden)
            isDirectory -> 0L
            else -> file.length()
        }

        val childrenCount = if (isDirectory) {
            file.listFiles().size
        } else {
            0
        }

        val lastModified = file.lastModified()
        val fileDirItem = FileDirItem(decodedPath, name, isDirectory, childrenCount, fileSize, lastModified)
        items.add(fileDirItem)
    }

    callback(items)
}

@RequiresApi(Build.VERSION_CODES.O)
fun Context.getAndroidSAFFileItems(path: String, shouldShowHidden: Boolean, getProperFileSize: Boolean = true, callback: (ArrayList<FileDirItem>) -> Unit) {
    val items = ArrayList<FileDirItem>()
    val rootDocId = getStorageRootIdForAndroidDir(path)
    val treeUri = getAndroidTreeUri(path).toUri()
    val documentId = createAndroidSAFDocumentId(path)
    val childrenUri = try {
        DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
    } catch (e: Exception) {
        showErrorToast(e)
        storeAndroidTreeUri(path, "")
        null
    }

    if (childrenUri == null) {
        callback(items)
        return
    }

    val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED)
    try {
        val rawCursor = contentResolver.query(childrenUri, projection, null, null)!!
        val cursor = ExternalStorageProviderHack.transformQueryResult(rootDocId, childrenUri, rawCursor)
        cursor.use {
            if (cursor.moveToFirst()) {
                do {
                    val docId = cursor.getStringValue(Document.COLUMN_DOCUMENT_ID)
                    val name = cursor.getStringValue(Document.COLUMN_DISPLAY_NAME)
                    val mimeType = cursor.getStringValue(Document.COLUMN_MIME_TYPE)
                    val lastModified = cursor.getLongValue(Document.COLUMN_LAST_MODIFIED)
                    val isDirectory = mimeType == Document.MIME_TYPE_DIR
                    val filePath = docId.substring("${getStorageRootIdForAndroidDir(path)}:".length)
                    if (!shouldShowHidden && name.startsWith(".")) {
                        continue
                    }

                    val decodedPath = path.getBasePath(this) + "/" + URLDecoder.decode(filePath, "UTF-8")
                    val fileSize = when {
                        getProperFileSize -> getFileSize(treeUri, docId)
                        isDirectory -> 0L
                        else -> getFileSize(treeUri, docId)
                    }

                    val childrenCount = if (isDirectory) {
                        getDirectChildrenCount(rootDocId, treeUri, docId, shouldShowHidden)
                    } else {
                        0
                    }

                    val fileDirItem = FileDirItem(decodedPath, name, isDirectory, childrenCount, fileSize, lastModified)
                    items.add(fileDirItem)
                } while (cursor.moveToNext())
            }
        }
    } catch (e: Exception) {
        showErrorToast(e)
    }
    callback(items)
}

fun Context.getDirectChildrenCount(rootDocId: String, treeUri: Uri, documentId: String, shouldShowHidden: Boolean): Int {
    return try {
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val rawCursor = contentResolver.query(childrenUri, projection, null, null, null)!!
        val cursor = ExternalStorageProviderHack.transformQueryResult(rootDocId, childrenUri, rawCursor)
        if (shouldShowHidden) {
            cursor.count
        } else {
            var count = 0
            cursor.use {
                while (cursor.moveToNext()) {
                    val docId = cursor.getStringValue(Document.COLUMN_DOCUMENT_ID)
                    if (!docId.getFilenameFromPath().startsWith('.') || shouldShowHidden) {
                        count++
                    }
                }
            }
            count
        }
    } catch (e: Exception) {
        0
    }
}

fun Context.getProperChildrenCount(rootDocId: String, treeUri: Uri, documentId: String, shouldShowHidden: Boolean): Int {
    val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
    val rawCursor = contentResolver.query(childrenUri, projection, null, null, null)!!
    val cursor = ExternalStorageProviderHack.transformQueryResult(rootDocId, childrenUri, rawCursor)
    return if (cursor.count > 0) {
        var count = 0
        cursor.use {
            while (cursor.moveToNext()) {
                val docId = cursor.getStringValue(Document.COLUMN_DOCUMENT_ID)
                val mimeType = cursor.getStringValue(Document.COLUMN_MIME_TYPE)
                if (mimeType == Document.MIME_TYPE_DIR) {
                    count++
                    count += getProperChildrenCount(rootDocId, treeUri, docId, shouldShowHidden)
                } else if (!docId.getFilenameFromPath().startsWith('.') || shouldShowHidden) {
                    count++
                }
            }
        }
        count
    } else {
        1
    }
}

fun Context.getFileSize(treeUri: Uri, documentId: String): Long {
    val projection = arrayOf(Document.COLUMN_SIZE)
    val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
    return contentResolver.query(documentUri, projection, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            cursor.getLongValue(Document.COLUMN_SIZE)
        } else {
            0L
        }
    } ?: 0L
}

fun Context.createAndroidSAFDocumentId(path: String): String {
    val basePath = path.getBasePath(this)
    val relativePath = path.substring(basePath.length).trim('/')
    val storageId = getStorageRootIdForAndroidDir(path)
    return "$storageId:$relativePath"
}


fun Context.getAndroidSAFUri(path: String): Uri {
    val treeUri = getAndroidTreeUri(path).toUri()
    val documentId = createAndroidSAFDocumentId(path)
    return DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
}

fun Context.getAndroidSAFDocument(path: String): DocumentFile? {
    val basePath = path.getBasePath(this)
    val androidPath = File(basePath, "Android").path
    var relativePath = path.substring(androidPath.length)
    if (relativePath.startsWith(File.separator)) {
        relativePath = relativePath.substring(1)
    }

    return try {
        val treeUri = getAndroidTreeUri(path).toUri()
        var document = DocumentFile.fromTreeUri(applicationContext, treeUri)
        val parts = relativePath.split("/").filter { it.isNotEmpty() }
        for (part in parts) {
            document = document?.findFile(part)
        }
        document
    } catch (ignored: Exception) {
        null
    }
}

fun Context.getSomeAndroidSAFDocument(path: String): DocumentFile? = getFastAndroidSAFDocument(path) ?: getAndroidSAFDocument(path)

fun Context.getFastAndroidSAFDocument(path: String): DocumentFile? {
    val treeUri = getAndroidTreeUri(path)
    if (treeUri.isEmpty()) {
        return null
    }

    val uri = getAndroidSAFUri(path)
    return DocumentFile.fromSingleUri(this, uri)
}

fun Context.getAndroidSAFChildrenUri(path: String): Uri {
    val treeUri = getAndroidTreeUri(path).toUri()
    val documentId = createAndroidSAFDocumentId(path)
    return DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
}

fun Context.createAndroidSAFDirectory(path: String): Boolean {
    return try {
        val treeUri = getAndroidTreeUri(path).toUri()
        val parentPath = path.getParentPath()
        if (!getDoesFilePathExist(parentPath)) {
            createAndroidSAFDirectory(parentPath)
        }
        val documentId = createAndroidSAFDocumentId(parentPath)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        DocumentsContract.createDocument(contentResolver, parentUri, Document.MIME_TYPE_DIR, path.getFilenameFromPath()) != null
    } catch (e: IllegalStateException) {
        showErrorToast(e)
        false
    }
}

fun Context.createAndroidSAFFile(path: String): Boolean {
    return try {
        val treeUri = getAndroidTreeUri(path).toUri()
        val parentPath = path.getParentPath()
        if (!getDoesFilePathExist(parentPath)) {
            createAndroidSAFDirectory(parentPath)
        }

        val documentId = createAndroidSAFDocumentId(path.getParentPath())
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        DocumentsContract.createDocument(contentResolver, parentUri, path.getMimeType(), path.getFilenameFromPath()) != null
    } catch (e: IllegalStateException) {
        showErrorToast(e)
        false
    }
}

fun Context.renameAndroidSAFDocument(oldPath: String, newPath: String): Boolean {
    return try {
        val treeUri = getAndroidTreeUri(oldPath).toUri()
        val documentId = createAndroidSAFDocumentId(oldPath)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        DocumentsContract.renameDocument(contentResolver, parentUri, newPath.getFilenameFromPath()) != null
    } catch (e: IllegalStateException) {
        showErrorToast(e)
        false
    }
}

fun Context.getAndroidSAFFileSize(path: String): Long {
    val treeUri = getAndroidTreeUri(path).toUri()
    val documentId = createAndroidSAFDocumentId(path)
    return getFileSize(treeUri, documentId)
}

fun Context.getAndroidSAFFileCount(path: String, countHidden: Boolean): Int {
    val treeUri = getAndroidTreeUri(path).toUri()
    if (treeUri == Uri.EMPTY) {
        return 0
    }

    val documentId = createAndroidSAFDocumentId(path)
    val rootDocId = getStorageRootIdForAndroidDir(path)
    return getProperChildrenCount(rootDocId, treeUri, documentId, countHidden)
}

fun Context.getAndroidSAFDirectChildrenCount(path: String, countHidden: Boolean): Int {
    val treeUri = getAndroidTreeUri(path).toUri()
    if (treeUri == Uri.EMPTY) {
        return 0
    }

    val documentId = createAndroidSAFDocumentId(path)
    val rootDocId = getStorageRootIdForAndroidDir(path)
    return getDirectChildrenCount(rootDocId, treeUri, documentId, countHidden)
}

fun Context.getAndroidSAFLastModified(path: String): Long {
    val treeUri = getAndroidTreeUri(path).toUri()
    if (treeUri == Uri.EMPTY) {
        return 0L
    }

    val documentId = createAndroidSAFDocumentId(path)
    val projection = arrayOf(Document.COLUMN_LAST_MODIFIED)
    val documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
    return contentResolver.query(documentUri, projection, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            cursor.getLongValue(Document.COLUMN_LAST_MODIFIED)
        } else {
            0L
        }
    } ?: 0L
}

fun Context.deleteAndroidSAFDirectory(path: String, allowDeleteFolder: Boolean = false, callback: ((wasSuccess: Boolean) -> Unit)? = null) {
    val treeUri = getAndroidTreeUri(path).toUri()
    val documentId = createAndroidSAFDocumentId(path)
    try {
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        val document = DocumentFile.fromSingleUri(this, uri)
        val fileDeleted = (document!!.isFile || allowDeleteFolder) && DocumentsContract.deleteDocument(applicationContext.contentResolver, document.uri)
        callback?.invoke(fileDeleted)
    } catch (e: Exception) {
        showErrorToast(e)
        callback?.invoke(false)
        storeAndroidTreeUri(path, "")
    }
}

fun Context.trySAFFileDelete(fileDirItem: FileDirItem, allowDeleteFolder: Boolean = false, callback: ((wasSuccess: Boolean) -> Unit)? = null) {
    var fileDeleted = tryFastDocumentDelete(fileDirItem.path, allowDeleteFolder)
    if (!fileDeleted) {
        val document = getDocumentFile(fileDirItem.path)
        if (document != null && (fileDirItem.isDirectory == document.isDirectory)) {
            try {
                fileDeleted = (document.isFile || allowDeleteFolder) && DocumentsContract.deleteDocument(applicationContext.contentResolver, document.uri)
            } catch (ignored: Exception) {
                baseConfig.sdTreeUri = ""
                baseConfig.sdCardPath = ""
            }
        }
    }

    if (fileDeleted) {
        deleteFromMediaStore(fileDirItem.path)
        callback?.invoke(true)
    } else {
        // azu27 第五輪（Codex 第 18 項）：沒刪掉也要回報，等結果的地方才不會一直等
        callback?.invoke(false)
    }
}

fun Context.getFileInputStreamSync(path: String): InputStream? {
    return when {
        isRestrictedSAFOnlyRoot(path) -> {
            val uri = getAndroidSAFUri(path)
            applicationContext.contentResolver.openInputStream(uri)
        }

        isAccessibleWithSAFSdk30(path) -> {
            try {
                FileInputStream(File(path))
            } catch (e: Exception) {
                val uri = createDocumentUriUsingFirstParentTreeUri(path)
                applicationContext.contentResolver.openInputStream(uri)
            }
        }

        isPathOnOTG(path) -> {
            val fileDocument = getSomeDocumentFile(path)
            applicationContext.contentResolver.openInputStream(fileDocument?.uri!!)
        }

        else -> FileInputStream(File(path))
    }
}

fun Context.updateOTGPathFromPartition() {
    val otgPath = "/storage/${baseConfig.OTGPartition}"
    baseConfig.OTGPath = if (getOTGFastDocumentFile(otgPath, otgPath)?.exists() == true) {
        "/storage/${baseConfig.OTGPartition}"
    } else {
        "/mnt/media_rw/${baseConfig.OTGPartition}"
    }
}

fun Context.getDoesFilePathExist(path: String, otgPathToUse: String? = null): Boolean {
    val otgPath = otgPathToUse ?: baseConfig.OTGPath
    return when {
        isRestrictedSAFOnlyRoot(path) -> getFastAndroidSAFDocument(path)?.exists() ?: false
        otgPath.isNotEmpty() && path.startsWith(otgPath) -> getOTGFastDocumentFile(path)?.exists() ?: false
        else -> File(path).exists()
    }
}

fun Context.getIsPathDirectory(path: String): Boolean {
    return when {
        isRestrictedSAFOnlyRoot(path) -> getFastAndroidSAFDocument(path)?.isDirectory ?: false
        isPathOnOTG(path) -> getOTGFastDocumentFile(path)?.isDirectory ?: false
        else -> File(path).isDirectory
    }
}

fun Context.getFolderLastModifieds(folder: String): HashMap<String, Long> {
    val lastModifieds = HashMap<String, Long>()
    val projection = arrayOf(
        Images.Media.DISPLAY_NAME,
        Images.Media.DATE_MODIFIED
    )

    val uri = Files.getContentUri("external")
    val selection = "${Images.Media.DATA} LIKE ? AND ${Images.Media.DATA} NOT LIKE ? AND ${Images.Media.MIME_TYPE} IS NOT NULL" // avoid selecting folders
    val selectionArgs = arrayOf("$folder/%", "$folder/%/%")

    try {
        val cursor = contentResolver.query(uri, projection, selection, selectionArgs, null)
        cursor?.use {
            if (cursor.moveToFirst()) {
                do {
                    try {
                        val lastModified = cursor.getLongValue(Images.Media.DATE_MODIFIED) * 1000
                        if (lastModified != 0L) {
                            val name = cursor.getStringValue(Images.Media.DISPLAY_NAME)
                            lastModifieds["$folder/$name"] = lastModified
                        }
                    } catch (e: Exception) {
                    }
                } while (cursor.moveToNext())
            }
        }
    } catch (e: Exception) {
    }

    return lastModifieds
}

// avoid these being set as SD card paths
private val physicalPaths = arrayListOf(
    "/storage/sdcard1", // Motorola Xoom
    "/storage/extsdcard", // Samsung SGS3
    "/storage/sdcard0/external_sdcard", // User request
    "/mnt/extsdcard", "/mnt/sdcard/external_sd", // Samsung galaxy family
    "/mnt/external_sd", "/mnt/media_rw/sdcard1", // 4.4.2 on CyanogenMod S3
    "/removable/microsd", // Asus transformer prime
    "/mnt/emmc", "/storage/external_SD", // LG
    "/storage/ext_sd", // HTC One Max
    "/storage/removable/sdcard1", // Sony Xperia Z1
    "/data/sdext", "/data/sdext2", "/data/sdext3", "/data/sdext4", "/sdcard1", // Sony Xperia Z
    "/sdcard2", // HTC One M8s
    "/storage/usbdisk0",
    "/storage/usbdisk1",
    "/storage/usbdisk2"
)

// Convert paths like /storage/emulated/0/Pictures/Screenshots/first.jpg to content://media/external/images/media/131799
// so that we can refer to the file in the MediaStore.
// If we found no mediastore uri for a given file, do not return its path either to avoid some mismatching
// azu27 審查（Codex 第 18 項）：原本每次都把整個媒體庫（可能十萬筆）的路徑和 _ID 查出來，再拿選到的每一張逐筆比（n × m）。
// 改成先只查選到的路徑（每批 500 個，路徑欄位有索引）；只有大小寫不同、查不到的，才照舊掃一次整個媒體庫，用小寫對照表比（n + m）
fun Context.getUrisPathsFromFileDirItems(fileDirItems: List<FileDirItem>): Pair<ArrayList<String>, ArrayList<Uri>> {
    val fileUris = ArrayList<Uri>()
    val successfulFilePaths = ArrayList<String>()
    val filePaths = fileDirItems.map { it.path }
    val exact = queryMediaStoreIds(this, filePaths)
    val missing = filePaths.filter { !exact.containsKey(it) }
    val ignoringCase = if (missing.isEmpty()) emptyMap() else matchMediaStoreIdsIgnoringCase(getMediaStoreIds(this), missing)
    filePaths.forEach { path ->
        val id = exact[path]
        val matches = if (id != null) listOf(path to id) else ignoringCase[path.lowercase()].orEmpty()
        for ((filePath, mediaStoreId) in matches) {
            val baseUri = getFileUri(filePath)
            val uri = ContentUris.withAppendedId(baseUri, mediaStoreId)
            fileUris.add(uri)
            successfulFilePaths.add(path)
        }
    }

    return Pair(successfulFilePaths, fileUris)
}

/** azu27 審查（Codex 第 18 項）：一次查幾個路徑（SQLite 一次最多 999 個參數） */
internal const val MEDIA_STORE_ID_CHUNK = 500

/**
 * 只查這些路徑的 _ID；查詢失敗的那批當作沒找到（呼叫的地方會再用整個媒體庫比對）。
 * [seen]：查到的每一筆都叫一次（同一個路徑查到好幾筆時，回傳的表只留得住一筆，要知道有幾筆就看這個）
 */
internal fun queryMediaStoreIds(context: Context, paths: List<String>, seen: ((path: String, id: Long) -> Unit)? = null): HashMap<String, Long> {
    val ids = HashMap<String, Long>()
    val uri = Files.getContentUri("external")
    val projection = arrayOf(Images.Media.DATA, Images.Media._ID)
    paths.distinct().chunked(MEDIA_STORE_ID_CHUNK).forEach { chunk ->
        val selection = "${Images.Media.DATA} IN (${chunk.joinToString(",") { "?" }})"
        context.queryCursor(uri, projection, selection, chunk.toTypedArray()) { cursor ->
            try {
                val id = cursor.getLongValue(Images.Media._ID)
                val path = cursor.getStringValue(Images.Media.DATA)
                if (id != 0L && path != null) {
                    ids[path] = id
                    seen?.invoke(path, id)
                }
            } catch (e: Exception) {
            }
        }
    }
    return ids
}

/**
 * azu27 第七輪（原則 3；Codex 第 4 項）：破壞性操作（送系統刪除確認）用的媒體庫編號——只接受路徑完全一樣、而且只有一筆的。
 * 查不到的、只有大小寫不同的、同一個檔查到好幾筆的，都不回傳（那一張不送，原檔留著）。
 * 搬移原本用 [getUrisPathsFromFileDirItems]：精確路徑查不到會改用不分大小寫比對，還可能一次加進好幾筆。
 */
internal fun queryExactMediaStoreIds(context: Context, paths: List<String>): Map<String, Long> {
    val rows = ArrayList<Pair<String, Long>>()
    queryMediaStoreIds(context, paths) { path, id -> rows.add(path to id) }
    return uniqueExactIds(rows, paths)
}

/**
 * [rows]：媒體庫查到的每一筆（路徑, _ID）。回傳 [wanted] 裡「路徑完全一樣、只有一筆」的那些。
 * 同一個路徑有兩筆、或另外還有只差大小寫的一筆（不分大小寫的儲存空間上是同一個檔，分不出哪一筆才對）都不算。
 */
internal fun uniqueExactIds(rows: List<Pair<String, Long>>, wanted: Collection<String>): Map<String, Long> {
    val want = wanted.toHashSet()
    val distinct = rows.toSet()
    val sameKey = HashMap<String, Int>()
    for ((path, _) in distinct) {
        val key = path.lowercase()
        sameKey[key] = (sameKey[key] ?: 0) + 1
    }
    val ids = HashMap<String, Long>()
    for ((path, id) in distinct) {
        if (path in want && sameKey[path.lowercase()] == 1) ids[path] = id
    }
    return ids
}

/**
 * 外部儲存不分大小寫，大小寫不同也算同一個檔（原本的比法）：整個媒體庫只走一遍，
 * 回傳「小寫路徑 → 媒體庫裡的原本路徑和 _ID」（同一個小寫路徑可能有好幾筆，全部都回傳，跟原本一樣）
 */
internal fun matchMediaStoreIdsIgnoringCase(all: Map<String, Long>, wanted: List<String>): Map<String, List<Pair<String, Long>>> {
    val want = wanted.mapTo(HashSet()) { it.lowercase() }
    val found = HashMap<String, ArrayList<Pair<String, Long>>>()
    for ((path, id) in all) {
        val key = path.lowercase()
        if (key in want) found.getOrPut(key) { ArrayList() }.add(path to id)
    }
    return found
}

fun getMediaStoreIds(context: Context): HashMap<String, Long> {
    val ids = HashMap<String, Long>()
    val projection = arrayOf(
        Images.Media.DATA,
        Images.Media._ID
    )

    val uri = Files.getContentUri("external")

    try {
        context.queryCursor(uri, projection) { cursor ->
            try {
                val id = cursor.getLongValue(Images.Media._ID)
                if (id != 0L) {
                    val path = cursor.getStringValue(Images.Media.DATA)
                    ids[path] = id
                }
            } catch (e: Exception) {
            }
        }
    } catch (e: Exception) {
    }

    return ids
}

fun Context.getFileUrisFromFileDirItems(fileDirItems: List<FileDirItem>): List<Uri> {
    val fileUris = getUrisPathsFromFileDirItems(fileDirItems).second
    if (fileUris.isEmpty()) {
        fileDirItems.map { fileDirItem ->
            fileUris.add(fileDirItem.assembleContentUri())
        }
    }

    return fileUris
}

fun Context.getDefaultCopyDestinationPath(showHidden: Boolean, currentPath: String): String {
    val lastCopyPath = baseConfig.lastCopyPath

    return if (getDoesFilePathExist(lastCopyPath)) {
        val isLastCopyPathVisible = !lastCopyPath.split(File.separator).any { it.startsWith(".") && it.length > 1 }

        if (showHidden || isLastCopyPathVisible) {
            lastCopyPath
        } else {
            currentPath
        }
    } else {
        currentPath
    }
}

fun Context.createDirectorySync(directory: String): Boolean {
    if (getDoesFilePathExist(directory)) {
        return true
    }

    if (needsStupidWritePermissions(directory)) {
        val documentFile = getDocumentFile(directory.getParentPath()) ?: return false
        val newDir = documentFile.createDirectory(directory.getFilenameFromPath()) ?: getDocumentFile(directory)
        return newDir != null
    }

    if (isRestrictedSAFOnlyRoot(directory)) {
        return createAndroidSAFDirectory(directory)
    }

    if (isAccessibleWithSAFSdk30(directory)) {
        return createSAFDirectorySdk30(directory)
    }

    return File(directory).mkdirs()
}

fun Context.getFileOutputStreamSync(path: String, mimeType: String, parentDocumentFile: DocumentFile? = null): OutputStream? {
    val targetFile = File(path)

    return when {
        isRestrictedSAFOnlyRoot(path) -> {
            val uri = getAndroidSAFUri(path)
            if (!getDoesFilePathExist(path)) {
                createAndroidSAFFile(path)
            }
            applicationContext.contentResolver.openOutputStream(uri, "wt")
        }

        needsStupidWritePermissions(path) -> {
            var documentFile = parentDocumentFile
            if (documentFile == null) {
                if (getDoesFilePathExist(targetFile.parentFile.absolutePath)) {
                    documentFile = getDocumentFile(targetFile.parent)
                } else {
                    documentFile = getDocumentFile(targetFile.parentFile.parent)
                    documentFile = documentFile!!.createDirectory(targetFile.parentFile.name) ?: getDocumentFile(targetFile.parentFile.absolutePath)
                }
            }

            if (documentFile == null) {
                val casualOutputStream = createCasualFileOutputStream(targetFile)
                return if (casualOutputStream == null) {
                    showFileCreateError(targetFile.parent)
                    null
                } else {
                    casualOutputStream
                }
            }

            try {
                val uri = if (getDoesFilePathExist(path)) {
                    createDocumentUriFromRootTree(path)
                } else {
                    documentFile.createFile(mimeType, path.getFilenameFromPath())!!.uri
                }
                applicationContext.contentResolver.openOutputStream(uri, "wt")
            } catch (e: Exception) {
                showErrorToast(e)
                null
            }
        }

        isAccessibleWithSAFSdk30(path) -> {
            try {
                val uri = createDocumentUriUsingFirstParentTreeUri(path)
                if (!getDoesFilePathExist(path)) {
                    createSAFFileSdk30(path)
                }
                applicationContext.contentResolver.openOutputStream(uri, "wt")
            } catch (e: Exception) {
                null
            } ?: createCasualFileOutputStream(targetFile)
        }

        else -> return createCasualFileOutputStream(targetFile)
    }
}

/**
 * Azu 相簿：複製、搬移、從回收桶還原時用來建立「新檔」。
 * Android 11 以上只給「僅媒體」權限時，原本是透過系統的文件介面建檔，這樣建出來的檔案 App 沒辦法改它的日期，
 * 搬移、還原後的照片日期就會變成「現在」。所以新檔先試著直接建立（成功的話 App 是擁有者，之後可以把日期改回原本的），
 * 不行（例如不是相片資料夾）再走原本的方式。其他情況（有所有檔案權限、舊版 Android、記憶卡）完全照舊。
 */
fun Context.azuNewFileOutputStreamSync(path: String, mimeType: String, parentDocumentFile: DocumentFile? = null): OutputStream? {
    if (isAccessibleWithSAFSdk30(path)) {
        val target = File(path)
        try {
            if (!target.exists() && target.parentFile?.isDirectory == true) {
                return FileOutputStream(target)
            }
        } catch (ignored: Exception) {
        }
    }
    return getFileOutputStreamSync(path, mimeType, parentDocumentFile)
}

/**
 * azu27 第七輪（原則 3；Codex 第 5 項）：複製、搬移建立目的檔用——只建新的，絕不打開（清空）已經在那裡的檔。
 * 原本（[azuNewFileOutputStreamSync]）先看「不存在」再開輸出，兩步中間如果冒出同名的檔，會被清空。
 * 那個名字已經有檔：丟 [AzuTransfer.TargetExists]（什麼都沒建、沒動那個檔）。建不出來回傳 null。
 * 透過系統文件介面建的（記憶卡、隨身碟、Android/data、不能直接建的資料夾）：輸出開在「剛建出來的那一份文件」上，
 * 不再照路徑找一次；系統因為撞名自動改了名字的（例如變成「a (1).jpg」），把剛建的那份空文件收掉，當成已經有同名的檔。
 */
fun Context.azuCreateNewFileOutputStreamSync(path: String, mimeType: String, parentDocumentFile: DocumentFile? = null): OutputStream? {
    val target = File(path)
    // Android 11 以上只給「僅媒體」權限：先試著直接建（成功的話 App 是擁有者，之後才改得了日期，見 azuNewFileOutputStreamSync）
    if (isAccessibleWithSAFSdk30(path) && target.parentFile?.isDirectory == true) {
        try {
            return AzuTransfer.createNew(target)
        } catch (e: AzuTransfer.TargetExists) {
            throw e
        } catch (ignored: Exception) {
            // 這個資料夾不讓直接建：往下改走系統文件介面
        }
    }
    return when {
        isRestrictedSAFOnlyRoot(path) -> {
            if (getDoesFilePathExist(path)) throw AzuTransfer.TargetExists()
            azuOpenCreatedDocument(azuCreateAndroidSAFDocument(path), path)
        }

        needsStupidWritePermissions(path) -> {
            var documentFile = parentDocumentFile
            if (documentFile == null) {
                if (getDoesFilePathExist(target.parentFile.absolutePath)) {
                    documentFile = getDocumentFile(target.parent)
                } else {
                    documentFile = getDocumentFile(target.parentFile.parent)
                    documentFile = documentFile!!.createDirectory(target.parentFile.name) ?: getDocumentFile(target.parentFile.absolutePath)
                }
            }
            if (documentFile == null) {
                return azuCreateNewCasual(target) ?: run {
                    showFileCreateError(target.parent)
                    null
                }
            }
            if (getDoesFilePathExist(path)) throw AzuTransfer.TargetExists()
            val created = try {
                documentFile.createFile(mimeType, path.getFilenameFromPath())?.uri
            } catch (e: Exception) {
                showErrorToast(e)
                null
            }
            azuOpenCreatedDocument(created, path)
        }

        isAccessibleWithSAFSdk30(path) -> {
            if (getDoesFilePathExist(path)) throw AzuTransfer.TargetExists()
            val created = try {
                azuCreateSAFDocumentSdk30(path)
            } catch (e: Exception) {
                null
            }
            azuOpenCreatedDocument(created, path) ?: azuCreateNewCasual(target)
        }

        else -> azuCreateNewCasual(target)
    }
}

/** 直接建檔（排他）：已經有同名的檔丟 [AzuTransfer.TargetExists]，建不出來回傳 null */
private fun Context.azuCreateNewCasual(target: File): OutputStream? {
    if (target.parentFile?.exists() == false) {
        target.parentFile?.mkdirs()
    }
    return try {
        AzuTransfer.createNew(target)
    } catch (e: AzuTransfer.TargetExists) {
        throw e
    } catch (e: Exception) {
        showErrorToast(e)
        null
    }
}

/**
 * 系統文件介面剛建出來的那一份文件（[created]）：名字就是要的那個才開輸出（開在這一份上，不照路徑再找）。
 * 名字被系統改掉了（撞名、或副檔名跟類型對不上）：把剛建的空文件收掉；要的名字已經有檔就丟 [AzuTransfer.TargetExists]，不然回傳 null。
 */
private fun Context.azuOpenCreatedDocument(created: Uri?, path: String): OutputStream? {
    if (created == null) return null
    val info = azuCreatedDocumentInfo(created)
    if (info.first != path.getFilenameFromPath()) {
        azuDropCreatedDocument(created, info.second)
        if (getDoesFilePathExist(path)) throw AzuTransfer.TargetExists()
        return null
    }
    return try {
        applicationContext.contentResolver.openOutputStream(created, "w")
    } catch (e: Exception) {
        azuDropCreatedDocument(created, info.second)
        null
    }
}

/** 剛建的那份文件的（名字, 大小）；查不到名字時用文件編號的最後一段當名字，還是拿不到就是 null */
private fun Context.azuCreatedDocumentInfo(uri: Uri): Pair<String?, Long?> {
    var name: String? = null
    var size: Long? = null
    try {
        contentResolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getString(0)
                size = if (cursor.isNull(1)) null else cursor.getLong(1)
            }
        }
    } catch (ignored: Exception) {
    }
    if (name == null) {
        name = try {
            DocumentsContract.getDocumentId(uri).substringAfterLast('/').substringAfterLast(':').takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }
    return name to size
}

/** 收掉剛建出來、不用了的那份文件：只收空的（查不到大小、或已經有內容的不碰） */
private fun Context.azuDropCreatedDocument(uri: Uri, size: Long?) {
    if (size != 0L) return
    try {
        DocumentsContract.deleteDocument(contentResolver, uri)
    } catch (ignored: Exception) {
    }
}

/** 同 [createAndroidSAFFile]，回傳剛建出來的那份文件（建不出來是 null） */
internal fun Context.azuCreateAndroidSAFDocument(path: String): Uri? {
    return try {
        val treeUri = getAndroidTreeUri(path).toUri()
        val parentPath = path.getParentPath()
        if (!getDoesFilePathExist(parentPath)) {
            createAndroidSAFDirectory(parentPath)
        }

        val documentId = createAndroidSAFDocumentId(path.getParentPath())
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
        DocumentsContract.createDocument(contentResolver, parentUri, path.getMimeType(), path.getFilenameFromPath())
    } catch (e: IllegalStateException) {
        showErrorToast(e)
        null
    }
}

fun Context.showFileCreateError(path: String) {
    val error = String.format(getString(R.string.could_not_create_file), path)
    baseConfig.sdTreeUri = ""
    showErrorToast(error)
}

private fun Context.createCasualFileOutputStream(targetFile: File): OutputStream? {
    if (targetFile.parentFile?.exists() == false) {
        targetFile.parentFile?.mkdirs()
    }

    return try {
        FileOutputStream(targetFile)
    } catch (e: Exception) {
        showErrorToast(e)
        null
    }
}
