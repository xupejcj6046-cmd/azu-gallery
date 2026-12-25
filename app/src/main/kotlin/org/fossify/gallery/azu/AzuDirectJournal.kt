package org.fossify.gallery.azu

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * azu27 第六輪（原則 4；Codex 第 7、20 項，Claude 建議 1）：「正在直接寫進目標檔」的紀錄（打開目標就清空它）。
 *
 * 打開目標之前一定先把這筆寫到儲存裝置上（.part、fsync、改名），寫不進去就不寫目標。
 * 寫完、讀回比對過（或已經放回原樣）才拿掉。App 中途被砍掉、手機沒電：下次開 App 由 [AzuDirectRecover]
 * 照這筆紀錄看目標現在是哪一份——是新的就收尾、是舊的就清掉、停在半張就放回寫入前的版本，
 * 看不出來是誰改的（可能是別的 App 後來改過）就不動目標，把寫入前的版本匯出到看得到的資料夾。
 *
 * 一筆一個小檔，放在不會被雲端備份帶走的資料夾（裡面有照片路徑）。
 */
object AzuDirectJournal {
    data class Entry(
        val op: String,
        /** 目標：檔案路徑，或 content:// 網址（[isUri]） */
        val target: String,
        val isUri: Boolean,
        /** 檔名（匯出時用） */
        val name: String,
        /** 寫入前版本（App 裡的救援資料夾）；目標原本不存在是 "" */
        val before: String,
        val beforeSize: Long,
        val beforeSha: String,
        /** 寫入前的修改時間（毫秒）；0 = 不知道 */
        val beforeTime: Long,
        /** 這次要寫進去的新內容（暫存區的檔、或復原原圖時的原圖備份） */
        val stage: String,
        /** [stage] 是原圖備份本身（復原原圖），收尾時不能刪 */
        val keepStage: Boolean,
        val newSize: Long,
        val newSha: String,
        /** 寫好之後該有的修改時間（0 = 不改） */
        val newTime: Long,
        /** 記的那個行程（[AzuSafeWrite.processToken]） */
        val token: String,
        val at: Long,
    ) {
        fun encode(): String = listOf(
            op, target, isUri.toString(), name, before, beforeSize.toString(), beforeSha, beforeTime.toString(),
            stage, keepStage.toString(), newSize.toString(), newSha, newTime.toString(), token, at.toString(),
        ).joinToString("\n") { AzuTrashJournal.Entry.escape(it) }

        companion object {
            fun decode(text: String): Entry? = try {
                val l = text.split("\n").map { AzuTrashJournal.Entry.unescape(it) }
                if (l.size < 15 || l[0].isEmpty() || l[1].isEmpty() || l[8].isEmpty()) {
                    null
                } else {
                    Entry(
                        l[0], l[1], l[2].toBooleanStrict(), l[3], l[4], l[5].toLong(), l[6], l[7].toLong(),
                        l[8], l[9].toBooleanStrict(), l[10].toLong(), l[11], l[12].toLong(), l[13], l[14].toLong(),
                    )
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    private const val SUFFIX = ".rec"

    @Volatile
    private var dir: File? = null

    private val entries = LinkedHashMap<String, Entry>()

    /** App 啟動時設定一次；讀進上次留下的紀錄。寫到一半的（.part）那一筆還沒生效（那時候還沒打開目標），刪掉 */
    fun init(dir: File) {
        synchronized(entries) {
            if (this.dir?.absolutePath == dir.absolutePath) return
            this.dir = dir
            entries.clear()
            dir.mkdirs()
            dir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".part")) {
                    f.delete()
                } else if (f.name.endsWith(SUFFIX)) {
                    val e = try {
                        Entry.decode(f.readText(Charsets.UTF_8))
                    } catch (ex: Exception) {
                        null
                    }
                    if (e != null) entries[e.op] = e
                }
            }
        }
    }

    /** 單元測試用：換一個資料夾重新讀（null = 沒有地方記，記不進去） */
    fun resetForTest(dir: File?) {
        synchronized(entries) {
            this.dir = null
            entries.clear()
        }
        if (dir != null) init(dir)
    }

    private fun fileOf(op: String): File? = dir?.let { File(it, op.replace(Regex("[^A-Za-z0-9_-]"), "_") + SUFFIX) }

    /** 記一筆（寫到儲存裝置上才算數）。寫不進去回傳 false：呼叫的地方就不准打開目標 */
    fun put(e: Entry): Boolean = synchronized(entries) {
        val f = fileOf(e.op) ?: return false
        val part = File(f.parentFile, f.name + ".part")
        try {
            f.parentFile?.mkdirs()
            FileOutputStream(part).use {
                it.write(e.encode().toByteArray(Charsets.UTF_8))
                it.flush()
                it.fd.sync()
            }
            // 蓋掉舊的那筆（改狀態）也要是一步完成：File.renameTo 在有些檔案系統上不肯蓋掉已經存在的檔
            Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            entries[e.op] = e
            true
        } catch (ex: Exception) {
            part.delete()
            false
        }
    }

    fun remove(op: String) {
        synchronized(entries) {
            entries.remove(op)
            fileOf(op)?.delete()
        }
    }

    fun get(op: String): Entry? = synchronized(entries) { entries[op] }

    fun all(): List<Entry> = synchronized(entries) { ArrayList(entries.values) }

    /** 這個檔（救援資料夾或暫存區裡的）還有紀錄要用（不能當成沒人要的清掉） */
    fun uses(file: File): Boolean = synchronized(entries) {
        // 用 File 正規化再比（同一個路徑的寫法不同也認得出來）
        val p = file.path
        entries.values.any { (it.before.isNotEmpty() && File(it.before).path == p) || (it.stage.isNotEmpty() && File(it.stage).path == p) }
    }
}
