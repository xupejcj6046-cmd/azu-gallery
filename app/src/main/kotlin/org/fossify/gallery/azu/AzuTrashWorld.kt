package org.fossify.gallery.azu

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getAndroidTreeUri
import org.fossify.commons.extensions.getFastAndroidSAFDocument
import org.fossify.commons.extensions.getFileInputStreamSync
import org.fossify.commons.extensions.getOTGFastDocumentFile
import org.fossify.commons.extensions.getSomeDocumentFile
import org.fossify.commons.extensions.isRestrictedSAFOnlyRoot
import org.fossify.commons.helpers.AzuHash
import org.fossify.gallery.extensions.azuForgetAppDatesOfGone
import org.fossify.gallery.extensions.config
import java.io.File

/**
 * azu27 第七輪（原則 1、7；Codex 第 22 項）：丟回收桶的核對、結算要看的「外面的狀態」都從這裡拿（單元測試換成假的）：
 * 原檔在不在（三種）、原檔和回收桶那份現在的內容雜湊、這次開機的次數。
 */
object AzuTrashWorld {
    /** 這次開機是第幾次（每次開機加一）；讀不到回傳 −1 */
    fun bootCount(context: Context): Int = try {
        Settings.Global.getInt(context.applicationContext.contentResolver, Settings.Global.BOOT_COUNT)
    } catch (e: Exception) {
        -1
    }

    /** 這次開機的時間（牆上時鐘，毫秒） */
    fun bootWallTime(): Long = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    /**
     * 「檔案系統說沒有這個檔」能不能信：儲存裝置要掛著，而且這個 App 看得到上面所有的照片和影片
     * （Android 11 以上沒有「所有檔案」權限、媒體讀取權又不完整——例如只允許部分相片——的時候，看不到不代表不在）。
     */
    fun decidePresence(exists: Boolean, mounted: Boolean, seesAll: Boolean): AzuTrashBatch.Presence = when {
        exists -> AzuTrashBatch.Presence.PRESENT
        !mounted || !seesAll -> AzuTrashBatch.Presence.UNKNOWN
        else -> AzuTrashBatch.Presence.ABSENT
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun seesAllMedia(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() -> true
        Build.VERSION.SDK_INT >= 33 ->
            granted(context, Manifest.permission.READ_MEDIA_IMAGES) && granted(context, Manifest.permission.READ_MEDIA_VIDEO)

        else -> granted(context, Manifest.permission.READ_EXTERNAL_STORAGE) || granted(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun treeReachable(context: Context, treeUri: String): Boolean = try {
        treeUri.isNotEmpty() && DocumentFile.fromTreeUri(context, Uri.parse(treeUri))?.exists() == true
    } catch (e: Exception) {
        false
    }

    /**
     * 原檔現在在不在（Codex 第 22 項：分三種，不再把「查不到」當成「不在」）。
     * USB（OTG）、Android/data 這類走系統文件介面的：文件查不到時，要連它上面那個授權過的資料夾都查得到才算不在。
     */
    fun presence(context: Context, path: String, otgPath: String = context.config.OTGPath): AzuTrashBatch.Presence = try {
        when {
            otgPath.isNotEmpty() && path.startsWith(otgPath) -> {
                val doc = context.getOTGFastDocumentFile(path, otgPath)
                when {
                    doc == null -> AzuTrashBatch.Presence.UNKNOWN
                    doc.exists() -> AzuTrashBatch.Presence.PRESENT
                    treeReachable(context, context.baseConfig.OTGTreeUri) -> AzuTrashBatch.Presence.ABSENT
                    else -> AzuTrashBatch.Presence.UNKNOWN
                }
            }

            context.isRestrictedSAFOnlyRoot(path) -> {
                val doc = context.getFastAndroidSAFDocument(path)
                when {
                    doc == null -> AzuTrashBatch.Presence.UNKNOWN
                    doc.exists() -> AzuTrashBatch.Presence.PRESENT
                    treeReachable(context, context.getAndroidTreeUri(path)) -> AzuTrashBatch.Presence.ABSENT
                    else -> AzuTrashBatch.Presence.UNKNOWN
                }
            }

            else -> {
                val file = File(path)
                val exists = file.exists()
                if (exists) {
                    AzuTrashBatch.Presence.PRESENT
                } else {
                    decidePresence(false, Environment.getExternalStorageState(file) == Environment.MEDIA_MOUNTED, seesAllMedia(context))
                }
            }
        }
    } catch (e: Exception) {
        AzuTrashBatch.Presence.UNKNOWN
    }

    /** 檔案現在的大小和修改時間（不在、查不到是 null）；USB（OTG）走系統文件介面 */
    fun statOf(context: Context, path: String, otgPath: String): AzuTrashBatch.Stat? = try {
        if (otgPath.isNotEmpty() && path.startsWith(otgPath)) {
            context.getSomeDocumentFile(path)?.takeIf { it.exists() && it.isFile }?.let { AzuTrashBatch.Stat(it.length(), it.lastModified()) }
        } else {
            File(path).takeIf { it.isFile }?.let { AzuTrashBatch.Stat(it.length(), it.lastModified()) }
        }
    } catch (e: Exception) {
        null
    }

    /** 原檔現在的內容雜湊（讀不到回傳 null）。背景執行緒呼叫 */
    fun sourceSha(context: Context, path: String): String? = AzuHash.sha256({ context.getFileInputStreamSync(path) })

    /** 回收桶那份現在的內容雜湊（讀不到回傳 null）。背景執行緒呼叫 */
    fun trashSha(trashPath: String): String? = AzuHash.sha256({ File(trashPath).inputStream() })

    /** [AzuTrashReconcile] 結算時看的東西 */
    fun of(context: Context): AzuTrashReconcile.World {
        val app = context.applicationContext
        val otg = app.config.OTGPath
        return AzuTrashReconcile.World(
            bootNow = bootCount(app),
            elapsedNow = SystemClock.elapsedRealtime(),
            bootWallTime = bootWallTime(),
            probe = { AzuTaskWatch.probe(app, it) },
            source = { e -> presence(app, e.source, otg) },
            sourceStat = { statOf(app, it, otg) },
            trashExists = { File(it).exists() },
            sourceSha = { sourceSha(app, it.source) },
            trashSha = { trashSha(it.trash) },
            sameBytes = { e -> AzuSameBytes.same({ app.getFileInputStreamSync(e.source) }, { File(e.trash).inputStream() }) },
        )
    }

    /** 原檔確定不在了：App 日期表原路徑那筆可以清了（值丟進去時已經記在 [AzuTrashTaken]，還原時放回） */
    fun forgetAppDate(context: Context, source: String) {
        try {
            context.azuForgetAppDatesOfGone(listOf(source))
        } catch (ignored: Exception) {
        }
    }
}
