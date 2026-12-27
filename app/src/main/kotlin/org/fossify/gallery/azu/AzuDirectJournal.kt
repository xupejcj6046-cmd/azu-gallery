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
 *
 * azu27 第八輪加了三樣：
 * - 讀不懂的紀錄（Claude 小 5）：原本直接略過（那張真的寫到一半也不會放回，寫入前的版本之後用時間當檔名匯出，使用者不知道是哪一張，
 *   也沒人告訴他）。現在改名成 .bad 留著、記下筆數（[takeUnreadable]），開 App 時用重要通知說一次。
 * - 列不出紀錄資料夾、或有紀錄檔讀不出來（Claude 小 5）：不知道還有哪些紀錄、它們指著哪些檔——這次開 App 期間
 *   救援資料夾、暫存區裡的檔一律當成還有紀錄要用（[uses]），不匯出、不清。原本靜靜當成「沒有紀錄」，那些檔就被當成沒人要的處理掉。
 * - 階段多一種（Codex 第 19 項）：[EDITED]＝寫入前的版本已經處理好，只差這次編輯的結果還沒匯出去。
 *
 * azu27 第九輪（Codex 抽查第 5 項）：多記一欄「這次寫進去的內容該有的拍攝時間」（[Entry.editedTaken]）。原本只有 [Entry.taken]
 * （目標寫入前的），救回時另存出去的兩份都帶它：把甲另存、蓋到日期不同的乙上時，「-編輯後」那份的內容是甲的，卻帶乙的日期。
 * 加在最後面，舊紀錄沒有這一欄照舊讀得進來（兩份用同一個值）。
 *
 * azu27 第十輪（Codex 抽查 A5）：讀不懂的紀錄改名成 .bad 之後，它原本指著哪些檔已經沒有人知道——原本 [uses] 只看讀得懂的紀錄，
 * 那次要寫的內容（暫存區、編碼暫存、照片資料夾裡的暫存檔）就被開 App 的清理當成沒人要的刪掉，下次啟動也一樣。
 * 現在還有沒處理完的 .bad（這次改名的、之前啟動留下的、改不了名的都算，[pendingBad]）時 [uses] 一律回答「還要用」；
 * 要分出「有讀得懂的紀錄會處理它」的地方用 [named]。可能是它指著的檔都另存出去之後才收掉 .bad（[clearBad]，見 [AzuBadRecords]）。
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

    /**
     * 寫入前的版本已經處理好（匯出了、或本來就沒有），只差這次編輯的結果還沒匯出到看得到的資料夾（azu27 第八輪，Codex 第 19 項）。
     * 紀錄裡的檔名、該有的修改時間（[Entry.newTime]）、寫入前的拍攝時間（[Entry.taken]）、暫存檔（[Entry.stage]）都留著，
     * 下次開 App 只補這一份
     */
    const val EDITED = "E"

    private val PHASES = setOf(WRITING, RESTORING, TIME_NEW, TIME_BEFORE, EDITED)

    /** 沒記寫入前的拍攝時間（舊紀錄、網址目標） */
    const val NO_TAKEN = "-"

    /** [Entry.mediaTaken]：使用者之後自己修正過這張的拍攝日期（[userSetTaken]）——記的值不能再拿來蓋 */
    const val MEDIA_TAKEN_USER = "user"

    /** [Entry.mediaNote]：說過「拍攝時間確認不了」／說過「補不回去」 */
    const val MEDIA_TOLD_UNSURE = "u"
    const val MEDIA_TOLD_FAILED = "f"

    /** 記進 [Entry.mediaTaken] 的寫法：沒記（[NO_TAKEN]）、空的都存成 null */
    fun mediaCode(code: String?): String? = code?.takeIf { it.isNotEmpty() && it != NO_TAKEN }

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
        /**
         * 這次寫進去的內容該有的拍攝時間狀態（[takenCode]；azu27 第九輪，Codex 抽查第 5 項）：這次操作登記在 AzuTakenKeep 的值
         * （另存蓋到別張上時是來源那張的）。null＝沒另外記（舊紀錄、沒登記的寫入）：跟 [taken] 一樣，見 [takenForEdited]
         */
        val editedTaken: String? = null,
        /**
         * 「只差修改時間」的紀錄：這份內容在媒體庫的拍攝時間該是什麼（[takenCode]；azu27 第十一輪，Codex 抽查 (i)）。
         * 檔案的修改時間改不上去的位置，「原本 + 1 秒」是 App 補在媒體庫裡的；Android 8～10 的系統整卷重掃會照檔案把那一筆重算
         * （修改時間變回檔案實際的、拍攝時間照 EXIF 重算）。留著這個值，開 App 發現被重掃過時才補得回去（AzuDirectRecover 的 restoreMedia）。
         * null＝沒記（這一版以前的紀錄）；[MEDIA_TAKEN_USER]＝使用者之後自己修正過拍攝日期
         */
        val mediaTaken: String? = null,
        /** 媒體庫那一筆的事告訴過使用者了（[MEDIA_TOLD_UNSURE]／[MEDIA_TOLD_FAILED]；null＝沒說過）：同一筆不會每次開 App 都說 */
        val mediaNote: String? = null,
    ) {
        /** 另存「這次編輯的結果」時要帶的拍攝時間狀態：有另外記就用它，沒有就跟寫入前的一樣 */
        val takenForEdited: String get() = editedTaken ?: taken

        /** 內容已經確認好、只差修改時間的紀錄 */
        val timeOnly: Boolean get() = phase == TIME_NEW || phase == TIME_BEFORE

        /** [timeOnly] 的紀錄：目標該有的修改時間、內容確認當下的大小 */
        val wantTime: Long get() = if (phase == TIME_NEW) newTime else beforeTime
        val wantSize: Long get() = if (phase == TIME_NEW) newSize else beforeSize

        /** 「只差修改時間」的紀錄：目標這時候該有的內容雜湊（azu27 第八輪，Codex 第 15 項）。空的 = 沒記，證明不了是哪一份，不補 */
        val wantSha: String get() = if (phase == TIME_NEW) newSha else beforeSha

        // 新欄位一律加在最後面，而且沒有值就不寫：舊紀錄（少幾行）照舊讀得進來，讀進來再寫出去也一模一樣。
        // 最後這幾欄只有後面的有值時，前面沒值的寫空行佔位（讀的時候空行＝沒有值）
        fun encode(): String = (
            listOf(
                op, target, isUri.toString(), name, before, beforeSize.toString(), beforeSha, beforeTime.toString(),
                stage, keepStage.toString(), newSize.toString(), newSha, newTime.toString(), token, at.toString(),
                phase, wroteTime.toString(), taken, tries.toString(),
            ) + listOf(editedTaken ?: "", mediaTaken ?: "", mediaNote ?: "").dropLastWhile { it.isEmpty() }
            ).joinToString("\n") { AzuTrashJournal.Entry.escape(it) }

        companion object {
            fun decode(text: String): Entry? = try {
                val l = text.split("\n").map { AzuTrashJournal.Entry.unescape(it) }
                val phase = l.getOrNull(15) ?: WRITING
                // 正在寫／正在放回／只差編輯結果的一定有暫存檔路徑；只差修改時間的可以沒有（一般存檔留下的沒有暫存檔）
                val needsStage = phase == WRITING || phase == RESTORING || phase == EDITED
                if (l.size < 15 || l[0].isEmpty() || l[1].isEmpty() || phase !in PHASES || (needsStage && l[8].isEmpty())) {
                    null
                } else {
                    Entry(
                        l[0], l[1], l[2].toBooleanStrict(), l[3], l[4], l[5].toLong(), l[6], l[7].toLong(),
                        l[8], l[9].toBooleanStrict(), l[10].toLong(), l[11], l[12].toLong(), l[13], l[14].toLong(),
                        phase, l.getOrNull(16)?.toLong() ?: 0L, l.getOrNull(17) ?: NO_TAKEN, l.getOrNull(18)?.toInt() ?: 0,
                        l.getOrNull(19)?.takeIf { it.isNotEmpty() },
                        l.getOrNull(20)?.takeIf { it.isNotEmpty() }, l.getOrNull(21)?.takeIf { it.isNotEmpty() },
                    )
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    /** [e] 改記成「只差這次編輯的結果還沒匯出去」（[EDITED]）：寫入前那一份已經不用了，其他照舊 */
    fun editedOnly(e: Entry): Entry = e.copy(phase = EDITED, before = "", beforeSize = 0L, beforeSha = "")

    /**
     * 網址目標寫入前媒體庫的拍攝時間（azu27 第八輪，Codex 第 14 項）：網址對得回實際路徑（[path]）的才查得到那一筆（[probe]）；
     * 對不回來的（別家提供者的網址）媒體庫裡沒有對得上的那一筆，沒有值可記
     */
    fun takenCodeFor(path: String?, probe: (String) -> AzuTakenKeep.Taken): String = if (path == null) NO_TAKEN else takenCode(probe(path))

    /**
     * [path] 這次寫進去的內容該有的拍攝時間（azu27 第九輪，Codex 抽查第 5 項）：這次操作登記在 AzuTakenKeep、還沒提交的那個值
     * （[AzuTakenKeep.planned]）。沒登記回傳 null（紀錄裡就不另外記，照舊跟目標寫入前的一樣）
     */
    fun plannedTakenCode(path: String): String? = AzuTakenKeep.planned(path)?.let { takenCode(it) }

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

    /** 讀不懂、改名留著的紀錄檔多加的結尾（azu27 第八輪，Claude 小 5） */
    const val BAD_SUFFIX = ".bad"

    @Volatile
    private var dir: File? = null

    private val entries = LinkedHashMap<String, Entry>()

    /** 列不出紀錄資料夾、或有紀錄檔讀不出來：不知道還有哪些紀錄（見 [uses]） */
    @Volatile
    private var unlisted = false

    /** 這次讀紀錄時發現讀不懂、還沒告訴使用者的筆數（[takeUnreadable]） */
    private var unreadable = 0

    /**
     * 讀不懂、還沒處理完的紀錄檔（azu27 第十輪，Codex 抽查 A5）：這次改名成 .bad 的、之前啟動留下的 .bad、
     * 改不了名還叫原本名字的。還有的時候，它們原本指著哪些檔沒有人知道（[uses]、[pendingBad]）
     */
    private val badFiles = LinkedHashSet<File>()

    /**
     * App 啟動時設定一次；讀進上次留下的紀錄。寫到一半的（.part）那一筆還沒生效（那時候還沒打開目標），刪掉。
     * azu27 第八輪（Claude 小 5）：
     * - 內容讀得出來、但解不開的紀錄：改名成 .bad 留著（之後不再讀）、記下筆數。原本直接略過，什麼都不留、也沒人說。
     * - 列不出資料夾、檔在卻讀不出來、中途出錯：記成「不知道還有哪些紀錄」（[listed] 回傳 false），檔都不動，下次開 App 再讀。
     */
    fun init(dir: File) {
        synchronized(entries) {
            if (this.dir?.absolutePath == dir.absolutePath) return
            this.dir = dir
            entries.clear()
            unlisted = false
            unreadable = 0
            badFiles.clear()
            try {
                dir.mkdirs()
                val list = dir.listFiles()
                if (list == null) {
                    unlisted = true
                    return
                }
                list.forEach { f ->
                    if (f.name.endsWith(".part")) {
                        f.delete()
                    } else if (f.name.endsWith(BAD_SUFFIX)) {
                        // azu27 第十輪（Codex 抽查 A5）：之前啟動留下、還沒處理完的讀不懂的紀錄——下次啟動也算
                        badFiles.add(f)
                    } else if (f.name.endsWith(SUFFIX)) {
                        val text = try {
                            f.readText(Charsets.UTF_8)
                        } catch (ex: Exception) {
                            null
                        }
                        if (text == null) {
                            // 檔在、讀不出來（儲存裝置出錯？）：不是「讀不懂」，不改名；這次當成不知道它指著哪些檔
                            unlisted = true
                        } else {
                            val e = Entry.decode(text)
                            if (e != null) {
                                entries[e.op] = e
                            } else {
                                unreadable++
                                val aside = File(dir, f.name + BAD_SUFFIX)
                                val renamed = try {
                                    f.renameTo(aside)
                                } catch (ex: Exception) {
                                    false
                                }
                                // azu27 第十輪（Codex 抽查 A5）：記下來，還沒處理完之前各處清理都暫停。改不了名的也算（還叫原本的名字）
                                badFiles.add(if (renamed) aside else f)
                            }
                        }
                    }
                }
            } catch (ex: Exception) {
                unlisted = true
            }
        }
    }

    /** 紀錄有沒有整份讀進來（false = 列不出資料夾、或有紀錄檔讀不出來：不知道還有哪些紀錄） */
    fun listed(): Boolean = !unlisted

    /** 還有讀不懂、沒處理完的紀錄嗎（azu27 第十輪，Codex 抽查 A5）。有的話 [uses] 一律回答「還要用」 */
    fun pendingBad(): Boolean = synchronized(entries) { badFiles.isNotEmpty() }

    /**
     * 讀不懂的紀錄可以收掉了（它可能指著的檔都另存出去、或確定沒有了，[AzuBadRecords.sweep] 確認過才叫）：刪掉那些紀錄檔。
     * 刪不掉的留著繼續算；回傳是不是都收掉了
     */
    fun clearBad(): Boolean = synchronized(entries) {
        badFiles.removeAll { f ->
            try {
                f.delete() || !f.exists()
            } catch (ex: Exception) {
                false
            }
        }
        badFiles.isEmpty()
    }

    /** 這次讀紀錄時發現讀不懂（已經改名留著）的筆數；拿走就歸零——開 App 時拿來告訴使用者一次 */
    fun takeUnreadable(): Int = synchronized(entries) { unreadable.also { unreadable = 0 } }

    /** 設定過放紀錄的資料夾了嗎（還沒設定的話 [put] 一律失敗） */
    fun ready(): Boolean = synchronized(entries) { dir != null }

    /** 單元測試用：換一個資料夾重新讀（null = 沒有地方記，記不進去） */
    fun resetForTest(dir: File?) {
        synchronized(entries) {
            this.dir = null
            entries.clear()
            unlisted = false
            unreadable = 0
            badFiles.clear()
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
     * 改一筆「只差修改時間」的紀錄（azu27 第十一輪）：[change] 拿到現在存著的那一筆，回傳要存的樣子（null＝不改）。
     * 「還在不在、改、存」是同一步：這筆剛好被別人收掉的話就不改——不會把收掉的紀錄又寫回來，也不會拿舊的那一份整筆蓋掉別人剛改的。
     * 回傳有沒有改成
     */
    fun amendTimeOnly(op: String, change: (Entry) -> Entry?): Boolean = synchronized(entries) {
        val now = entries[op]?.takeIf { it.timeOnly } ?: return false
        val next = change(now)?.takeIf { it.op == op && it.timeOnly } ?: return false
        put(next)
    }

    /**
     * 使用者自己修正了這些照片的拍攝日期（「修正拍攝日期」，照 EXIF 重算；azu27 第十一輪，Codex 抽查 (i)）：
     * 它們「只差修改時間」的紀錄裡記的「媒體庫該有的拍攝時間」（[Entry.mediaTaken]）作廢——之後系統整卷重掃、App 補媒體庫的時候
     * 只補修改時間，不拿當初記的拍攝時間去蓋使用者改的
     */
    fun userSetTaken(paths: Collection<String>) {
        val wanted = paths.toHashSet()
        val ops = synchronized(entries) { entries.values.filter { it.timeOnly && !it.isUri && it.target in wanted }.map { it.op } }
        ops.forEach { op -> amendTimeOnly(op) { e -> e.copy(mediaTaken = MEDIA_TAKEN_USER).takeIf { it != e } } }
    }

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

    /**
     * 這個檔（救援資料夾或暫存區裡的）還有紀錄要用（不能當成沒人要的清掉、匯出）。
     * 紀錄沒有整份讀進來（[listed] 是 false）的時候不知道誰還要用：一律回傳 true，這次開 App 期間都不動。
     * azu27 第十輪（Codex 抽查 A5）：還有讀不懂、沒處理完的紀錄（[pendingBad]）也一樣——它指著哪些檔沒有人知道，
     * 下次啟動它還在就還是 true，到 [clearBad] 為止
     */
    fun uses(file: File): Boolean = synchronized(entries) {
        if (unlisted) return@synchronized true
        if (badFiles.isNotEmpty()) return@synchronized true
        named(file)
    }

    /**
     * 讀得懂的紀錄裡有沒有哪一筆指著這個檔（只看讀進來的那些，不管 [listed]、[pendingBad]）。
     * 要分出「有紀錄會照著處理它」的地方用這個（azu27 第十輪，Codex 抽查 A5）
     */
    fun named(file: File): Boolean = synchronized(entries) {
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
