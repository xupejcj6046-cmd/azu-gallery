package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * azu27 第六輪（原則 4；Codex 第 7、20 項，Claude 建議 1）：「正在直接寫進目標檔」的紀錄（打開目標就清空它）。
 *
 * 打開目標之前一定先把這筆寫到儲存裝置上（.part、fsync、改名），寫不進去就不寫目標。
 * 寫完、讀回比對過（或已經放回原樣）才拿掉。App 中途被砍掉、手機沒電：下次開 App 由 [AzuDirectRecover]
 * 照這筆紀錄看目標現在是哪一份——是新的就收尾、是舊的就清掉、證明得了還停在這次寫到一半的樣子才放回寫入前的版本，
 * 證明不了（可能是別的 App 後來改過）就不動目標，把寫入前的版本匯出到看得到的資料夾。
 *
 * azu27 第七輪（原則 4；Codex 第 6、9、14 項）加了四樣：
 * - 階段（[Entry.phase]）：正在寫、正在放回、內容好了只差修改時間。
 * - 心跳（[beat]）：寫的期間每隔一小段碰一下這筆紀錄的檔，它的修改時間就是「這個行程最後還活著在寫」的時間——
 *   下次開 App 用它判斷目標檔是不是在那之後又被別人動過。
 * - 「只差修改時間」的紀錄：內容確認好了、修改時間改不上去（記憶卡這類不讓改）時留著，下次開 App、下次寫同一張之前再試。
 * - 寫入前媒體庫的拍攝時間（[Entry.taken]）：救回之後拿來核對。
 *
 * 一筆一個小檔，放在不會被雲端備份帶走的資料夾（裡面有照片路徑）。
 */
object AzuDirectJournal {
    /** 正在把新內容寫進目標（已經打開、或馬上要打開） */
    const val WRITING = "W"

    /** 寫壞了，正在把寫入前的版本寫回去（這時候目標也可能是「寫入前版本的開頭一段」） */
    const val RESTORING = "R"

    /** 內容確認過是新的，只差修改時間還沒改成 [Entry.newTime]（寫入前版本、暫存檔都已經收掉） */
    const val TIME_NEW = "T"

    /** 內容確認過是寫入前的（放回去了、或根本沒動到），只差修改時間還沒放回 [Entry.beforeTime] */
    const val TIME_BEFORE = "B"

    private val PHASES = setOf(WRITING, RESTORING, TIME_NEW, TIME_BEFORE)

    /** 沒記寫入前的拍攝時間（舊紀錄、網址目標） */
    const val NO_TAKEN = "-"

