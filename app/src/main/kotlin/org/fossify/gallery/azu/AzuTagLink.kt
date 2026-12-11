package org.fossify.gallery.azu

/**
 * Azu 相簿：標籤怎麼認檔案（純邏輯，沒有 Android，好測）。
 *
 * 標籤還是用路徑記（AzuTags），另外替每個有標籤的檔記一份「身分」：MediaStore ID＋大小＋修改時間（秒）。
 * 路徑對不到檔案（被別的 App 搬走、改名）時，用身分到 MediaStore 現在的清單裡找：
 * 1. MediaStore ID 一樣、而且大小一樣（只看 ID 不夠：檔案刪掉後 ID 不會重用，但保險起見再看大小）
 * 2. 不然找大小＋修改時間都一樣的，而且只有一個才接。有好幾個就不接：App 複製出來的複本大小、日期、檔名都一樣，
 *    挑檔名一樣的反而會接到複本上（寧可掉標籤也不要接錯）
 * 找到的檔自己已經有標籤，或兩個舊路徑搶同一個檔，也不接。
 */
object AzuTagLink {

    data class Ident(val mediaStoreId: Long, val size: Long, val mtimeSec: Long) {
        fun encode() = "$mediaStoreId|$size|$mtimeSec"

        /** 大小是 0 的（讀不到、空檔）不拿來比 */
        val usable get() = size > 0L

        companion object {
            fun decode(s: String?): Ident? {
                val parts = s?.split('|') ?: return null
                if (parts.size != 3) return null
                val id = parts[0].toLongOrNull() ?: return null
                val size = parts[1].toLongOrNull() ?: return null
                val mtime = parts[2].toLongOrNull() ?: return null
                return Ident(id, size, mtime)
            }
        }
    }

    class Item(val path: String, val ident: Ident)

    /**
     * orphans：舊路徑 → 記下的身分（舊路徑現在已經沒有檔案）。
     * current：MediaStore 現在有的檔案。tagged：現在已經有標籤的路徑。
     * 回傳 舊路徑 → 新路徑（只放確定的）。
     */
    fun relink(orphans: Map<String, Ident>, current: List<Item>, tagged: Set<String>): Map<String, String> {
        if (orphans.isEmpty() || current.isEmpty()) return emptyMap()
        val byId = HashMap<Long, MutableList<Item>>()
        val bySizeTime = HashMap<Pair<Long, Long>, MutableList<Item>>()
        for (item in current) {
            if (item.path in tagged || !item.ident.usable) continue
            if (item.ident.mediaStoreId > 0L) byId.getOrPut(item.ident.mediaStoreId) { ArrayList() }.add(item)
            bySizeTime.getOrPut(item.ident.size to item.ident.mtimeSec) { ArrayList() }.add(item)
        }

        val wanted = HashMap<String, MutableList<String>>()   // 新路徑 → 想要它的舊路徑
        for ((oldPath, ident) in orphans) {
            if (!ident.usable) continue
            val target = pick(oldPath, ident, byId, bySizeTime) ?: continue
            wanted.getOrPut(target) { ArrayList() }.add(oldPath)
        }
        val out = HashMap<String, String>()
        for ((newPath, olds) in wanted) {
            if (olds.size == 1) out[olds[0]] = newPath   // 兩個舊路徑搶同一個檔：都不接
        }
        return out
    }

    private fun pick(
        oldPath: String,
        ident: Ident,
        byId: Map<Long, List<Item>>,
        bySizeTime: Map<Pair<Long, Long>, List<Item>>,
    ): String? {
        if (ident.mediaStoreId > 0L) {
            byId[ident.mediaStoreId]?.firstOrNull { it.ident.size == ident.size }?.let { return it.path }
        }
        val same = bySizeTime[ident.size to ident.mtimeSec].orEmpty()
        return if (same.size == 1) same[0].path else null
    }

    /**
     * 路徑所在的儲存空間根目錄（/storage/emulated/0、/storage/XXXX-XXXX、/mnt/media_rw/XXXX）；認不出來回傳 null。
     * 根目錄不在（記憶卡拔掉、還沒掛上）時，底下的檔不是「被搬走」，不能拿去認別的檔。
     */
    fun volumeRoot(path: String): String? {
        val parts = path.split('/').filter { it.isNotEmpty() }
        return when {
            parts.size >= 3 && parts[0] == "storage" && parts[1] == "emulated" -> "/storage/emulated/${parts[2]}"
            parts.size >= 2 && parts[0] == "storage" -> "/storage/${parts[1]}"
            parts.size >= 3 && parts[0] == "mnt" && parts[1] == "media_rw" -> "/mnt/media_rw/${parts[2]}"
            else -> null
        }
    }
}
