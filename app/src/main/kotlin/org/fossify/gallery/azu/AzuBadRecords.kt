package org.fossify.gallery.azu

import java.io.File

/**
 * azu27 第十輪（Codex 抽查 A5）：直接寫的處理中紀錄有讀不懂的（[AzuDirectJournal] 改名成 .bad 留著）之後怎麼收拾。
 *
 * 讀不懂的那一筆原本指著哪些檔——那次要寫的內容（App 暫存區、編輯器的編碼暫存、照片資料夾裡的隱藏暫存檔）、
 * 寫入前的版本（救援資料夾）——已經沒有人知道。原本開 App 的清理照樣把「沒有紀錄指著」的清掉：
 * 照片資料夾裡的暫存檔第一次開 App 就刪，暫存區放 1 小時、編碼暫存放 1 天就刪。照片如果還停在寫到一半，那次編輯唯一的一份就這樣沒了。
 *
 * 現在分兩步：
 * 1. 還有沒處理完的 .bad（這次改名的、之前啟動留下的都算）：[AzuDirectJournal.uses] 一律回答「還要用」，各處清理全部暫停。
 * 2. [sweep]（開 App、救回做完之後叫）：把可能是它指著的檔一個一個另存到看得到的資料夾，確認存好了才刪 App 裡那一份；
 *    全部處理完才收掉 .bad，清理恢復平常的樣子。存不出去的、太新的（可能是現在正在存的那一張）留著，下次開 App 再做。
 *
 * 不試著從壞掉的紀錄裡猜路徑（猜錯會動到別的檔）：只處理 App 自己那幾個資料夾裡、沒有讀得懂的紀錄指著的檔。
 */
object AzuBadRecords {
    /** [exported]：這次另存出去幾個；[left]：還沒處理完的（存不出去、太新、列不出來）；[cleared]：讀不懂的紀錄收掉了；[to]：存到哪裡 */
    class Swept(val exported: Int = 0, val left: Int = 0, val cleared: Boolean = false, val to: String? = null)

    /**
     * [dirs]：App 暫存區裡「那次要寫的內容」會放的資料夾（直接寫的暫存、編輯器的編碼暫存）。
     * [rescueDir]：救援資料夾——裡面沒有紀錄指著的由 [AzuDirectRecover.recover] 另存（存好才刪），這裡只看還有沒有剩。
     * [tmps]：照片資料夾裡還在的暫存檔和記著它的那筆紀錄（[AzuSafeWrite.leftoverTmps]；null＝列不出來）。
     * 沒有 .bad：什麼都不做。紀錄沒讀全（不知道哪些檔有紀錄會處理）：什麼都不動，也不收。
     */
    fun sweep(
        dirs: List<File>,
        rescueDir: File,
        tmps: List<Pair<File, File>>?,
        export: (AzuRescueCopy.Request) -> AzuRescueCopy.Result?,
        now: Long = System.currentTimeMillis(),
    ): Swept {
        if (!AzuDirectJournal.pendingBad()) return Swept()
        if (!AzuDirectJournal.listed()) return Swept(left = 1)
        var exported = 0
        var left = 0
        var to: String? = null

        // 一個可能是那筆紀錄指著的檔。[forget]：App 裡那一份收掉之後還要做的（刪掉記著它的那筆暫存檔紀錄）
        fun one(f: File, forget: () -> Unit = {}) {
            // 讀得懂的紀錄指著的：救回的時候會照紀錄處理，不是這裡的事
            if (AzuDirectJournal.named(f)) return
            // 太新：可能是現在正在存的那一張（紀錄還沒寫進去的那一下），這次不碰
            if (now - f.lastModified() <= AzuDirectRecover.ORPHAN_AGE_MS) {
                left++
                return
            }
            // azu27 第十二輪（Codex 抽查 A-5）：大小要打開來量（[AzuSafeWrite.sizeNow]）。File.length() 在檔案一時讀不到的時候
            // 也回傳 0——原本會把它當成空的、沒有另存就直接刪。打不開的這次不碰，算還沒處理完
            val size = AzuSafeWrite.sizeNow(f)
            if (size == null) {
                left++
                return
            }
            // 空的：沒有東西可以救，直接收
            if (size <= 0L) {
                if (f.delete()) forget() else left++
                return
            }
            val saved = try {
                export(AzuRescueCopy.Request(f, AzuRescueCopy.orphanName(f.name, f.lastModified()), f.lastModified()))
            } catch (e: Exception) {
                null
            }
            if (saved == null) {
                // 存不出去：留著，下次開 App 再試
                left++
                return
            }
            exported++
            if (to == null) to = saved.to
            // 確認另存好了才刪 App 裡這一份
            if (f.delete()) forget()
        }

        for (dir in dirs) {
            val list = dir.listFiles()
            if (list == null) {
                // 資料夾在、卻列不出來：不知道裡面有什麼，還不能收
                if (dir.exists()) left++
                continue
            }
            list.forEach { if (it.isFile) one(it) }
        }
        if (tmps == null) left++ else tmps.forEach { (tmp, entry) -> one(tmp) { entry.delete() } }
        // 救援資料夾裡還有沒有紀錄指著的（太新、這次存不出去）：還不能收
        val kept = rescueDir.listFiles()
        if (kept == null) {
            if (rescueDir.exists()) left++
        } else {
            left += kept.count { it.isFile && !it.name.endsWith(AzuSafeWrite.PART_SUFFIX) && !AzuDirectJournal.named(it) }
        }
        if (left > 0) return Swept(exported, left, cleared = false, to = to)
        return Swept(exported, left, cleared = AzuDirectJournal.clearBad(), to = to)
    }
}