    /** 寫的期間多久碰一次紀錄檔（見 [beat]） */
    const val BEAT_MS = 500L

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
        /** 階段：[WRITING]／[RESTORING]／[TIME_NEW]／[TIME_BEFORE]（第六輪的舊紀錄沒有這一行，當成正在寫） */
        val phase: String = WRITING,
        /** 「只差修改時間」的紀錄：內容確認當下目標檔實際的修改時間（之後對不上 = 又被動過，不補） */
        val wroteTime: Long = 0L,
        /** 寫入前媒體庫的拍攝時間狀態（[takenCode]；[NO_TAKEN] = 沒記） */
        val taken: String = NO_TAKEN,
        /** 修改時間試了幾次沒改上去 */
        val tries: Int = 0,
    ) {
        /** 內容已經確認好、只差修改時間的紀錄 */
        val timeOnly: Boolean get() = phase == TIME_NEW || phase == TIME_BEFORE

        /** [timeOnly] 的紀錄：目標該有的修改時間、內容確認當下的大小 */
        val wantTime: Long get() = if (phase == TIME_NEW) newTime else beforeTime
        val wantSize: Long get() = if (phase == TIME_NEW) newSize else beforeSize

        fun encode(): String = listOf(
            op, target, isUri.toString(), name, before, beforeSize.toString(), beforeSha, beforeTime.toString(),
            stage, keepStage.toString(), newSize.toString(), newSha, newTime.toString(), token, at.toString(),
            phase, wroteTime.toString(), taken, tries.toString(),
        ).joinToString("\n") { AzuTrashJournal.Entry.escape(it) }

        companion object {
            fun decode(text: String): Entry? = try {
                val l = text.split("\n").map { AzuTrashJournal.Entry.unescape(it) }
                val phase = l.getOrNull(15) ?: WRITING
                // 正在寫／正在放回的一定有暫存檔路徑；只差修改時間的可以沒有（一般存檔留下的沒有暫存檔）
                val needsStage = phase == WRITING || phase == RESTORING
                if (l.size < 15 || l[0].isEmpty() || l[1].isEmpty() || phase !in PHASES || (needsStage && l[8].isEmpty())) {
                    null
                } else {
                    Entry(
                        l[0], l[1], l[2].toBooleanStrict(), l[3], l[4], l[5].toLong(), l[6], l[7].toLong(),
                        l[8], l[9].toBooleanStrict(), l[10].toLong(), l[11], l[12].toLong(), l[13], l[14].toLong(),
                        phase, l.getOrNull(16)?.toLong() ?: 0L, l.getOrNull(17) ?: NO_TAKEN, l.getOrNull(18)?.toInt() ?: 0,
                    )
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    /** 媒體庫拍攝時間的狀態寫進紀錄用的字 */
    fun takenCode(t: AzuTakenKeep.Taken): String = when (t) {
        is AzuTakenKeep.Taken.Value -> "v:" + t.millis
        AzuTakenKeep.Taken.Null -> "null"
        AzuTakenKeep.Taken.Zero -> "zero"
        AzuTakenKeep.Taken.Absent -> "absent"
        AzuTakenKeep.Taken.Failed -> "failed"
    }

    /** 紀錄裡記的拍攝時間狀態；沒記、看不懂回傳 null */
    fun takenOf(code: String): AzuTakenKeep.Taken? = when {
        code.startsWith("v:") -> code.substring(2).toLongOrNull()?.takeIf { it > 0L }?.let { AzuTakenKeep.Taken.Value(it) }
        code == "null" -> AzuTakenKeep.Taken.Null
        code == "zero" -> AzuTakenKeep.Taken.Zero
        code == "absent" -> AzuTakenKeep.Taken.Absent
        code == "failed" -> AzuTakenKeep.Taken.Failed
        else -> null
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

    /** 設定過放紀錄的資料夾了嗎（還沒設定的話 [put] 一律失敗） */
    fun ready(): Boolean = synchronized(entries) { dir != null }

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

    /** 這個目標「只差修改時間」的紀錄（舊的在前） */
    fun timeOnly(target: String): List<Entry> = synchronized(entries) { entries.values.filter { it.timeOnly && it.target == target } }

    /**
     * 還在寫：碰一下這筆紀錄的檔。它的修改時間 =「這個行程最後還活著在寫」的時間（[beatOf]）；
     * 行程被砍掉之後不會再有人碰，下次開 App 就知道目標檔最晚應該停在什麼時候。紀錄已經拿掉的不會被碰出來
     */
    fun beat(op: String, now: Long = System.currentTimeMillis()) {
        try {
            val f = synchronized(entries) { if (entries.containsKey(op)) fileOf(op) else null } ?: return
            f.setLastModified(now)
        } catch (ignored: Exception) {
        }
    }

    /** 這筆紀錄最後一次寫進去或被碰的時間（毫秒；讀不到是 0） */
    fun beatOf(op: String): Long = try {
        fileOf(op)?.lastModified() ?: 0L
    } catch (e: Exception) {
        0L
    }

    /** 做 [block] 的期間每隔 [BEAT_MS] 碰一下這筆紀錄（[beat]）；做完、丟例外都會停 */
    fun <T> beating(op: String, block: () -> T): T {
        val on = java.util.concurrent.atomic.AtomicBoolean(true)
        val beater = Thread {
            while (on.get()) {
                try {
                    Thread.sleep(BEAT_MS)
                } catch (e: InterruptedException) {
                    return@Thread
                }
                if (on.get()) beat(op)
            }
        }
        beater.isDaemon = true
        beater.name = "azu-direct-beat"
        beater.start()
        try {
            return block()
        } finally {
            on.set(false)
            beater.interrupt()
        }
    }

    /** 這個檔（救援資料夾或暫存區裡的）還有紀錄要用（不能當成沒人要的清掉、匯出） */
    fun uses(file: File): Boolean = synchronized(entries) {
        // 用 File 正規化再比（同一個路徑的寫法不同也認得出來）。只差修改時間的紀錄已經不用這些檔了
        val p = file.path
        entries.values.any {
            !it.timeOnly && (
                (it.before.isNotEmpty() && File(it.before).path == p) ||
                    (it.stage.isNotEmpty() && (File(it.stage).path == p || file.name == "after-" + File(it.stage).name))
                )
        }
    }
}
