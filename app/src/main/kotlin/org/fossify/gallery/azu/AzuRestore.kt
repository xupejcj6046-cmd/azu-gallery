package org.fossify.gallery.azu

import java.io.File

/**
 * Azu 相簿：從回收桶還原後，把回收桶裡那份刪掉。
 * 原本（Fossify）只把資料庫紀錄改回原位置、回收桶裡的檔案留著：回收桶畫面看不到它，
 * 「30 天後自動清掉」也是照資料庫清，所以那份永遠刪不掉，回收桶資料夾越積越大。
 */
object AzuRestore {

    /**
     * 確定整份已經放回去了，才刪回收桶那份。全部符合才刪：
     * - source 在回收桶資料夾裡面（用實際路徑比，「..」繞出去的不算），而且是檔案、不是回收桶本身或資料夾
     * - 寫出去的位元組數＝回收桶那份的大小（沒有只寫一半）
     * - 還原好的那份讀得到、大小一樣，而且跟 source 不是同一個檔
     * 刪完把回收桶裡空掉的資料夾一起拿掉（回收桶本身留著）。回傳有沒有刪。
     */
    fun removeTrashCopy(source: File, recycleRoot: File, copiedSize: Long, destination: File): Boolean {
        return try {
            val root = recycleRoot.canonicalFile
            val src = source.canonicalFile
            val dest = destination.canonicalFile
            if (!src.path.startsWith(root.path + File.separator)) return false
            if (!src.isFile || src == dest) return false
            val size = src.length()
            if (copiedSize < 0L || size != copiedSize) return false
            if (!dest.isFile || dest.length() != size) return false
            if (!src.delete()) return false
            var dir = src.parentFile
            while (dir != null && dir != root && dir.path.startsWith(root.path + File.separator)) {
                val left = dir.list()
                if (left == null || left.isNotEmpty() || !dir.delete()) break
                dir = dir.parentFile
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}
