package org.fossify.gallery.azu

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Azu 相簿：找出「確定已經不在」的檔案，讀字（AzuOcr）、AI 看圖（AzuAi）的資料庫用來清掉舊紀錄。
 *
 * 為什麼要另外查：整個資料夾被別的 App 刪掉時，相簿自己的清單（media 資料庫）還留著那些照片，
 * 原本只清「不在清單裡、檔案也不見了」的，所以「已讀張數」不會減、存的字也一直留著。
 *
 * 做法：每個資料夾只問一次檔案系統（幾千張不會每張都問）——
 * - 資料夾不見了：所在的儲存空間有掛著，裡面的才算不見（記憶卡拔掉、沒掛上時，整張卡都看不到，不能當成刪掉）
 * - 資料夾在：列一次檔名，不在清單裡的再個別問一次「在不在」（大小寫不同之類的）
 * - 讀不到的資料夾：一律當成還在
 */
object AzuGone {

    /** 檔案系統要問的事（測試時換成假的） */
    interface Fs {
        fun isDirectory(dir: String): Boolean
        /** 資料夾裡的檔名；讀不到回傳 null */
        fun list(dir: String): Set<String>?
        fun exists(path: String): Boolean
        /** 這個路徑所在的儲存空間現在有掛著（記憶卡拔掉、沒掛上時回傳 false） */
        fun volumeMounted(path: String): Boolean
    }

    fun find(paths: Collection<String>, fs: Fs): Set<String> {
        if (paths.isEmpty()) return emptySet()
        val gone = HashSet<String>()
        val byFolder = paths.groupBy { it.substringBeforeLast('/', "") }
        for ((folder, files) in byFolder) {
            if (folder.isEmpty()) continue
            try {
                if (!fs.isDirectory(folder)) {
                    if (fs.volumeMounted(folder)) gone.addAll(files)
                    continue
                }
                val names = fs.list(folder) ?: continue
                for (path in files) {
                    if (path.substringAfterLast('/') !in names && !fs.exists(path)) gone.add(path)
                }
            } catch (e: Exception) {
                // 問不到就當成還在
            }
        }
        return gone
    }

    /** 真的檔案系統 */
    object Real : Fs {
        override fun isDirectory(dir: String) = File(dir).isDirectory
        override fun list(dir: String): Set<String>? = File(dir).list()?.toHashSet()
        override fun exists(path: String) = File(path).exists()
        override fun volumeMounted(path: String): Boolean {
            // 不認得的路徑（不在任何儲存空間上，例如拔掉的記憶卡）回傳 unknown，也當成沒掛著
            val state = try {
                Environment.getExternalStorageState(File(path))
            } catch (e: Exception) {
                return false
            }
            return state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
        }
    }

    /**
     * 有沒有讀全部照片的權限。沒有（例如 Android 14 只允許「部分相片」、或權限被收回）時，
     * 看不到的檔案會被當成不見，所以不清。
     */
    fun canReadAll(context: Context): Boolean = try {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager() -> true
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
            else -> context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    } catch (e: Exception) {
        false
    }

    /** 給讀字、AI 看圖用：沒有權限就什麼都不算不見 */
    fun find(context: Context, paths: Collection<String>): Set<String> =
        if (paths.isEmpty() || !canReadAll(context)) emptySet() else find(paths, Real)
}
