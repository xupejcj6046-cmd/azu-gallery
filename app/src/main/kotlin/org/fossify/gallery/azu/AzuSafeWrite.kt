package org.fossify.gallery.azu

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import org.fossify.commons.extensions.getDocumentFile
import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTransfer
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Azu 相簿：硬規則「絕對不能弄壞別人的圖片」。
 *
 * 會把新內容寫進「已經存在的照片」的地方（編輯「儲存」、旋轉非 JPG、調整尺寸、復原原圖）都走這裡：
 * 1. 先寫到同一個資料夾的隱藏暫存檔（`.檔名.azusave.tmp`，媒體庫不會收進去）
 * 2. 檢查暫存檔真的寫完、打得開（大小 > 0、解得出寬高）
 * 3. 原本沒有這個檔：改名成正式檔名。
 *    原本就有這個檔、呼叫的人已經先備份原圖（[replace] 的 allowCopyFallback = true，編輯存檔、調整尺寸、復原原圖都是）：
 *    把確認過的暫存檔內容「寫進」原檔（同一個檔案，不改名蓋過去）。
 *    沒備份的（JPG 改方向標記）照舊用改名一次換上，原檔隨時是完整的。
 *    azu27 第七輪（Codex 第 17 項）：「寫進原檔」會先清空它，跟「直接寫」（[direct]）是同一種風險，所以走同一套交易
 *    （[writeInto] → [directLocked]）：先把原檔現在的內容存一份到 App 裡（寫入前的版本，讀回確認）、記一筆處理中紀錄，
 *    才打開原檔寫、讀回比對雜湊；寫壞了證明得了是自己寫到一半才放回，放不回去就把寫入前的版本匯出；
 *    被砍掉的下次開 App 由 [AzuDirectRecover] 照紀錄救回。存不下寫入前的版本、記不下紀錄就不寫（原檔沒動）。
 *    原本這條路有自己的一套紀錄（[CopyRecord]，只記「要抄進去的新內容」，沒有寫入前的版本；
 *    補抄時原檔只要解不開就拿暫存檔蓋過去）。舊版留下的那種紀錄照舊認，但只有證明得了才補抄（見 [recoverCopy]）。
 *
 * 為什麼不用改名蓋過原檔（azu19～azu25 的做法）：Android 11 的系統檔案層（FUSE）在「改名蓋過已經存在的檔、
 * 又把修改時間改回原本的」之後，有時候一直把舊檔的內容和大小給讀的人——相簿自己和其他 App 都讀到編輯前的圖，
 * 底層的檔其實已經是新的（12/22 試用者回報「按覆蓋會變成沒有編輯過」「其他程式找不到」，Android 11 模擬器約 3 成重現，
 * 放 60 秒以上都沒恢復）。直接寫進同一個檔，讀的人拿到的就是同一個檔案的新內容；媒體庫那一筆（_id）也不會換。
 *
 * 換上之後修改時間是「原本的再加 1 秒」，不是原封不動改回去（12/22 使用者同意的例外）：Google 相簿看修改時間判斷照片有沒有變，
 * 時間一模一樣它就一直顯示快取裡的舊圖（realme Android 16 實測）。EXIF 拍攝日期、媒體庫的拍攝時間照舊不動。
 *
 * 不能直接建暫存檔（例如記憶卡要走系統的文件介面）時回傳 [Result.NO_DIRECT_ACCESS]，呼叫的人改走 [replaceViaSaf]，
 * 還是不行才用 [stageDirect]／[writeDirect]：先在 App 的暫存區寫好、確認好，才打開目標檔整份抄過去
 * （那些寫法在這之前都已經先把原圖備份到 App 裡，見 [AzuOriginals.backup]）。
 */
object AzuSafeWrite {
    /**
     * - [OK]：新內容換上了，而且讀回核對過。只有這個可以照成功收尾（寫修改時間、登記拍攝日期、重掃、清原圖備份）。
     * - [FAILED]：沒存成，目標沒有被換掉。
     * - [NO_DIRECT_ACCESS]：這條路走不通，目標沒動，呼叫的人改走別的寫法。
     * - [PENDING]（azu27 第十六輪，Codex 抽查第十五輪 A1；見決策紀錄「第十六輪審查修正（一）」）：待確認——換到一半、
     *   或換上了卻核對不了（讀不回來、雜湊對不上）。紀錄留著，下次開 App 由救回照紀錄和內容核對接手，日期也由它寫。
     *   呼叫的人不可以照成功收尾，也不可以改走別的寫法（目標現在是什麼樣子不知道），只告訴使用者「還沒確認」。
     *   只有記憶卡那條（[replaceViaSaf]）會回這個。原本這些情況不是回 OK 就是回 FAILED。
     */
    enum class Result { OK, FAILED, NO_DIRECT_ACCESS, PENDING }

    /** 能「重新存圖後寫回同一個格式」的副檔名。其他格式（HEIC、AVIF、GIF、BMP…）寫回去會變成 JPG 內容配錯的副檔名 */
    private val WRITABLE = setOf("jpg", "jpeg", "png", "webp")

    private const val TMP_SUFFIX = ".azusave.tmp"

    /** 每次寫入用不同的暫存檔名，同一張照片同時有兩個寫入（連按兩次旋轉）也不會寫進同一個暫存檔互相蓋掉 */
    private val tmpCounter = java.util.concurrent.atomic.AtomicLong(System.nanoTime() and 0xffffffL)

    /**
     * 同一個檔案的寫入一個一個來：第二次旋轉要讀到第一次轉好的結果，不能兩個同時讀舊檔、各寫各的。
     * 同一張可能寫成 /sdcard/… 或 /storage/emulated/0/…，用實際路徑當鍵，兩種寫法拿到同一把鎖。
     */
    private val locks = HashMap<String, Any>()
    private fun keyOf(path: String): String = try {
        File(path).canonicalPath
    } catch (_: Exception) {
        path
    }

    private fun lockFor(path: String): Any = lockForKey(keyOf(path))

    private fun lockForKey(key: String): Any = synchronized(locks) { locks.getOrPut(key) { Any() } }

    /**
     * azu27 第七輪（Codex 第 9、10 項）：修改時間一律照「寫入前實際讀到的目標檔時間 + 1 秒」算。
     * 第六輪在時間改不上去（記憶卡）時把「這次該有的時間」記在記憶體裡，下一次寫同一張拿記的當「寫入前的時間」：
     * 那跟規則不一樣（寫入前實際的時間已經是上一次寫的當下），而且只記在記憶體，重開 App 之後算出來的又不同。
     * 現在改不上去就留一筆「只差修改時間」的紀錄（[AzuDirectJournal]，重開 App 也在）：
     * 下一次寫同一張之前（這裡）、下次開 App（[AzuDirectRecover]）先把上一次的時間補上——補得上，這次讀到的就是補好的時間；
     * 補不上就照實際讀到的算。目標在那之後又被動過（修改時間、大小跟記下的對不上）就作廢，不補。
     * azu27 第八輪（Codex 第 15 項）：內容雜湊（[shaOf]，整份讀一次）也要跟記下的一樣才補——修改時間本來就容許差 3 秒，
     * 別的 App 剛好在那幾秒內改成一樣大的另一份內容，只看時間、大小會把舊的修改時間補到新的那一份上，
     * 接下來這次寫入又照那個錯的時間 + 1 秒算。紀錄裡沒有雜湊的證明不了，作廢；現在讀不到內容的留著下次再看。
     * azu27 第十一輪（Codex 抽查 B (ii)）：大小不再另外問資料夾，一律用整份讀那一次讀到的（[contentOf]，大小和雜湊是同一次讀取的）。
     * 有些 Android 8.0 的記憶卡，剛換過內容的檔資料夾回報的大小還是舊的：原本先拿它跟記下的比，對不上就當成被動過，
     * 內容明明還是那一份，紀錄卻提前作廢、修改時間補不上
     */
    private fun settlePendingTime(target: String, timeOf: () -> Long, contentOf: () -> AzuHash.Copied?, setTime: (Long) -> Boolean): Long {
        // azu27 第十二輪：回傳這次補成的修改時間（0＝沒有補成任何一筆），見 [settleOwedTime]
        var set = 0L
        for (e in AzuDirectJournal.timeOnly(target)) {
            try {
                val cur = timeOf()
                if (cur <= 0L) continue
                when {
                    AzuMediaDates.sameTime(cur, e.wantTime) -> AzuDirectJournal.remove(e.op)
                    !AzuDirectRecover.sameAsWritten(cur, e.wroteTime) -> AzuDirectJournal.remove(e.op)
                    e.wantSha.isEmpty() -> AzuDirectJournal.remove(e.op)
                    else -> {
                        val content = contentOf()
                        when {
                            // 現在讀不到內容：留著下次再看（這次照實際讀到的時間算）
                            content == null -> Unit
                            // 內容不是那一份（雜湊、讀到的大小都要一樣）、或讀的時候有人正在動它：作廢，不碰
                            content.sha != e.wantSha || content.size != e.wantSize || timeOf() != cur -> AzuDirectJournal.remove(e.op)
                            e.wantTime > 0L && setTime(e.wantTime) -> {
                                AzuDirectJournal.remove(e.op)
                                set = e.wantTime
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        return set
    }

    /**
     * azu27 第十二輪（Codex 抽查：Android 11 以上編輯頁第一次「覆蓋原檔」失敗）：這張上一次沒改成的修改時間現在先補上
     * （在這張的寫入鎖裡，跟 [replace] 一開始做的是同一件事），回傳這次補成的時間（毫秒）；沒有欠的、補不成、目標不在都是 0。
     * 給「先記下這張現在的版本、之後可能要等授權才直接寫」的流程在記版本**之前**叫（[AzuPhotoOp.baselineForSave]、
     * [AzuPhotoOp.versionForWrite]）。原本這些流程先記版本，進了 [replace] 才補：手上已經有系統寫入授權的時候補得成，
     * 修改時間就在記完版本之後變了——改名換不上、退到直接寫的那條，等授權回來核對版本，把自己補的這一下當成「被別人改過」而拒絕
     */
    fun settleOwedTime(target: File): Long = synchronized(lockFor(target.absolutePath)) {
        settlePendingTime(target.absolutePath, { target.lastModified() }, { hashOf(target) }) { setTimeChecked(target, it) }
    }

    /** 這個目標之前留的「只差修改時間」紀錄作廢（內容已經換過，或已經不是那一份） */
    private fun dropPendingTime(target: String) {
        AzuDirectJournal.timeOnly(target).forEach { AzuDirectJournal.remove(it.op) }
    }

    /**
     * 內容換好之後（[replace]、[replaceViaSaf]）：這一張之前留的紀錄作廢；這次該改成 [time] 卻沒改成（[applied] = false），
     * 留一筆新的（Codex 第 9 項：原本沒有任何紀錄，改不上去就算了）。
     * azu27 第十二輪（Codex 抽查 A2、A3）：只記修改時間的事。第十一輪還順便查、記「這份內容在媒體庫的拍攝時間該是什麼」，
     * 給開 App 時補回媒體庫用；App 不再自動寫媒體庫，不查也不記了
     */
    private fun notePendingTime(target: File, time: Long, applied: Boolean, beforeTime: Long) {
        val id = target.absolutePath
        dropPendingTime(id)
        if (applied || time <= 0L) return
        try {
            // azu27 第十一輪（Codex 抽查 B (ii)）：大小和雜湊取自同一次內容讀取。原本大小另外問資料夾：有些 Android 8.0 的記憶卡
            // 剛換上的檔回報的還是舊的大小，記下的大小就跟雜湊講的不是同一份，之後核對（整份讀一次，讀到的大小要跟記的一樣）
            // 一定對不上，紀錄提前作廢。讀不到內容的（雜湊是空的）照舊：之後證明不了，會作廢
            val content = hashOf(target)
            AzuDirectJournal.put(
                AzuDirectJournal.Entry(
                    java.util.UUID.randomUUID().toString(), id, false, target.name, "", 0L, "", beforeTime,
                    // azu27 第八輪（Codex 第 15 項）：連內容雜湊一起記（原本是空的）：之後要補時間的時候才對得出還是不是這一份
                    "", false, content?.size ?: target.length(), content?.sha ?: "", time, processToken, System.currentTimeMillis(),
                    phase = AzuDirectJournal.TIME_NEW, wroteTime = target.lastModified(),
                )
            )
        } catch (_: Exception) {
        }
    }

    /**
     * azu27 第五輪（Codex 第 10 項）：這次寫入實際用的修改時間。內容換過的寫入，修改時間 = 寫入前這個目標檔的時間 + 1 秒
     * （新檔沿用來源的時間，見 [AzuMediaDates.afterSave]），一律在同一個目標檔的寫入鎖裡讀寫入前的時間、算、改、讀回確認。
     * 原本上層在拿到鎖之前就先算好、寫完再改一次：連按兩次旋轉，兩次都讀到同一個舊時間，第二次又把第一次的時間寫回去。
     * 上層之後要補時間（記憶卡上檔案時間改不了，要改媒體庫的；掃描完再補一次）一律透過 [restamp]：那之後這個檔又被寫過就不補。
     */
    class Stamp {
        /** 這次用的修改時間（毫秒，0 = 沒有要改） */
        @Volatile
        var time = 0L
            internal set

        /** 檔案本身的時間有改上去，而且讀回來對得上 */
        @Volatile
        var applied = false
            internal set

        /**
         * azu27 第十七輪（Codex 抽查第十六輪 B1、B2）：這次是待確認（[Result.PENDING]），上層已經照待確認處理了
         * （單張當場說、批次最後統一說）——再往上的呼叫端不要當成失敗再說一次、不要算進失敗數。上層自己設
         */
        @Volatile
        var pending = false

        @Volatile
        internal var gen = 0L

        @Volatile
        internal var key: String? = null

        /**
         * azu27 第七輪（Codex 第 17 項）：這次寫入如果是「打開目標寫」的交易（[directLocked]），它的結果。
         * 沒寫成時上層照它說原因（救援資料夾滿了、存不下寫入前的版本、寫壞了放回去了／匯出到哪裡）
         */
        @Volatile
        var direct: DirectResult? = null
            internal set
    }

    private val writeGens = HashMap<String, Long>()
    private var writeGenCounter = 0L

    /** 在目標檔的寫入鎖裡、新內容換上之後呼叫：記一次寫入，把修改時間改成 [time] 並讀回確認，記到 [stamp] */
    private fun stampWritten(target: File, time: Long, stamp: Stamp?, beforeTime: Long) {
        val key = keyOf(target.absolutePath)
        val gen = synchronized(writeGens) { (++writeGenCounter).also { writeGens[key] = it } }
        val applied = setTimeChecked(target, time)
        notePendingTime(target, time, applied, beforeTime)
        stamp?.let {
            it.time = if (time > 0L) time else 0L
            it.applied = applied
            it.gen = gen
            it.key = key
        }
    }

    /** 改檔案的修改時間並讀回確認（差不到 1 秒才算，見 [AzuMediaDates.sameTime]）；[time] 不知道（0）不動、回傳 false */
    internal fun setTimeChecked(target: File, time: Long): Boolean {
        if (time <= 0L) return false
        return try {
            target.setLastModified(time) && AzuMediaDates.sameTime(target.lastModified(), time)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 上層補時間：[stamp] 記的那次寫入之後，這個檔沒有再被寫過，才在同一把寫入鎖裡做 [action]（拿到那次用的時間）。
     * 回傳有沒有做。[stamp] 沒有記到時間（新檔不知道來源時間、寫入沒成功）不做
     */
    fun restamp(path: String, stamp: Stamp?, action: (Long) -> Unit): Boolean {
        if (stamp == null || stamp.time <= 0L) return false
        val key = stamp.key ?: return false
        return synchronized(lockFor(path)) {
            val latest = keyOf(path) == key && synchronized(writeGens) { writeGens[key] == stamp.gen }
            if (latest) action(stamp.time)
            latest
        }
    }

    /**
     * 這次開 App 的代號，寫進「抄進原檔」的紀錄。下次開 App（換了代號）看到別的代號，就知道那筆是上次閃退留下的，
     * 不用等 1 分鐘、馬上補抄；同一個代號是這次正在抄的，不碰。
     */
    internal val processToken: String = java.util.UUID.randomUUID().toString()

    /** 開 App 時補抄好的照片：[mtime] 是補抄完檔案該有的修改時間（原本的再加 1 秒，見 AzuMediaDates.afterContentChange） */
    class Recovered(val path: String, val mtime: Long)

    /**
     * 「正在把暫存檔抄進原檔」的紀錄。暫存檔的大小和 SHA-256 是 EXIF 抄好、確認解得開之後量的：補抄前先對，
     * 暫存檔被截短或改過就不拿它蓋原檔。[mtime] 是原檔原本的修改時間，補抄完改成它再加 1 秒（拍攝日期硬規則的例外，見 AzuMediaDates.afterContentChange）。
     */
    internal class CopyRecord(val tmp: File, val target: File, val token: String, val length: Long, val sha256: String, val mtime: Long) {
        fun encode() = listOf(tmp.absolutePath, target.absolutePath, token, length.toString(), sha256, mtime.toString()).joinToString("\n")

        companion object {
            /** 看不懂（行數不對、數字壞掉；也包括 12/22 開發版只有兩行的舊格式）回傳 null */
            fun decode(text: String): CopyRecord? {
                val l = text.lines().map { it.trim() }
                if (l.size < 6 || l[0].isEmpty() || l[1].isEmpty() || l[2].isEmpty() || l[4].length != 64) return null
                val length = l[3].toLongOrNull() ?: return null
                val mtime = l[5].toLongOrNull() ?: return null
                return CopyRecord(File(l[0]), File(l[1]), l[2], length, l[4], mtime)
            }
        }
    }

    /**
     * 寫到一半被系統砍掉時，暫存檔會留在照片的資料夾裡（隱藏檔、媒體庫看不到，但佔空間）。
     * 寫之前在 App 自己的資料夾記一筆「暫存檔在哪」，寫完刪掉這筆；下次開 App 照紀錄清掉殘留的暫存檔。
     */
    @Volatile
    private var journalDir: File? = null

    // 記憶卡（SAF）那份紀錄放在不會被系統雲端備份帶走的地方（裡面有資料夾和檔名；還原到別台手機也不該照著動檔案）
    @Volatile
    private var safDir: File? = null

    // 「正在把暫存檔抄進原檔」的紀錄（有照片的完整路徑，放在不會被雲端備份帶走的地方：還原到別台手機不該照著動檔案）
    @Volatile
    private var copyDir: File? = null

    // azu27 第七輪（Codex 第 17 項）：[replace] 寫進既有檔要用的救援資料夾、處理中紀錄的位置（跟 [direct] 的呼叫端用的是同一個）
    @Volatile
    private var rescueHome: File? = null

    @Volatile
    private var directHome: File? = null

    fun init(filesDir: File, noBackupDir: File = filesDir) {
        journalDir = File(filesDir, "azu_safe_write")
        safDir = File(noBackupDir, "azu_safe_write_saf")
        copyDir = File(noBackupDir, "azu_safe_write_copy")
        rescueHome = File(filesDir, RESCUE_DIR)
        directHome = File(noBackupDir, DIRECT_JOURNAL_DIR)
        // azu27 第十八輪：還沒開放任何寫入之前，照磁碟上的交換紀錄重建「先不再寫」的清單
        rebuildUnconfirmed()
    }

    /** 直接寫的處理中紀錄放的資料夾名稱（在 noBackupFilesDir 底下） */
    const val DIRECT_JOURNAL_DIR = "azu_direct_pending"

    /** 單元測試用：[replace] 寫進既有檔時，換掉「打開目標」這一步（模擬寫到一半斷掉、被砍掉） */
    @Volatile
    internal var openTargetForTest: ((File) -> OutputStream?)? = null

    /**
     * 寫入前媒體庫的拍攝時間狀態（[AzuDirectJournal.takenCode]；[AzuTempFiles] 設定）。[replace] 寫進既有檔時記進處理中紀錄，
     * 被砍掉、救回之後核對用（跟 azuDirectTarget 的 takenOf 一樣）
     */
    @Volatile
    var takenProbe: ((String) -> String)? = null

    /**
     * 有沒有人在意這個路徑「寫入前是哪一份」（[AzuTempFiles] 設定成「這個路徑有沒有留原圖備份」）。
     * 在意的，改名換上、記憶卡換上之前也先算一次目標的雜湊（打開目標寫的那條本來就會算）
     */
    @Volatile
    var tracked: ((String) -> Boolean)? = null

    /**
     * 目標的內容換好之後、還在寫入鎖裡叫（[AzuTempFiles] 設定）：路徑、寫入前的內容（原本沒有這個檔、或不知道是 null）、
     * 這次寫進去的內容（不知道是 null）。原圖備份用它記「App 最後寫進這個路徑的是哪一份」（Codex 第 11 項）
     */
    @Volatile
    var onWritten: ((String, AzuHash.Copied?, AzuHash.Copied?) -> Unit)? = null

    private fun written(path: String?, before: AzuHash.Copied?, wrote: AzuHash.Copied?) {
        if (path == null) return
        settleLeftovers(path, wrote)
        try {
            onWritten?.invoke(path, before, wrote)
        } catch (_: Exception) {
        }
    }

    /**
     * 記憶卡交換走不通、退回別的寫法時留下的暫存檔（azu27 第十六輪，Codex 抽查第十五輪 A2）。它是驗證過的編輯成果，
     * [AzuDocSwap.replace] 不再刪它；[content] 是它的大小和雜湊。同一張接下來用別的寫法寫成、寫進去的內容跟它一模一樣，
     * 才刪它、收紀錄（[settleLeftovers]）——那時目標已經讀回核對過（規則 (b)）。沒寫成、對不上、App 先被砍掉的，
     * 紀錄還在，下次開 App 由救回改名成「-編輯後」留著
     */
    private class Leftover(val docs: AzuDocSwap.Docs, val names: AzuDocSwap.Names, val journal: File?, val content: AzuHash.Copied)

    private val leftovers = HashMap<String, ArrayList<Leftover>>()

    /**
     * azu27 第十七輪（Codex 抽查第十六輪，盲點 3）：這次 App 開著期間存到「待確認」的照片（[keyOf] → 那一筆交換紀錄的檔名）。
     * 待確認的那一刻，目標可能已經是新內容，可是該有的日期還沒補（修改時間是寫檔當下的時間、拍攝時間的登記已經撤掉），
     * 換下來的原檔也可能還在。這時同一張再寫一次，會拿寫檔當下的時間當「原本的修改時間」去加 1 秒、拿可能被重掃洗掉的拍攝時間當原本的值，
     * 第一次的紀錄之後也對不上目標。所以救回把那筆紀錄收掉之前（[recoverSafIn]），這張的每一種寫法都不開始：
     * [replace]、[replaceInDocs] 回 PENDING，[direct] 回 [Why.BLOCKED]。
     * （第十七輪只記在記憶體裡、App 重開就擋不到；第十八輪起見下一段）
     *
     * azu27 第十八輪（Codex 抽查第十七輪 A）：上面括號裡那個洞比寫的大——超過 60 秒重開但背景的救回還沒輪到、救回沒做成
     * （記憶卡授權失效、目標讀不到）也一樣擋不到。交換紀錄本來就在磁碟上，所以：
     * - 開 App 時（[init]，還沒開放任何寫入）照磁碟上的紀錄重建這份清單（[rebuildUnconfirmed]）：每一筆讀得懂的紀錄，它的目標都先不寫。
     *   存到一半就被砍掉的（沒來得及回待確認）、沒存成留著暫存檔的也算——重開之後分不出來，一律等救回處理完。
     * - 放行只看一件事：那筆紀錄的檔不在了（救回收掉、存檔自己收掉）。查的時候順便把不在的拿掉（[isUnconfirmedKey]），
     *   不靠每個收紀錄的地方記得通知。
     * - 被擋到的時候請外面再跑一次救回（[recheck]）：同一次開著期間等過 60 秒就能處理，不用把 App 關掉再開。
     * 一張照片可以有不只一筆（上一次沒存成留著的、這次待確認的），所以值是一組紀錄檔名
     */
    private val unconfirmed = HashMap<String, HashSet<String>>()

    /** [rebuildUnconfirmed] 已經照哪個資料夾重建過（一次開著期間只做一次：之後磁碟上多出來的紀錄可能是正在存的那張） */
    private var unconfirmedFrom: String? = null

    /** 救回不碰這麼新的紀錄（可能是現在正在存的那張） */
    private const val RECORD_QUIET_MS = 60_000L

    /**
     * 有照片因為 [unconfirmed] 被擋下來、或剛存到待確認時叫（[AzuTempFiles] 設定）：請在背景再跑一次記憶卡存檔的救回。
     * 參數：最少要等幾毫秒再跑（擋著它的紀錄還太新、救回現在不會碰）。不可以在叫的這條執行緒上直接做——這時還拿著那張的寫入鎖
     */
    @Volatile
    var recheck: ((Long) -> Unit)? = null

    private fun noteUnconfirmed(path: String, record: String) {
        synchronized(unconfirmed) { unconfirmed.getOrPut(keyOf(path)) { HashSet() }.add(record) }
        askRecheck(listOf(record))
    }

    private fun isUnconfirmed(path: String): Boolean = isUnconfirmedKey(keyOf(path))

    private fun isUnconfirmedKey(key: String): Boolean {
        val dir = safJournalDir()
        val left = synchronized(unconfirmed) {
            val records = unconfirmed[key] ?: return false
            records.removeAll { dir == null || !File(dir, it).exists() }
            if (records.isEmpty()) {
                unconfirmed.remove(key)
                return false
            }
            records.toList()
        }
        askRecheck(left)
        return true
    }

    private fun askRecheck(records: List<String>) {
        val hook = recheck ?: return
        val dir = safJournalDir() ?: return
        val newest = records.maxOfOrNull { File(dir, it).lastModified() } ?: return
        val wait = (RECORD_QUIET_MS + 1000L - (System.currentTimeMillis() - newest)).coerceIn(0L, RECORD_QUIET_MS + 1000L)
        try {
            hook(wait)
        } catch (_: Exception) {
        }
    }

    /** 開 App 時照磁碟上的交換紀錄重建 [unconfirmed]。讀不懂、檔名對不上的紀錄不知道指的是哪一張，略過（救回也不碰它們） */
    private fun rebuildUnconfirmed() {
        val dir = safDir ?: return
        synchronized(unconfirmed) {
            if (unconfirmedFrom == dir.absolutePath) return
            unconfirmedFrom = dir.absolutePath
        }
        try {
            dir.listFiles()?.forEach { entry ->
                if (!entry.isFile || entry.name.endsWith(PART_SUFFIX)) return@forEach
                try {
                    val record = AzuDocSwap.Record.decode(entry.readText()) ?: return@forEach
                    val names = record.names
                    if (!names.wellFormed() || entry.name != safRecordName(record.parentPath, names.tmp)) return@forEach
                    synchronized(unconfirmed) { unconfirmed.getOrPut(keyOf("${record.parentPath}/${names.target}")) { HashSet() }.add(entry.name) }
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * 記憶卡的文件網址（content://com.android.externalstorage.documents/…/document/<磁碟區>:<相對路徑>）對回實際路徑
     * /storage/<磁碟區>/<相對路徑>（azu27 第十八輪，Codex 抽查第十七輪）。commons 的 getRealPathFromURI 只對得回內部儲存空間（primary），
     * 記憶卡的對不回來時原本拿網址當鍵：跟用路徑寫同一張的不是同一把寫入鎖、操作鎖，[unconfirmed] 也擋不到。
     * 只認這一種網址、格式有一點不對就回 null（照舊用網址當鍵）；primary 的交給 getRealPathFromURI，這裡不猜
     */
    fun pathOfDocumentUri(uri: String): String? {
        val prefix = "content://com.android.externalstorage.documents/"
        if (!uri.startsWith(prefix)) return null
        val rest = uri.substring(prefix.length).substringBefore('?').substringBefore('#')
        val encoded = when {
            rest.startsWith("document/") -> rest.removePrefix("document/")
            rest.startsWith("tree/") && rest.contains("/document/") -> rest.substringAfter("/document/")
            else -> return null
        }
        if (encoded.isEmpty() || encoded.contains('/')) return null
        val id = try {
            java.net.URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            return null
        }
        val volume = id.substringBefore(':', "")
        val rel = id.substringAfter(':', "")
        if (!Regex("[0-9A-Za-z-]+").matches(volume) || volume.equals("primary", true) || volume.equals("home", true)) return null
        if (rel.isEmpty() || rel.contains('\u0000') || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return "/storage/$volume/$rel"
    }

    private fun noteLeftover(path: String, leftover: Leftover) = synchronized(leftovers) {
        leftovers.getOrPut(keyOf(path)) { ArrayList() }.add(leftover)
    }

    /**
     * [path] 的內容換好之後叫（在那張的寫入鎖裡，[written]）：這張之前登記的暫存檔，跟這次寫進去的內容（[wrote]）一模一樣的收掉。
     * 不一樣、不知道這次寫了什麼的不碰（留給救回）；不管哪一種，登記都拿掉——之後再寫進這張的已經是別的操作
     */
    private fun settleLeftovers(path: String, wrote: AzuHash.Copied?) {
        val mine = synchronized(leftovers) { leftovers.remove(keyOf(path)) } ?: return
        if (wrote == null) return
        for (l in mine) {
            try {
                if (l.content != wrote) continue
                // azu27 第十七輪（Codex 抽查第十六輪 A2）：刪之前重讀「現在」叫這個名字的檔，大小和雜湊還是登記的那一份才刪。
                // 原本只比登記時記住的雜湊、只看檔名在不在：App 開著期間別的程式把它換成別的檔（檔名一樣），會被當成暫存檔刪掉。
                // 讀不到、對不上的不刪，紀錄也跟著留著（下面的 settled 要它不在才收），下次開 App 由救回改成看得到的名字
                if (AzuDocSwap.seenOf(l.docs, l.names.tmp) == AzuDocSwap.Seen.YES) {
                    if (hashOfDoc(l.docs, l.names.tmp) != l.content) continue
                    l.docs.delete(l.names.tmp)
                }
                if (AzuDocSwap.settled(l.docs, l.names)) l.journal?.delete()
            } catch (_: Exception) {
            }
        }
    }

    /** 整份讀一次：那一次讀到的位元組數和雜湊（兩個是同一次讀取的；打不開、讀不到是 null） */
    internal fun readOnce(open: () -> java.io.InputStream?): AzuHash.Copied? = try {
        var size = -1L
        AzuHash.sha256(open) { size = it }?.let { AzuHash.Copied(size, it) }
    } catch (_: Exception) {
        null
    }

    /** 這個檔現在的大小和雜湊（一塊一塊讀；不在、讀不到是 null） */
    internal fun hashOf(file: File): AzuHash.Copied? = try {
        if (file.isFile) {
            var size = -1L
            AzuHash.sha256({ file.inputStream() }) { size = it }?.let { AzuHash.Copied(size, it) }
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }

    /** 改名換上、記憶卡換上之前：有人在意才算目標現在的雜湊（讀不到是 null） */
    private fun hashIfTracked(target: File): AzuHash.Copied? = try {
        if (tracked?.invoke(target.absolutePath) == true) hashOf(target) else null
    } catch (_: Exception) {
        null
    }

    /**
     * 改名換上、記憶卡換上之前（還沒動目標）：呼叫的人給了「要蓋掉的應該是哪一份」（[expect]）就核對，
     * 回傳（可不可以換, 目標現在的雜湊）。不是那一份回傳不可以，並在 [stamp] 記下原因
     */
    private fun checkExpected(target: File, expect: AzuHash.Copied?, stamp: Stamp?): Pair<Boolean, AzuHash.Copied?> {
        if (expect == null) return true to hashIfTracked(target)
        val now = hashOf(target)
        if (now == expect) return true to now
        stamp?.direct = DirectResult(Direct.FAILED, Why.CHANGED)
        return false to now
    }

    /** 這個路徑被 App 寫過幾次（同一次開 App 期間；[AzuPhotoOp] 拿來看「等授權的期間有沒有別的操作寫過」） */
    internal fun writeGen(path: String): Long = synchronized(writeGens) { writeGens[keyOf(path)] ?: 0L }

    private fun journalFor(tmp: File): File? = journalDir?.let { File(it, Integer.toHexString(tmp.absolutePath.hashCode()) + ".txt") }

    private fun copyJournalFor(tmp: File): File? = copyDir?.let { File(it, Integer.toHexString(tmp.absolutePath.hashCode()) + ".txt") }

    private fun isOurTmp(f: File) = f.name.startsWith(".") && f.name.endsWith(TMP_SUFFIX)

    /**
     * 看檔案系統的幾個動作（azu27 第十二輪，Codex 抽查 A-5；單元測試可以換掉，模擬記憶卡、資料夾一時讀不到）。
     * [mounted]：這個資料夾所在的儲存空間現在掛著嗎（見 [tmpSeen]）。
     * [size]：把檔案打開來量的大小；打不開（現在讀不到、不在）是 null
     */
    internal class Probe(
        val isFile: (File) -> Boolean = { it.isFile },
        val list: (File) -> Array<String>? = { it.list() },
        val mounted: (File) -> Boolean = { volumeMounted(it) },
        val size: (File) -> Long? = { openedSize(it) },
    )

    @Volatile
    internal var probe = Probe()

    /**
     * [dir] 所在的儲存空間現在掛著嗎：系統說那個位置的儲存空間是掛著的（唯讀也算）才算。
     * App 自己的內部儲存（/data 底下）App 在跑就一定在，算掛著。問不出來、系統不認得的位置（例如 /storage 本身）算沒掛著
     */
    private fun volumeMounted(dir: File): Boolean = try {
        val data = android.os.Environment.getDataDirectory().canonicalPath
        val path = dir.canonicalPath
        if (path == data || path.startsWith(data + File.separator)) {
            true
        } else {
            val state = android.os.Environment.getExternalStorageState(dir)
            state == android.os.Environment.MEDIA_MOUNTED || state == android.os.Environment.MEDIA_MOUNTED_READ_ONLY
        }
    } catch (_: Throwable) {
        false
    }

    /** 把檔案打開來量大小；打不開是 null。File.length() 在檔案讀不到的時候回傳 0，跟「真的是空的」分不出來 */
    private fun openedSize(f: File): Long? = try {
        RandomAccessFile(f, "r").use { it.length() }
    } catch (_: Exception) {
        null
    }

    /** [f] 現在的大小（打開來量，[Probe.size]）；現在讀不到是 null——不能當成空的 */
    internal fun sizeNow(f: File): Long? = try {
        probe.size(f)
    } catch (_: Exception) {
        null
    }

    /**
     * 照片資料夾裡的暫存檔現在在不在，分三種（azu27 第十二輪，Codex 抽查 A-5）。
     * 原本只問 File.isFile／exists：記憶卡、資料夾一時讀不到的時候也回答「不在」，跟真的不在分不出來。
     * - 在：看得到這個檔。
     * - 確定不在：往上找到第一個列得出來的資料夾，裡面沒有下一層的名字（不分大小寫），而且那個資料夾所在的儲存空間現在掛著
     *   （[Probe.mounted]）。記憶卡拔掉的時候 /storage 也列得出來、裡面也沒有那張卡的名字，所以光是「列不到」不算數。
     * - 無法確認：其他全部——名字在卻不是看得到的檔、一路往上都列不出來、儲存空間沒掛著、中途出錯
     */
    internal fun tmpSeen(tmp: File): AzuDocSwap.Seen = try {
        val p = probe
        if (p.isFile(tmp)) {
            AzuDocSwap.Seen.YES
        } else {
            var seen = AzuDocSwap.Seen.UNKNOWN
            var child = tmp.absoluteFile
            var dir = child.parentFile
            while (dir != null) {
                val names = p.list(dir)
                if (names != null) {
                    val name = child.name
                    if (names.none { it.equals(name, ignoreCase = true) } && p.mounted(dir)) seen = AzuDocSwap.Seen.NO
                    break
                }
                child = dir
                dir = dir.parentFile
            }
            seen
        }
    } catch (_: Exception) {
        AzuDocSwap.Seen.UNKNOWN
    }

    /**
     * 開 App 時呼叫（背景）：上次寫到一半留下的東西。
     * - 抄進原檔抄到一半（有「抄」的紀錄、而且是上次開 App 留下的）：馬上處理，見 [recoverCopy]。
     * - 其他暫存檔：沒寫完的，超過 1 分鐘的刪掉（避免碰到正在寫的）。
     * [verify] 檢查原檔是不是一張完整的圖（預設解得出寬高；單元測試可以換掉）。
     * 回傳補抄過、內容換了的照片：呼叫的人要換縮圖鍵、請媒體庫重新掃描，
     * 檔案時間改不回去（[Recovered.mtime] 跟檔案對不上）時把媒體庫的日期改回去。
     */
    fun cleanupLeftovers(verify: (File) -> Boolean = ::decodes, setAside: ((String) -> Unit)? = null): List<Recovered> {
        val now = System.currentTimeMillis()
        val recovered = ArrayList<Recovered>()
        val inUse = copyRecordsInUse()
        copyDir?.listFiles()?.forEach { entry ->
            // 紀錄先寫成 .part、寫好 fsync 才改名成 .txt：.part 是正在寫（或寫到一半被砍）的，不當紀錄看
            if (!entry.name.endsWith(".txt")) {
                if (now - entry.lastModified() > 60_000L) entry.delete()
                return@forEach
            }
            // azu27 第十一輪（Codex 抽查 A-5）：讀不出來不等於壞掉的紀錄——留著，下次開 App 再讀（它記著的暫存檔因為這筆還在，
            // 下面那段也不會刪）。原本讀失敗跟解不開一樣直接刪掉這筆：抄到一半的照片就沒有人補，那次編輯的結果（暫存檔）接著也被清掉
            val text = try {
                entry.readText()
            } catch (_: Exception) {
                return@forEach
            }
            val rec = try {
                CopyRecord.decode(text)
            } catch (_: Exception) {
                null
            }
            // azu27 第十四輪（Codex 抽查第十三輪 A5）：這筆照不了（解不開、目標檔名對不上、記的不是靠它護著的那個暫存檔，[copyRecordFits]）。
            // 有暫存檔紀錄靠它護著（[copyRecordsInUse]）、或不知道有沒有（暫存檔紀錄讀不出來）的不刪，留著繼續護著暫存檔，
            // 下面那段照暫存檔紀錄記的位置處理（[rescueBrokenCopy]：另存好才清）。沒有人靠它的照舊收掉。
            // 原本照不了就刪：同一次清理輪到暫存檔紀錄時已經沒有紀錄護著，暫存檔被當成一般殘留刪掉——原檔可能已經抄到一半，
            // 那是那次編輯唯一完整的一份
            if (rec == null || !copyRecordFits(rec, inUse?.get(entry.name))) {
                if (inUse != null && entry.name !in inUse) entry.delete()
                return@forEach
            }
            if (rec.token == processToken) return@forEach
            try {
                // 跟正常存檔拿同一把鎖：開 App 的同時剛好在存同一張，不會兩邊交錯寫
                synchronized(lockFor(rec.target.absolutePath)) {
                    if (entry.exists()) {
                        recoverCopy(rec, entry, verify, setAside)?.let { recovered.add(Recovered(it, AzuMediaDates.afterContentChange(rec.mtime))) }
                    }
                }
            } catch (_: Exception) {
                // 讀寫出錯：紀錄留著，下次開 App 再試（暫存檔也因為有紀錄而不會被下面那段刪掉）
            }
        }
        journalDir?.listFiles()?.forEach { entry ->
            if (now - entry.lastModified() < 60_000L) return@forEach
            try {
                val tmp = File(entry.readText().trim())
                // 還在等著抄進原檔的暫存檔不能刪（上面那段會處理）；直接寫的處理中紀錄還指著的也不能刪（[AzuDirectRecover] 要拿它比對、匯出）
                val copyEntry = copyJournalFor(tmp)
                val copying = copyEntry?.exists() == true
                // azu27 第十四輪（Codex 抽查第十三輪 A5）：護著它的補抄紀錄照不了（上面那段留著沒刪的）：照這筆記的位置處理，見 [rescueBrokenCopy]。
                // 補抄紀錄讀不出來的話這裡丟例外，兩筆都留著（見最下面）
                if (copying && isOurTmp(tmp)) {
                    val text = copyEntry!!.readText()
                    val rec = try {
                        CopyRecord.decode(text)
                    } catch (_: Exception) {
                        null
                    }
                    if (rec == null || !copyRecordFits(rec, tmp.absolutePath)) {
                        rescueBrokenCopy(tmp, copyEntry!!, entry, setAside)
                        return@forEach
                    }
                }
                val waiting = copying || AzuDirectJournal.uses(tmp)
                // azu27 第十二輪（Codex 抽查 A-5）：暫存檔現在在不在分三種（[tmpSeen]）。看得到的才刪；看不出來的（記憶卡、資料夾
                // 一時讀不到）不碰，這筆紀錄也留著（[keepsTmpEntry]）。原本看不到就當成不在、把紀錄收掉：等它又看得到，
                // 已經沒有人記得它——不會被另存出去，也不會再被清掉
                var seen = if (isOurTmp(tmp)) tmpSeen(tmp) else AzuDocSwap.Seen.NO
                if (seen == AzuDocSwap.Seen.YES && !waiting && tmp.delete()) seen = AzuDocSwap.Seen.NO
                if (keepsTmpEntry(tmp, copying, seen)) return@forEach
            } catch (_: Exception) {
                // azu27 第十一輪（Codex 抽查 A-5）：這筆紀錄讀不出來（或處理到一半出錯）——它記著哪個暫存檔不知道，
                // 不能當成沒事把紀錄刪掉（原本照刪：照片資料夾裡那個暫存檔就再也沒有人記得，也不會被另存出去）。留著，下次開 App 再讀
                return@forEach
            }
            entry.delete()
        }
        return recovered
    }

    /**
     * 補抄紀錄照得了嗎（azu27 第十四輪，Codex 抽查第十三輪 A5）：暫存檔是我們的、跟目標在同一個資料夾、檔名是目標的
     * （原本 [recoverCopy] 開頭的檢查），而且暫存檔紀錄靠它護著的是同一個暫存檔（[named]：那個暫存檔的路徑；沒有人靠它是 null，不比）。
     * 補抄紀錄的檔名就是暫存檔路徑的雜湊（[copyJournalFor]），內容記的卻是別的暫存檔＝第一行壞了
     */
    private fun copyRecordFits(rec: CopyRecord, named: String?): Boolean {
        val tmp = rec.tmp
        val target = rec.target
        val valid = isOurTmp(tmp) && tmp.parentFile == target.parentFile &&
            (tmp.name.startsWith("." + AzuNames.tmpStem(target.name) + ".") || tmp.name.startsWith("." + target.name.take(80) + ".")) // 後者：舊版留下的紀錄
        return valid && (named == null || named == tmp.absolutePath)
    }

    /**
     * 暫存檔紀錄記著的暫存檔各靠哪一筆補抄紀錄護著：補抄紀錄的檔名 → 暫存檔的路徑（azu27 第十四輪）。
     * 有暫存檔紀錄讀不出來（不知道它記著哪個）、紀錄資料夾在卻列不出來，回傳 null
     */
    private fun copyRecordsInUse(): Map<String, String>? {
        val dir = journalDir ?: return emptyMap()
        val list = dir.listFiles() ?: return if (dir.exists()) null else emptyMap()
        val out = HashMap<String, String>()
        list.forEach { entry ->
            val tmp = try {
                File(entry.readText().trim())
            } catch (_: Exception) {
                return null
            }
            copyJournalFor(tmp)?.let { out[it.name] = tmp.absolutePath }
        }
        return out
    }

    /** 暫存檔名推回原檔名：「.原檔名.計數.azusave.tmp」→「原檔名」（給另存的檔名用；可能被截短過） */
    private fun nameOfTmp(tmp: File): String =
        tmp.name.removePrefix(".").removeSuffix(TMP_SUFFIX).substringBeforeLast('.').ifEmpty { tmp.name }

    /**
     * 補抄紀錄照不了（[copyRecordFits]）、暫存檔紀錄還記著它護著的暫存檔 [tmp]（azu27 第十四輪，Codex 抽查第十三輪 A5）：
     * 照暫存檔紀錄記的位置看。確定不在：兩筆紀錄收掉。看不出來：都留著，下次再看。在：原檔可能已經抄到一半，
     * 這是那次編輯唯一完整的一份——另存成「原檔名-編輯後-可能不完整」（另存會讀回核對），存好才刪暫存檔和兩筆紀錄、
     * 告訴使用者；存不出去都留著，下次再試。原檔不碰（紀錄壞了，證明不了它停在抄到一半的樣子）
     */
    private fun rescueBrokenCopy(tmp: File, copyEntry: File, entry: File, setAside: ((String) -> Unit)?) {
        val name = nameOfTmp(tmp)
        synchronized(lockFor(File(tmp.parentFile, name).absolutePath)) {
            when (tmpSeen(tmp)) {
                AzuDocSwap.Seen.NO -> {
                    copyEntry.delete()
                    entry.delete()
                    return
                }
                AzuDocSwap.Seen.UNKNOWN -> return
                AzuDocSwap.Seen.YES -> Unit
            }
            val export = exporter ?: return
            val saved = try {
                export(AzuRescueCopy.Request(tmp, AzuRescueCopy.damagedName(AzuRescueCopy.editedName(name))))
            } catch (_: Exception) {
                null
            } ?: return
            tmp.delete()
            copyEntry.delete()
            entry.delete()
            try {
                setAside?.invoke(saved.name)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 開 App 清殘留時，這筆暫存檔紀錄要不要留著（azu27 第十輪，Codex 抽查 A5）：暫存檔還在（直接寫的紀錄讀不懂、沒讀全所以不敢刪，
     * 或剛才沒刪成），而且沒有別的紀錄記得它（等著抄進原檔的有自己的紀錄；讀得懂的直接寫紀錄指著的，救回時會照紀錄處理）。
     * 原本一律刪掉這筆：照片資料夾裡那個隱藏的暫存檔就再也沒有人記得——它可能是那次編輯唯一的一份，也沒有人會把它另存出去。
     * azu27 第十二輪（Codex 抽查 A-5）：[seen] 是暫存檔現在在不在（[tmpSeen]；剛刪成的算不在）。確定不在才收掉這筆；
     * 看不出來的留著（原本問 File.exists，讀不到也算不在）
     */
    private fun keepsTmpEntry(tmp: File, copying: Boolean, seen: AzuDocSwap.Seen): Boolean {
        if (!isOurTmp(tmp)) return false
        // azu27 第十三輪（Codex 抽查第十二輪 A5）：還等著抄進原檔的（有「抄」紀錄）：暫存檔確定不在才收這筆，其他都留著——
        // 補抄那一段看不出來的時候兩筆紀錄都留（原本有「抄」紀錄就收這筆，只剩一筆護著）
        if (copying) return seen != AzuDocSwap.Seen.NO
        return when (seen) {
            AzuDocSwap.Seen.NO -> false
            AzuDocSwap.Seen.UNKNOWN -> true
            AzuDocSwap.Seen.YES -> !AzuDirectJournal.named(tmp)
        }
    }

    /**
     * 暫存檔紀錄還記著、而且還在的照片資料夾暫存檔，連記著它的那筆紀錄：（暫存檔, 紀錄）。等著抄進原檔的不算（有自己的紀錄、自己的救回）。
     * 紀錄資料夾在、卻列不出來回傳 null（不知道有哪些）。
     * azu27 第十輪（Codex 抽查 A5）：直接寫的紀錄有讀不懂的時候，[AzuBadRecords.sweep] 把這些另存出去才刪。
     * azu27 第十一輪（Codex 抽查 A-5）：有任何一筆紀錄讀不出來也回傳 null——它記著哪個暫存檔不知道，就是沒盤點完。
     * 原本讀失敗的那一筆直接略過、照樣回傳其他的：呼叫的人以為都處理完了，把讀不懂的直接寫紀錄收掉、清理恢復平常的樣子，
     * 等那筆紀錄又讀得出來，它記著的暫存檔（可能是那次編輯唯一的一份）就被當成一般殘留刪掉。
     * azu27 第十二輪（Codex 抽查 A-5）：紀錄讀得出來、它記著的暫存檔現在卻看不出來在不在（[tmpSeen]：記憶卡、資料夾一時讀不到），
     * 也回傳 null。原本問 File.isFile，讀不到就當成不在、略過：一樣是呼叫的人以為都處理完了，等它又看得到就被刪掉
     */
    internal fun leftoverTmps(): List<Pair<File, File>>? {
        val dir = journalDir ?: return emptyList()
        val list = dir.listFiles() ?: return if (dir.exists()) null else emptyList()
        val out = ArrayList<Pair<File, File>>()
        list.forEach { entry ->
            val tmp = try {
                File(entry.readText().trim())
            } catch (_: Exception) {
                return null
            }
            if (!isOurTmp(tmp) || copyJournalFor(tmp)?.exists() == true) return@forEach
            when (tmpSeen(tmp)) {
                AzuDocSwap.Seen.YES -> out.add(tmp to entry)
                AzuDocSwap.Seen.NO -> Unit
                AzuDocSwap.Seen.UNKNOWN -> return null
            }
        }
        return out
    }

    /** 舊紀錄補抄：原檔的修改時間可以比紀錄寫好的時間早多少（兩邊時鐘、時間精度的誤差） */
    internal const val COPY_SLACK_MS = 3000L

    /** 舊紀錄補抄：原檔的修改時間最晚可以比紀錄寫好的時間晚多少（抄一張照片要的時間；更晚的就是之後又被別人動過） */
    internal const val COPY_WINDOW_MS = 60_000L

    /**
     * 上次抄進原檔抄到一半的那筆（azu27 第七輪起新的寫入不再留這種紀錄，這裡處理的是舊版閃退留下的）：
     * 只在**證明得了**原檔還停在「我們抄到一半」的樣子時才補抄，其他情況原檔一律不動。
     * - 紀錄指到別的資料夾、檔名對不上：不照做（呼叫的人先看 [copyRecordFits]；azu27 第十四輪起照不了的紀錄不在這裡刪）。
     * - 暫存檔確定不見：收掉這筆。看不出來在不在、大小量不到（azu27 第十三輪）：什麼都不動，下次再看。
     * - 大小／SHA-256 跟當初確認的不一樣：不拿它蓋原檔；照現況另存成「-編輯後-可能不完整」，存好才刪（azu27 第十三輪；原本直接刪掉）。
     * - 原檔不見了（被刪掉、改名）：不在舊位置變出一張；那次編輯的結果照最後一條另存（原本直接刪掉）。
     * - 原檔已經跟暫存檔一樣：抄完了只差收尾（改回修改時間）。
     * - 原檔是暫存檔的開頭一段（空的也算），而且修改時間落在那次抄寫的期間（紀錄寫好前 [COPY_SLACK_MS] 到後 [COPY_WINDOW_MS]）：補抄。
     * - 其他（azu27 第七輪，Codex 第 17 項）：原檔不動。原本「不是開頭一段、但解不開」也拿暫存檔蓋過去——
     *   別的 App 正在寫的、相簿解不開的格式都會中；「是開頭一段」也不看時間，之後才被別人清空的也會中。
     *   暫存檔是那次要存的完整內容，不直接刪：另存一份到看得到的資料夾（檔名結尾「-編輯後」，[exporter]），
     *   確認存好了才刪暫存檔和紀錄並叫 [setAside]（拿到檔名）；存不出去就都留著，下次開 App 再試。
     * 補抄完把修改時間改成原本的再加 1 秒。回傳補抄過的路徑；沒動原檔回傳 null。
     */
    private fun recoverCopy(rec: CopyRecord, entry: File, verify: (File) -> Boolean, setAside: ((String) -> Unit)? = null): String? {
        val tmp = rec.tmp
        val target = rec.target
        // azu27 第十三輪（Codex 抽查第十二輪 A5）：暫存檔在不在分三種（[tmpSeen]，跟清理那一段一樣）。確定不在才收這筆；
        // 看不出來（記憶卡、資料夾一時讀不到）什麼都不動，這筆和記著暫存檔的那筆都留著（見 [keepsTmpEntry]），下次開 App 再看。
        // 原本問 tmp.isFile，讀不到也算不在、先把這筆刪掉：同一次開 App 輪到清理那一段時卡又讀得到，已經沒有紀錄護著，
        // 暫存檔被當成一般殘留刪掉——原檔可能已經抄到一半、壞了，暫存檔是那次編輯唯一完整的一份
        when (tmpSeen(tmp)) {
            AzuDocSwap.Seen.NO -> {
                entry.delete()
                return null
            }
            AzuDocSwap.Seen.UNKNOWN -> return null
            AzuDocSwap.Seen.YES -> Unit
        }
        // 大小打開來量（[sizeNow]）：量不到的不能當成 0（File.length() 讀不到時回 0，原本就這樣被當成內容不符、連檔案一起刪）
        val size = sizeNow(tmp) ?: return null
        if (size != rec.length || sha256(tmp) != rec.sha256) {
            // 暫存檔跟當初確認的對不上：不拿它蓋原檔。azu27 第十三輪（A5）：也不刪——原檔可能已經抄壞了，這一份是剩下最接近的。
            // 照現況另存到看得到的資料夾，檔名標「-編輯後-可能不完整」（另存會讀回核對），存好了才刪暫存檔和紀錄、告訴使用者；
            // 存不出去就都留著，下次再試（原本直接刪掉）
            val export = exporter ?: return null
            val saved = try {
                export(AzuRescueCopy.Request(tmp, AzuRescueCopy.damagedName(AzuRescueCopy.editedName(target.name))))
            } catch (_: Exception) {
                null
            } ?: return null
            tmp.delete()
            entry.delete()
            try {
                setAside?.invoke(saved.name)
            } catch (_: Exception) {
            }
            return null
        }
        if (!target.isFile || !sameContent(tmp, target)) {
            val began = entry.lastModified()
            val at = target.lastModified()
            // azu27 第七輪（Codex 第 17 項，原則 4）：證明得了照片還停在那次抄到一半的樣子（內容是暫存檔的開頭一段，而且修改時間
            // 落在那次抄的期間）才補抄。其他情況——變成別的內容、亂碼、之後被動過、照片已經不在原位——一律不碰那個位置，
            // 那次編輯的結果（暫存檔是完整的）另存到看得到的資料夾，存好了才清掉（原本：不是完整的圖就照樣蓋、其餘直接刪掉暫存檔）
            val ours = target.isFile && isPrefixOf(target, tmp) && began > 0L && at >= began - COPY_SLACK_MS && at <= began + COPY_WINDOW_MS
            if (!ours) {
                val export = exporter ?: return null
                val saved = try {
                    export(AzuRescueCopy.Request(tmp, AzuRescueCopy.editedName(target.name), AzuMediaDates.afterContentChange(rec.mtime)))
                } catch (_: Exception) {
                    null
                } ?: return null // 存不出去：暫存檔和紀錄留著，下次再試
                tmp.delete()
                entry.delete()
                try {
                    setAside?.invoke(saved.name)
                } catch (_: Exception) {
                }
                return null
            }
            if (!(copyInto(tmp, target) && sameContent(tmp, target))) return null // 紀錄和暫存檔留著，下次再試
        }
        // 內容換過：修改時間是原本的再加 1 秒（見 AzuMediaDates.afterContentChange；Google 相簿才會換新圖）
        restoreTime(target, AzuMediaDates.afterContentChange(rec.mtime))
        tmp.delete()
        entry.delete()
        return target.absolutePath
    }

    /** [part] 的內容是不是 [whole] 的開頭一段（長度 0 也算） */
    private fun isPrefixOf(part: File, whole: File): Boolean = try {
        part.length() <= whole.length() && part.inputStream().buffered().use { x ->
            whole.inputStream().buffered().use { y ->
                var same = true
                while (true) {
                    val c = x.read()
                    if (c < 0) break
                    if (c != y.read()) { same = false; break }
                }
                same
            }
        }
    } catch (_: Exception) {
        false
    }

    internal fun sha256(file: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun restoreTime(target: File, time: Long) {
        if (time <= 0L) return
        try {
            target.setLastModified(time)
        } catch (_: Exception) {
        }
    }

    /** 寫好、確定寫到儲存裝置上（fsync）才算數；任何一步失敗都丟例外 */
    private fun writeDurably(file: File, text: String) {
        FileOutputStream(file).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.flush()
            it.fd.sync()
        }
    }

    /** 暫存檔抄完 EXIF 之後再 fsync 一次（第一次 fsync 在抄 EXIF 之前）；失敗回傳 false */
    private fun syncFile(file: File): Boolean = try {
        FileOutputStream(file, true).use { it.fd.sync() }
        true
    } catch (_: Exception) {
        false
    }

    private fun sameContent(a: File, b: File): Boolean = try {
        a.length() == b.length() && a.inputStream().buffered().use { x ->
            b.inputStream().buffered().use { y ->
                var same = true
                while (true) {
                    val c = x.read()
                    if (c != y.read()) { same = false; break }
                    if (c < 0) break
                }
                same
            }
        }
    } catch (_: Exception) {
        false
    }

    fun extensionOf(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /**
     * 這張圖能不能「解碼成點陣圖、處理、再存回同一個檔案」而不壞掉。
     * 不行的：不在 [WRITABLE] 裡的格式、會動的 PNG（APNG）／WebP（存回去只剩第一格）。
     */
    fun canRewriteInPlace(path: String): Boolean {
        if (extensionOf(path) !in WRITABLE) return false
        return !isAnimated(File(path))
    }

    /** 會動的 PNG（有 acTL 區塊）、會動的 WebP（VP8X 的動畫旗標）、GIF */
    fun isAnimated(file: File): Boolean = try {
        if (!file.isFile) false else RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(minOf(raf.length(), 64L * 1024).toInt())
            raf.readFully(head)
            // PNG 的 acTL 可能排在很大的色彩描述檔、EXIF 區塊後面（超過 64KB）：PNG 一律在檔案裡逐塊跳著找
            if (isPng(head)) pngHasAcTL(raf) else isAnimatedHeader(head)
        }
    } catch (_: Exception) {
        false
    }

    /** 從檔頭往後逐塊讀 PNG 區塊標頭（只讀 8 個位元組就跳過資料），找到 acTL 就是會動的 */
    internal fun pngHasAcTL(raf: RandomAccessFile): Boolean {
        var pos = 8L
        val len = raf.length()
        val hdr = ByteArray(8)
        while (pos + 8 <= len) {
            raf.seek(pos)
            raf.readFully(hdr)
            val chunkLen = readIntBE(hdr, 0).toLong() and 0xffffffffL
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            if (type == "acTL") return true
            if (type == "IDAT" || type == "IEND") return false
            pos += 12 + chunkLen
        }
        return false
    }

    internal fun isAnimatedHeader(head: ByteArray): Boolean {
        if (head.size >= 6 && String(head, 0, 6, Charsets.ISO_8859_1).let { it == "GIF87a" || it == "GIF89a" }) return true
        if (isPng(head)) {
            // PNG 區塊：長度(4) 類型(4) 資料 CRC(4)；acTL 一定在第一個 IDAT 之前
            var pos = 8
            while (pos + 8 <= head.size) {
                val len = readIntBE(head, pos)
                val type = String(head, pos + 4, 4, Charsets.ISO_8859_1)
                if (type == "acTL") return true
                if (type == "IDAT" || type == "IEND" || len < 0) return false
                pos += 12 + len
            }
            return false
        }
        if (isWebp(head)) {
            val first = String(head, 12, 4, Charsets.ISO_8859_1)
            if (first == "VP8X" && head.size > 20) return (head[20].toInt() and 0x02) != 0
            return false
        }
        return false
    }

    /** 無損 WebP（VP8L）存回去要用無損，不然每轉一次就糊一次 */
    fun isLosslessWebp(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(minOf(raf.length(), 64L * 1024).toInt())
            raf.readFully(head)
            isLosslessWebpHeader(head)
        }
    } catch (_: Exception) {
        false
    }

    internal fun isLosslessWebpHeader(head: ByteArray): Boolean {
        if (!isWebp(head)) return false
        var pos = 12
        while (pos + 8 <= head.size) {
            val type = String(head, pos, 4, Charsets.ISO_8859_1)
            if (type == "VP8L") return true
            if (type == "VP8 ") return false
            val len = readIntLE(head, pos + 4)
            if (len < 0) return false
            pos += 8 + len + (len and 1)
        }
        return false
    }

    /** 存回 [target] 時用的格式和品質（照副檔名；WebP 原本無損就用無損） */
    fun formatFor(target: String, source: File?): Pair<Bitmap.CompressFormat, Int> = when (extensionOf(target)) {
        "png" -> Bitmap.CompressFormat.PNG to 100
        "webp" -> if (source != null && isLosslessWebp(source) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSLESS to 100
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP to 90
        }
        else -> Bitmap.CompressFormat.JPEG to 90
    }

    /**
     * 安全地把 [write] 寫出的內容換上 [target]（[target] 可以還不存在）。
     * [write] 回傳 false（例如 Bitmap.compress 失敗）就當失敗，原檔不動。
     * [prepare] 在暫存檔寫完、換上去之前對暫存檔做的事（抄 EXIF、改方向標記），回傳 false 就當失敗。
     * [verify] 預設檢查暫存檔解得出寬高；單元測試可以換掉。
     * [allowCopyFallback] 可不可以「把暫存檔內容寫進原檔」。true：原檔已存在就直接寫進去（見 [writeIntoExisting]），
     * 改名換不上的新檔也改用複製。複製不是一瞬間的事，中途失敗原檔會壞，所以只有「原檔已經先備份」的呼叫端才可以開；
     * 沒備份的傳 false，一律用改名換上，換不上就回傳 FAILED。
     * 換上之後的修改時間（azu27 第五輪 Codex 第 10 項）：[target] 原本就在是寫入前的時間 + 1 秒，新檔是 [newFileTime]（0 = 不動），
     * 在寫入鎖裡讀、算、改、讀回確認，實際用的記到 [stamp]（上層之後補時間用 [restamp]）。
     * [expect]（azu27 第七輪）：要蓋掉的應該是哪一份（見 [DirectTarget.expect]）；不是就回傳 FAILED、[target] 沒動，
     * [stamp] 的 [Stamp.direct] 記下原因（[Why.CHANGED]）。
     */
    fun replace(
        target: File,
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        allowCopyFallback: Boolean = true,
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        expect: AzuHash.Copied? = null,
        write: (OutputStream) -> Boolean,
    ): Result = synchronized(lockFor(target.absolutePath)) {
        // azu27 第十七輪：這張上一次存檔還在待確認（[unconfirmed]）就不開始
        if (isUnconfirmed(target.absolutePath)) return@synchronized Result.PENDING
        val existed = target.exists()
        // azu27 第七輪（Codex 第 10 項）：上一次寫這一張、修改時間沒改成的先補上；然後一律照這次實際讀到的時間算
        if (existed) settlePendingTime(target.absolutePath, { target.lastModified() }, { hashOf(target) }) { setTimeChecked(target, it) }
        val actual = if (existed) target.lastModified() else 0L
        // azu27 第六輪（Codex 第 9 項）：已經存在的檔讀不到修改時間，算不出「原本 + 1 秒」：不寫
        if (existed && actual <= 0L) return@synchronized Result.FAILED
        val time = AzuMediaDates.afterSave(existed, actual, newFileTime)
        stamp?.direct = null
        val swap = replaceLocked(target, verify, prepare, allowCopyFallback, newFileTime, stamp, expect, existed, write)
        // 打開目標寫的那條（[writeInto]）修改時間、縮圖鍵、通知都在交易裡做好了；改名換上的在這裡做
        if (swap.result == Result.OK && !swap.viaDirect) {
            stampWritten(target, time, stamp, actual)
            if (existed) AzuThumbKeys.contentChanged(target.absolutePath)
            written(target.absolutePath, swap.before, null)
        }
        swap.result
    }

    /** [replaceLocked] 的結果：[viaDirect] 走了打開目標寫的交易；[before] 改名換上之前目標的內容（有人在意才算） */
    private class Swap(val result: Result, val viaDirect: Boolean = false, val before: AzuHash.Copied? = null)

    private fun replaceLocked(
        target: File,
        verify: (File) -> Boolean,
        prepare: (File) -> Boolean,
        allowCopyFallback: Boolean,
        newFileTime: Long,
        stamp: Stamp?,
        expect: AzuHash.Copied?,
        existed: Boolean,
        write: (OutputStream) -> Boolean,
    ): Swap {
        val dir = target.parentFile ?: return Swap(Result.NO_DIRECT_ACCESS)
        // 檔名太長時暫存檔名只取前段（照位元組算，中日文一個字 3 位元組），不然加上尾巴會超過 255 位元組、建不出暫存檔
        val tmp = File(dir, "." + AzuNames.tmpStem(target.name) + "." + java.lang.Long.toHexString(tmpCounter.incrementAndGet()) + TMP_SUFFIX)
        if (!dir.isDirectory) return Swap(Result.NO_DIRECT_ACCESS)
        val journal = journalFor(tmp)
        try {
            journal?.parentFile?.mkdirs()
            journal?.writeText(tmp.absolutePath)
        } catch (_: Exception) {
        }
        val out = try {
            FileOutputStream(tmp)
        } catch (_: Exception) {
            tmp.delete()
            journal?.delete()
            return Swap(Result.NO_DIRECT_ACCESS)
        }
        try {
            val ok = out.use {
                val written = write(it)
                it.flush()
                try { it.fd.sync() } catch (_: Exception) {}
                written
            }
            if (!ok || tmp.length() <= 0L || !prepare(tmp) || !verify(tmp)) {
                tmp.delete()
                return Swap(Result.FAILED)
            }
            // azu27 第八輪（Codex 第 12 項）：一開始這個位置沒有檔（[existed] 是 false）。寫暫存檔、抄 EXIF 花了一點時間，
            // 換上之前再看一次：這段時間冒出同名的檔（別的 App 剛存的）就不換上、也不打開它——原本改名會直接蓋掉它，
            // 或把它當成「要蓋掉的原檔」寫進去。目標完全沒動，原因記在 [stamp]（[Why.CHANGED]）
            if (!existed && target.exists()) {
                tmp.delete()
                stamp?.direct = DirectResult(Direct.FAILED, Why.CHANGED)
                return Swap(Result.FAILED)
            }
            if (allowCopyFallback && target.isFile) return writeInto(tmp, target, newFileTime, stamp, expect)
            val (may, before) = checkExpected(target, expect, stamp)
            if (!may) {
                tmp.delete()
                return Swap(Result.FAILED)
            }
            if (tmp.renameTo(target)) return Swap(Result.OK, before = before)
            // 少數系統不讓改名：把暫存檔的內容寫進目標（只有原檔已經備份的才走這條），一樣走打開目標寫的交易
            if (allowCopyFallback) return writeInto(tmp, target, newFileTime, stamp, expect)
            tmp.delete()
            return Swap(Result.FAILED)
        } catch (e: Throwable) {
            // 正在寫進原檔時出事：暫存檔是唯一完整的新內容，處理中紀錄還指著它就留著（下次開 App 救回時要用）
            if (copyJournalFor(tmp)?.exists() != true && !AzuDirectJournal.uses(tmp)) tmp.delete()
            if (e is OutOfMemoryError) throw e
            return Swap(Result.FAILED)
        } finally {
            if (!tmp.exists()) journal?.delete()
        }
    }

    /**
     * 把確認過的暫存檔 [tmp] 的內容寫進 [target]（同一個檔案，不改名蓋過去，原因見檔頭）。
     * azu27 第七輪（Codex 第 17 項）：打開 [target] 就會清空它，所以跟「直接寫」走同一套交易（[directLocked]，在同一把寫入鎖裡）：
     * 存寫入前的版本（讀回確認、救援資料夾上限是硬的）→ 記處理中紀錄 → 打開、寫、讀回比對雜湊 → 改修改時間；
     * 寫壞了證明得了才放回，放不回去就匯出；被砍掉的下次開 App 照紀錄救回。存不下寫入前的版本、記不下紀錄就不寫。
     * 交易的結果記到 [stamp]（[Stamp.direct]），沒寫成時上層照它說原因。
     * 沒有設定過救援資料夾、處理中紀錄（[init] 沒叫過，只有單元測試的舊寫法會這樣）：不打開目標寫，用改名一次換上。
     */
    private fun writeInto(tmp: File, target: File, newFileTime: Long, stamp: Stamp?, expect: AzuHash.Copied? = null): Swap {
        val rescue = rescueHome
        if (rescue != null && !AzuDirectJournal.ready()) {
            try {
                directHome?.let { AzuDirectJournal.init(it) }
            } catch (_: Exception) {
            }
        }
        if (rescue == null || !AzuDirectJournal.ready()) {
            val (may, before) = checkExpected(target, expect, stamp)
            if (may && tmp.renameTo(target)) return Swap(Result.OK, before = before)
            tmp.delete()
            return Swap(Result.FAILED)
        }
        val path = target.absolutePath
        val open = openTargetForTest
        val t = fileTarget(
            path,
            exists = { target.exists() },
            open = { if (open != null) open(target) else FileOutputStream(target) },
            read = { if (target.isFile) target.inputStream() else null },
            discard = { target.delete() },
            takenOf = { takenProbe?.invoke(path) ?: AzuDirectJournal.NO_TAKEN },
            expect = expect,
            // 修改時間用呼叫的人給的那個檔案物件讀、改（跟原本改名換上那條一樣）
            timeOf = { target.lastModified() },
            setTime = { setTimeChecked(target, it) },
        )
        val r = directLocked(keyOf(path), t, tmp.parentFile ?: rescue, rescue, newFileTime, stamp, tmp, false, { true }, { true }, null)
        stamp?.direct = r
        return Swap(if (r.ok) Result.OK else Result.FAILED, viaDirect = true)
    }

    // ---------------------------------------------------------------- 只能直接打開目標檔寫的最後一招

    /** [stageDirect] 的暫存資料夾名稱（放在 App 的 cacheDir 底下；開 App 時清掉放超過 1 小時的，見 AzuTempFiles） */
    const val DIRECT_STAGE_DIR = "azu_direct"

    /**
     * azu27 審查（Codex 第 4、5 項）：同資料夾的暫存檔、記憶卡的 renameDocument 都換不上，只剩直接打開目標檔寫的時候，
     * 打開目標檔就會把它清空（原地旋轉時來源就是目標檔，原本先打開再讀來源，讀到的是 0 位元組，照片就毀了）。
     * 所以第一步先在 App 自己的暫存區 [stageDir] 把新內容整份寫好、做完 [prepare]（抄 EXIF、改方向標記，回傳 false 當失敗）、
     * [verify] 確認解得開；任何一步失敗回傳 null，目標檔完全沒碰。成功回傳暫存檔，交給 [commitDirect]。
     */
    fun stageDirect(
        stageDir: File,
        targetName: String,
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        write: (OutputStream) -> Boolean,
    ): File? {
        val ext = extensionOf(targetName).let { if (it.isEmpty()) "" else ".$it" }
        // 檔名用 UUID（azu27 第七輪）：失敗時這一份會以「after-檔名」搬進救援資料夾，不能跟之前留在那裡、還沒匯出的撞名
        // （原本用每次開 App 重新起算的計數器）
        val stage = File(stageDir, "direct-" + java.util.UUID.randomUUID().toString() + ext)
        try {
            stageDir.mkdirs()
            val ok = FileOutputStream(stage).use {
                val written = write(it)
                it.flush()
                try { it.fd.sync() } catch (_: Exception) {}
                written
            }
            if (ok && stage.length() > 0L && prepare(stage) && verify(stage)) return stage
        } catch (e: OutOfMemoryError) {
            stage.delete()
            throw e
        } catch (_: Throwable) {
        }
        stage.delete()
        return null
    }

    /**
     * azu27 第五輪（Codex 第 2 項，Claude 第 7 項）：直接寫進目標檔時的救命資料夾（App 的 filesDir 底下，清空回收桶不碰、不會被自動清）。
     * 寫壞了又寫不回去的時候，「寫入前的版本」和「這次的結果」都留在這裡，照片不會整個不見。
     */
    const val RESCUE_DIR = "azu_rescue"

    /**
     * 直接寫之前存下來的「寫入前版本」：目標原本不存在是 [None]。
     * [size]、[sha] 是存的時候邊抄邊算的（azu27 第七輪）：之後要確認「還是那一份」都拿雜湊比，不再兩份整份讀出來逐位元組比
     */
    sealed class Before {
        object None : Before()
        class Kept(val file: File, val size: Long, val sha: String) : Before()
    }

    /** 直接寫的結果：[OK] 寫好、讀回比對過；[FAILED] 沒寫成，目標已經放回寫入前的樣子（比對過）或根本沒動；
     *  [RESCUED] 沒寫成而且放不回去（或證明不了目標還停在這次寫到一半的樣子，不碰它），
     *  寫入前版本和這次的結果都留在 [RESCUE_DIR] */
    enum class Direct { OK, FAILED, RESCUED }

    /** 救援資料夾的上限：放不下就不再直接寫（App 裡的救援檔不會越積越多，Codex 第 20、25 項）。是硬上限，見 [RescueRoom] */
    const val RESCUE_CAP = 1024L * 1024 * 1024

    /** 實際用的上限（單元測試調小） */
    @Volatile
    internal var rescueCap: Long = RESCUE_CAP

    private val roomLock = Any()
    private var roomHeld = 0L
    private val roomFiles = HashSet<String>()

    /**
     * azu27 第七輪（Codex 第 25 項）：救援資料夾的容量管制，上限是硬的。
     * 原本只在開始前看「現在有沒有超過」：已經有 990 MB，再存一張 100 MB 的照樣開始；兩張照片各有各的寫入鎖，也可能同時通過；
     * 失敗時還會再搬一份「這次的結果」進來。
     * 現在每一份要寫進救援資料夾的檔，每一塊寫之前先佔位置（[take]），放不下就不寫；量資料夾和佔位置在同一把鎖裡。
     * 寫完（或放棄）[close]：佔的位置還掉，之後照資料夾裡那個檔實際的大小算。絕不為了騰位置刪掉還沒救回的救援檔。
     */
    internal class RescueRoom(private val dir: File, private vararg val files: File) : java.io.Closeable {
        private var held = 0L

        init {
            synchronized(roomLock) { files.forEach { roomFiles.add(it.path) } }
        }

        /** 再佔 [n] 個位元組；放不下回傳 false（這次沒佔） */
        fun take(n: Long): Boolean = synchronized(roomLock) {
            // 寫好的檔照實際大小算；正在寫的（這一份和別人的）照佔的位置算
            val settled = dir.listFiles()?.sumOf { if (it.isFile && it.path !in roomFiles) it.length() else 0L } ?: 0L
            if (settled + roomHeld + n > rescueCap) {
                false
            } else {
                held += n
                roomHeld += n
                true
            }
        }

        override fun close() {
            synchronized(roomLock) {
                roomHeld -= held
                held = 0L
                files.forEach { roomFiles.remove(it.path) }
            }
        }
    }

    /** 還沒寫完的救援檔的結尾（寫完、確認過才改成正式檔名；開 App 時看到放很久的就是沒寫完的，直接清掉，不當成救援檔匯出） */
    const val PART_SUFFIX = ".part"

    private const val KEEP_CHUNK = 256 * 1024

    /**
     * 直接寫的第 1 步，打開目標之前做（打開就會清空它）：把目標檔現在的內容整份存一份到 [rescueDir]，確認過才算數。
     * 目標原本不存在回傳 [Before.None]；存不下來、讀不完整回傳 null：呼叫的人不准寫（目標完全沒動）。
     * 救援資料夾放不下（[RESCUE_CAP]）也回傳 null，並先叫 [full]。
     *
     * azu27 第七輪：邊抄邊算雜湊（Codex 第 24 項：一塊一塊讀，整張不進記憶體）。存下來的那份讀回來算一次、目標再讀一次算一次，
     * 三個值（大小、雜湊）都一樣才算數。先寫成「.part」，確認過才改成正式檔名：存到一半被砍掉留下的不會被當成救援檔。
     */
    fun keepBefore(
        rescueDir: File,
        targetName: String,
        targetExists: Boolean,
        full: (() -> Unit)? = null,
        read: () -> java.io.InputStream?,
    ): Before? {
        if (!targetExists) return Before.None
        val ext = extensionOf(targetName).let { if (it.isEmpty()) "" else ".$it" }
        // azu27 第六輪（Codex 第 20 項）：檔名用 UUID、排他建立（不會跟別的寫入、別的行程撞名蓋掉），一定要確定寫到儲存裝置上（fsync 失敗就不算）
        val f = File(rescueDir, "before-" + java.util.UUID.randomUUID().toString() + ext)
        val part = File(rescueDir, f.name + PART_SUFFIX)
        try {
            rescueDir.mkdirs()
            if (!part.createNewFile()) return null
        } catch (_: Exception) {
            return null
        }
        var kept: Before.Kept? = null
        var isFull = false
        try {
            // 這次寫的檔（.part 和改名後的正式檔）在還掉佔的位置之前，要嘛已經刪掉、要嘛已經是正式檔：
            // 不會有「位置還掉了、寫到一半的檔還在」被同時在存的另一張算成兩份的空檔
            RescueRoom(rescueDir, part, f).use { room ->
                try {
                    val input = read()
                    if (input != null) {
                        val running = AzuHash.Running()
                        var fits = true
                        input.use { i ->
                            FileOutputStream(part).use { o ->
                                val buf = ByteArray(KEEP_CHUNK)
                                while (true) {
                                    val n = i.read(buf)
                                    if (n < 0) break
                                    if (n == 0) throw java.io.IOException("read stalled")
                                    // 上限是硬的（Codex 第 25 項）：每一塊寫之前先佔位置，放不下就停
                                    if (!room.take(n.toLong())) {
                                        fits = false
                                        break
                                    }
                                    o.write(buf, 0, n)
                                    running.update(buf, 0, n)
                                }
                                o.flush()
                                o.fd.sync()
                            }
                        }
                        if (!fits) {
                            isFull = true
                        } else if (running.size > 0L) {
                            val wrote = running.hex()
                            var n1 = -1L
                            var n2 = -1L
                            // 存下來的那份讀回來、目標再讀一次：都要是同一份
                            if (AzuHash.sha256({ part.inputStream() }) { n1 = it } == wrote && n1 == running.size &&
                                AzuHash.sha256(read) { n2 = it } == wrote && n2 == running.size && part.renameTo(f)
                            ) {
                                kept = Before.Kept(f, running.size, wrote)
                            }
                        }
                    }
                } finally {
                    if (kept == null) part.delete()
                }
            }
        } catch (_: Throwable) {
        }
        if (kept == null) {
            part.delete()
            if (isFull) {
                try {
                    full?.invoke()
                } catch (_: Exception) {
                }
            }
        }
        return kept
    }

    /**
     * 把暫存區的 [stage]（這次編輯的結果）搬進救援資料夾，檔名「after-原檔名」（暫存區會被系統清）。
     * 救援資料夾放不下（上限是硬的）、那裡已經有同名的檔（絕不蓋掉）就留在原地、回傳 false：
     * 有處理中紀錄指著的期間不會被當成殘留清掉
     */
    internal fun moveIntoRescue(stage: File, rescueDir: File): Boolean {
        val dst = File(rescueDir, "after-" + stage.name)
        val part = File(rescueDir, dst.name + PART_SUFFIX)
        return try {
            rescueDir.mkdirs()
            var moved = false
            RescueRoom(rescueDir, dst, part).use { room ->
                try {
                    val size = stage.length()
                    if (size > 0L && !dst.exists() && room.take(size)) {
                        if (stage.renameTo(dst)) {
                            moved = true
                        } else {
                            // 不同的儲存空間改不了名：抄過去（先寫成 .part、確定寫到儲存裝置上，抄完整份才改成正式檔名）
                            val copied = stage.inputStream().use { i ->
                                FileOutputStream(part).use { o ->
                                    AzuHash.copy(i, o).also { o.fd.sync() }
                                }
                            }
                            if (copied.size == size && part.renameTo(dst)) {
                                stage.delete()
                                moved = true
                            }
                        }
                    }
                } finally {
                    if (!moved) part.delete()
                }
            }
            moved
        } catch (_: Exception) {
            part.delete()
            false
        }
    }

    /**
     * 直接寫的第 2～5 步：[out] 是已經打開的目標（打開時已經清空；null = 打不開，照樣確認目標沒被動到）。
     * 1. 把 [stage]（[stageDirect] 確認過的新內容）整份抄進去，邊抄邊算雜湊
     * 2. 用 [read] 重新讀目標算雜湊，跟抄進去的一樣才算成功；讀不回來也算失敗（不能確認就不算成功）。
     *    azu27 第八輪（Claude 小 1）：這一次剛好讀失敗、第 3 步看目標的時候讀到的卻是整份新內容，一樣算成功（不放回舊的）
     * 3. 失敗：原本有目標的，用 [before] 寫回去（[reopen] 再打開一次目標）並讀回確認；原本沒有目標的，寫壞的半份用 [discard] 刪掉
     * 4. 放不回去：寫入前版本和 [stage] 都留在 [rescueDir]（回傳 RESCUED，呼叫的人提示）
     * 5. 成功、或放回去確認過：刪掉寫入前版本；[stage] 照 [keepStage] 決定（復原原圖時 stage 是原圖備份本身，不能刪）
     *
     * azu27 第七輪（原則 3、4；Codex 第 6 項）：第 3 步動目標之前，要證明目標還停在「這次寫到一半」的樣子——
     * 現在的內容是空的，或是這次要寫的內容的開頭一段（或整份：寫完了但關檔、讀回出錯），而且讀內容前後、真的打開之前，
     * 修改時間（[timeOf]，讀不到是 0）都沒有變。原本只要讀回來不等於新內容、也不等於舊內容就重新打開寫回，
     * 別的 App 剛好在這時候改過的會被蓋掉。證明不了就不碰目標，照第 4 步留著兩份（寫入前的版本之後匯出）。
     * [beforeRestore]：要寫回之前叫（[directLocked] 用它把紀錄改成「正在放回」）。
     * [stageSha]：有給的話，抄進去的內容雜湊要等於它（處理中紀錄裡記的就是這個值）。
     *
     * azu27 第九輪（Codex 抽查第 4 項）：第 2 步成功與否，看的是「目標整份讀回來，大小、雜湊等於這次要寫的內容」，
     * 不看抄的過程有沒有丟例外。串流整份寫完、flush() 或 close() 才丟例外的（網址、記憶卡的目標比較會遇到），內容其實已經完整寫進去了；
     * 原本抄的時候一丟例外就當成沒寫成，接著「是這次要寫的內容的開頭一段（或整份）」成立，就拿寫入前的版本把剛寫好的蓋回去。
     * 打不開（[out] 是 null）照舊不算成功。
     */
    fun commitDirect(
        stage: File,
        out: OutputStream?,
        before: Before,
        rescueDir: File,
        read: () -> java.io.InputStream?,
        reopen: () -> OutputStream?,
        discard: () -> Unit = {},
        keepStage: Boolean = false,
        timeOf: () -> Long = { 0L },
        beforeRestore: () -> Unit = {},
        stageSha: String? = null,
    ): Direct {
        fun cleanStage() {
            if (!keepStage) stage.delete()
        }

        fun time(): Long = try {
            timeOf()
        } catch (_: Exception) {
            0L
        }
        val copied = if (out == null) {
            null
        } else {
            try {
                out.use { o -> stage.inputStream().use { AzuHash.copy(it, o) } }
            } catch (_: Exception) {
                try {
                    out.close()
                } catch (_: Exception) {
                }
                null
            }
        }
        // 這次要寫的內容的雜湊、大小。有打開才有（打不開就沒有寫，不會成功）。抄完整份的：抄的時候算到的，而且要等於紀錄記的
        // （不一樣＝暫存檔在記下之後變了，不算數）；抄到一半丟例外的（azu27 第九輪）：紀錄記的，沒有的話拿暫存檔自己算
        val wantSha: String? = when {
            out == null -> null
            copied != null -> copied.sha.takeIf { stageSha == null || it == stageSha }
            else -> stageSha ?: AzuHash.sha256({ stage.inputStream() })
        }
        val wantSize = copied?.size ?: stage.length()
        if (wantSha != null) {
            var n = -1L
            if (AzuHash.sha256(read) { n = it } == wantSha && n == wantSize) {
                cleanStage()
                (before as? Before.Kept)?.file?.delete()
                return Direct.OK
            }
        }
        // 沒寫成（或確認不了）。先看目標現在的樣子：一塊一塊讀、算雜湊；讀之前、之後修改時間一樣才算「沒有人正在寫它」
        val seenTime = time()
        var size = -1L
        val sha = AzuHash.sha256(read) { size = it }
        val steady = sha != null && time() == seenTime
        // azu27 第八輪（Claude 小 1）：整份其實寫進去了（抄的時候沒出錯、雜湊也對），只是上面讀回確認的那一次剛好讀失敗
        // （網址、記憶卡的目標比較會遇到）。這一次讀到的就是整份新內容，讀的前後也沒有人在動它：寫成功了，照成功走。
        // 原本會因為下面「是這次要寫的內容的開頭一段（或整份）」成立，拿寫入前的版本把剛寫好的蓋回去，回報沒存成
        if (wantSha != null && steady && size == wantSize && sha == wantSha) {
            cleanStage()
            (before as? Before.Kept)?.file?.delete()
            return Direct.OK
        }
        // 是這次寫到一半留下的：空的，或這次要寫的內容的開頭一段（或整份）
        val ours = steady && size <= stage.length() && AzuTransfer.samePrefix({ stage.inputStream() }, read, size)
        if (before !is Before.Kept) {
            // 原本沒有這個檔：寫壞的半份刪掉——證明得了是這次寫的才刪（原則 3：只清自己寫的）；根本打不開就沒有半份
            if (out != null && ours) {
                try {
                    discard()
                } catch (_: Exception) {
                }
            }
            cleanStage()
            return Direct.FAILED
        }
        // 目標其實沒被動到（打不開、或還沒寫進去就失敗）：不用寫回
        if (sha != null && size == before.size && sha == before.sha) {
            cleanStage()
            before.file.delete()
            return Direct.FAILED
        }
        var restored = false
        if (ours) {
            // 先記下「正在放回」（記不下來照樣放）：放回到一半被砍掉，下次開 App 認得出那半份
            try {
                beforeRestore()
            } catch (_: Exception) {
            }
            restored = try {
                // 真的打開之前再看一次：修改時間跟剛剛讀內容的時候一樣（不一樣 = 有別人在寫，不碰）
                val o = if (time() == seenTime) reopen() else null
                if (o == null) {
                    false
                } else {
                    // azu27 第九輪（Codex 抽查第 4 項的同一類）：抄的時候丟例外不直接當成沒放回——整份寫完、關檔才出錯的，
                    // 內容其實已經放回了（原本算成放不回去：照片明明完好，卻另外匯出兩份、這一張到重開 App 之前都不能再寫）。
                    // 有沒有放回，一律看整份讀回來是不是寫入前的版本
                    try {
                        o.use { w -> before.file.inputStream().use { AzuHash.copy(it, w) } }
                    } catch (_: Exception) {
                    }
                    var n = -1L
                    AzuHash.sha256(read) { n = it } == before.sha && n == before.size
                }
            } catch (_: Exception) {
                false
            }
        }
        if (restored) {
            cleanStage()
            before.file.delete()
            return Direct.FAILED
        }
        // 放不回去，或證明不了目標還停在這次寫到一半的樣子（不碰它）：兩份都留著。
        // 暫存區會被系統清，這次的結果搬進救援資料夾；放不下就留在原地（有處理中紀錄指著，不會被當成殘留清掉）
        if (!keepStage) moveIntoRescue(stage, rescueDir)
        return Direct.RESCUED
    }

    // ---------------------------------------------------------------- 直接寫：一個入口、整段在寫入鎖裡、有紀錄（azu27 第六輪）

    /** 目標現在有沒有內容：沒有／有／看不出來（讀不到，可能有內容） */
    enum class Presence { NONE, HAS, UNKNOWN }

    /**
     * [direct] 的目標：檔案路徑（[file]）或 content:// 網址（[uri]）。
     * [lockPath]：寫入鎖用的實際路徑（網址對得回實際路徑時給，跟用路徑寫同一張的拿同一把鎖；都沒有就用網址當鍵）。
     * [timeRule]：這個目標要照「內容換過 = 寫入前 + 1 秒」（相簿裡的照片都要；別的 App 指定的裁切輸出不用）。
     * [takenOf]：寫入前媒體庫的拍攝時間狀態（[AzuDirectJournal.takenCode]），記進處理中紀錄，被砍掉、救回之後核對用（Codex 第 14 項）。
     * [mustKnowTime]（azu27 第七輪，Codex 第 15 項）：目標已經有內容時，讀不到它的修改時間就不寫（檔案路徑的目標本來就這樣；
     * 網址的目標原本讀不到也照寫。別的 App 指定的裁切輸出已經有內容的要開：算不出「原本 + 1 秒」就不准蓋）。
     * [expect]（azu27 第七輪，原則 3；Codex 第 11 項）：呼叫的人核對過「要蓋掉的是這一份」（復原原圖：證明過是 App 最後寫進去的那一份）。
     * 有給的話，打開目標之前存下來的寫入前版本要就是這一份（大小、雜湊都一樣），不是就不寫（核對之後又被改過）。
     * 這幾個函式都在寫入鎖裡叫；[open] 打開就清空目標，丟例外或回傳 null 都當打不開（目標沒動）。
     * [editedTakenOf]（azu27 第九輪，Codex 抽查第 5 項）：這次寫進去的內容該有的拍攝時間狀態（另存蓋到別張上時是來源那張的）；
     * null＝沒另外登記，跟 [takenOf] 一樣。記進處理中紀錄，救回時另存「這次編輯的結果」用。
     */
    class DirectTarget(
        val file: File?,
        val uri: String?,
        val name: String,
        val presence: () -> Presence,
        val open: () -> OutputStream?,
        val read: () -> java.io.InputStream?,
        val timeOf: () -> Long,
        val setTime: (Long) -> Boolean,
        val discard: () -> Unit = {},
        val lockPath: String? = file?.absolutePath,
        val timeRule: Boolean = true,
        val takenOf: () -> String = { AzuDirectJournal.NO_TAKEN },
        val mustKnowTime: Boolean = false,
        val expect: AzuHash.Copied? = null,
        val editedTakenOf: () -> String? = { null },
    )

    /**
     * 沒寫的原因（給呼叫端選提示）。[CHANGED]（azu27 第七輪，Codex 第 11、16 項）：等授權的期間這張照片被別的操作寫過
     * （或檔案變了），這次要寫的內容是照舊的那一份做的；或要蓋掉的已經不是呼叫的人核對過的那一份（[DirectTarget.expect]）。不寫
     */
    enum class Why { NONE, TARGET_UNKNOWN, TIME_UNKNOWN, RESCUE_FULL, BLOCKED, NO_BEFORE, NO_JOURNAL, NO_STAGE, DENIED, CHANGED }

    /**
     * [direct] 的結果。[timeKept]：修改時間有照規則改上去而且讀回對得上。false = 內容寫好了、時間沒改成；
     * 或沒寫成、內容放回去了但修改時間放不回去（[putBack]）——都要照實說（Codex 第 9 項），而且留了紀錄下次再試。
     * [exportedTo]：寫壞了放不回去時，寫入前的版本匯出到哪裡（null = 還留在 App 裡，下次開 App 再匯出）。
     * [editedExported]：那時候這次編輯的結果也匯出了一份（檔名結尾「-編輯後」）。
     * [exportTimeKept]／[exportTakenKept]：匯出的那幾份（寫入前的版本、這次編輯的結果），修改時間／媒體庫的拍攝時間
     * 都有保留成原本的才是 true；[exportTimeLost]／[exportTakenDiffers] 是沒保住的份數。
     */
    class DirectResult(
        val direct: Direct,
        val why: Why = Why.NONE,
        val timeKept: Boolean = true,
        val exportedTo: String? = null,
        val editedExported: Boolean = false,
        val exportTimeKept: Boolean = true,
        val exportTakenKept: Boolean = true,
        val exportTimeLost: Int = if (exportTimeKept) 0 else 1,
        val exportTakenDiffers: Int = if (exportTakenKept) 0 else 1,
    ) {
        val ok: Boolean get() = direct == Direct.OK

        /** 打開寫過、沒寫成，內容已經放回原樣（修改時間有沒有放回看 [timeKept]） */
        val putBack: Boolean get() = direct == Direct.FAILED && why == Why.NONE
    }

    /** 這個行程裡寫壞過、放不回去的目標：不再直接寫，提示改用另存（Claude 小問題 4） */
    private val rescuedKeys = HashSet<String>()

    /**
     * 把 App 裡的救援檔匯出到看得到的資料夾（[AzuTempFiles] 設定）。確定公開了、讀回雜湊相同才回傳結果，
     * 失敗回傳 null（見 [AzuRescueCopy.run]）：呼叫的地方拿到結果才可以刪 App 裡那一份
     */
    @Volatile
    var exporter: ((AzuRescueCopy.Request) -> AzuRescueCopy.Result?)? = null

    /**
     * 寫壞了放不回去的當下叫（[AzuTempFiles] 設定；拿到檔名和結果）：除了呼叫端跳的提示，再用存檔的重要通知說一次
     * （提示一閃就過了，這件事要讓使用者確實看到，Codex 第 30 項）
     */
    @Volatile
    var onRescued: ((String, DirectResult) -> Unit)? = null

    /**
     * azu27 第六輪（原則 4、5；Codex 第 7、8、9、10、13、20 項，Claude 建議 1、3，小問題 1、4）：
     * 所有「直接打開目標寫」（編輯存檔、縮小、復原原圖、旋轉、存回網址）都走這一個，整段在目標的寫入鎖裡：
     * 1. 看目標現在在不在（看不出來就不寫，Codex 第 10 項）、讀寫入前的修改時間（檔案讀不到就不寫，Codex 第 9 項）
     * 2. 新內容先在 App 的暫存區寫好、確認好（[staged] 已經寫好的就直接用）
     * 3. 把目標現在的內容存一份到救援資料夾（讀回確認、確定寫到儲存裝置上），存不下來就不寫
     * 4. 記一筆處理中紀錄（[AzuDirectJournal]），記不下來就不寫——App 被砍掉，下次開 App 照紀錄放回或匯出
     * 5. 打開（清空）、寫、讀回確認；失敗用寫入前的版本放回，內容和修改時間都放回原值（Claude 建議 3）
     * 6. 成功：修改時間改成寫入前 + 1 秒（新檔是 [newFileTime]）並讀回確認，記到 [stamp]；改不上去照實回報（[DirectResult.timeKept]）
     * 7. 放不回去：寫入前的版本匯出到看得到的資料夾，這個目標這次 App 開著的期間不再直接寫
     *
     * azu27 第七輪（原則 4；Codex 第 6、9、10、14、24、25 項）：
     * - 第 1 步先把這一張上一次沒改成的修改時間補上，然後一律照這次實際讀到的時間算（不再用記憶體裡記的「該有的時間」）。
     * - 第 3 步邊存邊佔救援資料夾的位置，上限是硬的；存、比對都是一塊一塊算雜湊。
     * - 第 4 步的紀錄多記寫入前媒體庫的拍攝時間；第 5 步期間每隔一小段打一次心跳（[AzuDirectJournal.beating]）。
     * - 第 5 步放回之前要證明目標還停在這次寫到一半的樣子（見 [commitDirect]），證明不了就不碰，走第 7 步。
     * - 第 5、6 步修改時間改不上去／放不回去：留一筆「只差修改時間」的紀錄，下次寫這一張之前、下次開 App 再試。
     * - 第 7 步匯出要確認公開了、讀回雜湊相同才刪 App 裡那份；這次編輯的結果也匯出一份。
     */
    fun direct(
        t: DirectTarget,
        stageDir: File,
        rescueDir: File,
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        staged: File? = null,
        keepStage: Boolean = false,
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        write: ((OutputStream) -> Boolean)? = null,
    ): DirectResult {
        val key = directKey(t.lockPath, t.uri)
        return synchronized(lockForKey(key)) { directLocked(key, t, stageDir, rescueDir, newFileTime, stamp, staged, keepStage, verify, prepare, write) }
    }

    /** 直接寫的寫入鎖鍵：實際路徑 > 網址；都沒有（單元測試的舊寫法）每次一把新的 */
    internal fun directKey(lockPath: String?, uri: String?): String =
        (lockPath ?: uri?.let { pathOfDocumentUri(it) })?.let { keyOf(it) } ?: uri?.let { "uri:$it" } ?: ("anon:" + java.util.UUID.randomUUID())

    /** 開 App 救回直接寫到一半的（[AzuDirectRecover]）也在同一把寫入鎖裡做 */
    internal fun <T> withDirectLock(key: String, block: () -> T): T = synchronized(lockForKey(key)) { block() }

    /** 單元測試用：忘掉這次 App 開著期間寫壞過的目標、救援資料夾佔的位置 */
    internal fun resetDirectForTest() {
        synchronized(rescuedKeys) { rescuedKeys.clear() }
        synchronized(leftovers) { leftovers.clear() }
        synchronized(unconfirmed) {
            unconfirmed.clear()
            unconfirmedFrom = null
        }
        recheck = null
        synchronized(roomLock) {
            roomHeld = 0L
            roomFiles.clear()
        }
        rescueCap = RESCUE_CAP
        exporter = null
        onRescued = null
        openTargetForTest = null
        takenProbe = null
        tracked = null
        onWritten = null
        // 單元測試的資料夾都在電腦的硬碟上：算掛著。正式的判斷要問 Android（[volumeMounted]），單元測試裡問不到，
        // 不這樣設的話「不在」的暫存檔一律會變成「無法確認」。要模擬記憶卡讀不到的測試自己換掉 [probe]
        probe = Probe(mounted = { true })
    }

    private fun directLocked(
        key: String,
        t: DirectTarget,
        stageDir: File,
        rescueDir: File,
        newFileTime: Long,
        stamp: Stamp?,
        staged: File?,
        keepStage: Boolean,
        verify: (File) -> Boolean,
        prepare: (File) -> Boolean,
        write: ((OutputStream) -> Boolean)?,
    ): DirectResult {
        fun drop(s: File?) {
            if (s != null && !keepStage) s.delete()
        }
        // azu27 第十七輪：上一次存檔還在待確認的（[unconfirmed]）一樣不寫
        if (synchronized(rescuedKeys) { key in rescuedKeys } || isUnconfirmedKey(key)) {
            drop(staged)
            return DirectResult(Direct.FAILED, Why.BLOCKED)
        }
        // 1. 目標現在的樣子
        val presence = try {
            t.presence()
        } catch (_: Exception) {
            Presence.UNKNOWN
        }
        if (presence == Presence.UNKNOWN) {
            drop(staged)
            return DirectResult(Direct.FAILED, Why.TARGET_UNKNOWN)
        }
        val existed = presence == Presence.HAS
        val targetId = t.file?.absolutePath ?: (t.uri ?: "")
        fun timeNow(): Long = try {
            t.timeOf()
        } catch (_: Exception) {
            0L
        }

        // azu27 第七輪（Codex 第 10 項）：這一張上一次沒改成的修改時間先補上；補不上就照這次實際讀到的時間算
        if (existed) settlePendingTime(targetId, ::timeNow, { readOnce(t.read) }) { time -> t.setTime(time) }
        val beforeTime = if (existed) timeNow() else 0L
        if (existed && (t.file != null || t.mustKnowTime) && beforeTime <= 0L) {
            drop(staged)
            return DirectResult(Direct.FAILED, Why.TIME_UNKNOWN)
        }
        // 2. 新內容
        val stage = staged ?: write?.let { stageDirect(stageDir, t.name, verify, prepare, it) }
            ?: return DirectResult(Direct.FAILED, Why.NO_STAGE)
        // 3. 寫入前版本。救援資料夾放不下就不寫（上限是硬的，Codex 第 25 項）：邊存邊佔位置，放不下就停、這次存到一半的刪掉
        var full = false
        val before = keepBefore(rescueDir, t.name, existed, full = { full = true }, read = t.read)
        if (before == null) {
            drop(stage)
            return DirectResult(Direct.FAILED, if (full) Why.RESCUE_FULL else Why.NO_BEFORE)
        }
        val kept = before as? Before.Kept
        // azu27 第七輪（原則 3；Codex 第 11 項）：要蓋掉的要是呼叫的人核對過的那一份。剛剛存下來的寫入前版本不是它
        // （核對之後、打開之前又被改過；或目標已經不在）就不寫——目標還沒打開，完全沒動
        val expect = t.expect
        if (expect != null && (kept == null || kept.size != expect.size || kept.sha != expect.sha)) {
            kept?.file?.delete()
            drop(stage)
            return DirectResult(Direct.FAILED, Why.CHANGED)
        }
        // 4. 處理中紀錄（打開目標之前寫好）。「寫入前 + 1 秒」的寫入前，就是剛剛實際讀到的 [beforeTime]（Codex 第 10 項）
        val newTime = if (t.timeRule) AzuMediaDates.afterSave(existed, beforeTime, newFileTime) else 0L
        val op = java.util.UUID.randomUUID().toString()
        val taken = if (!existed) {
            AzuDirectJournal.NO_TAKEN
        } else {
            try {
                t.takenOf()
            } catch (_: Exception) {
                AzuDirectJournal.NO_TAKEN
            }
        }
        // azu27 第九輪（Codex 抽查第 5 項）：這次寫進去的內容該有的拍攝時間另外記（另存蓋到別張上時，它是來源那張的，跟上面那個不一樣）
        val editedTaken = try {
            t.editedTakenOf()
        } catch (_: Exception) {
            null
        }
        val entry = try {
            AzuDirectJournal.Entry(
                op, targetId, t.file == null, t.name,
                kept?.file?.path ?: "", kept?.size ?: 0L, kept?.sha ?: "", beforeTime,
                stage.path, keepStage, stage.length(), sha256(stage), newTime, processToken, System.currentTimeMillis(),
                taken = taken, editedTaken = editedTaken,
            )
        } catch (_: Exception) {
            null
        }
        if (entry == null || !AzuDirectJournal.put(entry)) {
            kept?.file?.delete()
            drop(stage)
            return DirectResult(Direct.FAILED, Why.NO_JOURNAL)
        }
        // azu27 第八輪（Codex 第 12 項）：一開始這個位置沒有檔（所以沒有寫入前的版本可以留）。準備新內容、記紀錄花了一點時間，
        // 打開（會清空）之前再看一次：這段時間冒出同名的檔（別的 App 剛存的）、或看不出來在不在，就不打開——目標完全沒動
        if (!existed) {
            val still = try {
                t.presence()
            } catch (_: Exception) {
                Presence.UNKNOWN
            }
            if (still != Presence.NONE) {
                AzuDirectJournal.remove(op)
                kept?.file?.delete()
                drop(stage)
                return DirectResult(Direct.FAILED, Why.CHANGED)
            }
        }
        // 5. 打開（清空）、寫、讀回確認；失敗放回。期間每隔一小段碰一下紀錄檔（心跳）：
        //    被砍掉之後，下次開 App 才知道目標檔最晚該停在什麼時候（之後又被別人動過的就不自動放回）
        val r = AzuDirectJournal.beating(op) {
            val out = try {
                t.open()
            } catch (_: Exception) {
                null
            }
            commitDirect(
                stage, out, before, rescueDir, t.read,
                reopen = {
                    try {
                        t.open()
                    } catch (_: Exception) {
                        null
                    }
                },
                discard = t.discard, keepStage = keepStage, timeOf = ::timeNow,
                beforeRestore = { AzuDirectJournal.put(entry.copy(phase = AzuDirectJournal.RESTORING)) },
                stageSha = entry.newSha,
            )
        }
        return when (r) {
            Direct.OK -> {
                // 6. 修改時間（在鎖裡改、讀回確認）
                val gen = synchronized(writeGens) { (++writeGenCounter).also { writeGens[key] = it } }
                val applied = newTime > 0L && try {
                    t.setTime(newTime)
                } catch (_: Exception) {
                    false
                }
                stamp?.let {
                    it.time = if (newTime > 0L) newTime else 0L
                    it.applied = applied
                    it.gen = gen
                    it.key = key
                }
                // 要照規則、而且這次該有時間（覆蓋已有的檔，或新檔知道來源的時間）卻沒改成：照實回報
                val timeKept = !t.timeRule || (newTime <= 0L && !existed) || applied
                // 這一張之前留的「只差修改時間」紀錄作廢（內容換過了）。這次沒改成的：處理中紀錄改記成「只差修改時間」留著，
                // 下次寫這一張之前、下次開 App 再試（Codex 第 9 項：原本直接拿掉紀錄）；改成了才拿掉
                dropPendingTime(targetId)
                val pending = newTime > 0L && !applied && AzuDirectJournal.put(
                    entry.copy(
                        phase = AzuDirectJournal.TIME_NEW, wroteTime = timeNow(), before = "", stage = "",
                        taken = AzuDirectJournal.NO_TAKEN, editedTaken = null,
                    )
                )
                if (!pending) AzuDirectJournal.remove(op)
                if (existed && t.file != null) AzuThumbKeys.contentChanged(t.file.absolutePath)
                written(t.file?.absolutePath ?: t.lockPath, kept?.let { AzuHash.Copied(it.size, it.sha) }, AzuHash.Copied(entry.newSize, entry.newSha))
                DirectResult(Direct.OK, timeKept = timeKept)
            }

            Direct.FAILED -> {
                // 內容放回原樣（或根本沒動到）：修改時間也放回寫入前的（重新打開、寫回都會改掉它）。
                // 放不回去要照實回報、留紀錄下次再試（Codex 第 9 項：原本不看結果）
                var timeBack = true
                var pending = false
                if (existed && beforeTime > 0L && !AzuMediaDates.sameTime(timeNow(), beforeTime)) {
                    timeBack = try {
                        t.setTime(beforeTime)
                    } catch (_: Exception) {
                        false
                    }
                    if (!timeBack) {
                        val older = AzuDirectJournal.timeOnly(targetId).lastOrNull()
                        if (older != null) {
                            // 這一張本來就有一筆還沒補上的（放回去的內容就是那一筆講的那一份）：照舊等它，只更新檔案現在的時間
                            AzuDirectJournal.put(older.copy(wroteTime = timeNow()))
                        } else {
                            pending = AzuDirectJournal.put(
                                entry.copy(
                                    phase = AzuDirectJournal.TIME_BEFORE, wroteTime = timeNow(), before = "", stage = "",
                                    taken = AzuDirectJournal.NO_TAKEN, editedTaken = null,
                                )
                            )
                        }
                    }
                }
                if (!pending) AzuDirectJournal.remove(op)
                DirectResult(Direct.FAILED, timeKept = timeBack)
            }

            Direct.RESCUED -> {
                synchronized(rescuedKeys) { rescuedKeys.add(key) }
                // 這一張之前留的「只差修改時間」紀錄作廢（目標已經不是那一筆講的那一份）
                dropPendingTime(targetId)
                // 7. 寫入前的版本匯出到看得到的資料夾（帶原本的修改時間；確定公開了、讀回雜湊相同才算，見 AzuRescueCopy）：
                //    成功才清掉 App 裡的、拿掉紀錄；失敗留著，下次開 App 再匯出
                val export = exporter
                val beforeFile = kept?.file
                val exported = if (beforeFile == null || export == null) {
                    null
                } else {
                    try {
                        export(AzuRescueCopy.Request(beforeFile, t.name, beforeTime, taken))
                    } catch (_: Exception) {
                        null
                    }
                }
                var edited = false
                var editedTimeKept = true
                var editedTakenKept = true
                if (exported != null && export != null) {
                    // 這次編輯的結果也存一份（Claude 小問題 3：原本匯出寫入前的版本之後就把它刪了）。
                    // 復原原圖時那一份是原圖備份本身：不匯出、不刪
                    var leftInCache: File? = null
                    var editedWaiting = false
                    if (!keepStage) {
                        val moved = File(rescueDir, "after-" + stage.name)
                        val after = moved.takeIf { it.isFile } ?: stage.takeIf { it.isFile }
                        if (after != null) {
                            // 編輯結果也帶拍攝時間（原本不帶：Android 8～10 系統會照 EXIF 重算）。azu27 第九輪（Codex 抽查第 5 項）：
                            // 帶的是「這次寫進去的內容該有的」（另存蓋到別張上時是來源那張的），不是被蓋掉那一張寫入前的
                            val second = try {
                                export(AzuRescueCopy.Request(after, AzuRescueCopy.editedName(t.name), newTime, entry.takenForEdited))
                            } catch (_: Exception) {
                                null
                            }
                            if (second != null) {
                                after.delete()
                                edited = true
                                editedTimeKept = second.timeKept
                                editedTakenKept = second.takenKept
                            } else {
                                editedWaiting = true
                                if (after.parentFile?.absolutePath != rescueDir.absolutePath) leftInCache = after
                            }
                        } else if (!(AzuDirectRecover.surelyGone(moved) && AzuDirectRecover.surelyGone(stage))) {
                            // azu27 第九輪（Codex 抽查第 2 項）：兩個位置都看不到那一份，可是也不能確定它不在了（現在讀不到）：
                            // 紀錄留著，下次開 App 再看（原本當成沒有這一份，紀錄直接收掉）
                            editedWaiting = true
                        }
                    }
                    // azu27 第八輪（Codex 第 19 項）：這次編輯的結果還沒匯出去：紀錄留著，改記成「只差這一份」（寫入前那份已經處理好），
                    // 下次開 App 只補它——檔名、該有的修改時間、寫入前的拍攝時間都還在。原本直接拿掉紀錄，它就變成沒有紀錄的救援檔：
                    // 匯出時檔名是時間、不帶拍攝時間；搬不進救援資料夾的 1 小時後還會被當成殘留清掉。
                    // 先改記、再收掉寫入前那一份（中間被砍掉，下次開 App 不會把「寫入前的版本不見了」說成遺失）。
                    // azu27 第九輪（Codex 抽查第 3 項）：改記確定寫進去了才收。記不下來（多半是空間滿了）就什麼都不收——舊紀錄、
                    // 寫入前那一份、這次編輯的結果都原樣留著，下次開 App 照舊紀錄再做一次（寫入前的版本可能因此多匯出一份）。
                    // 原本記不下來照樣收掉寫入前那一份、拿掉舊紀錄：編輯結果就沒有紀錄指著，留在暫存區的之後被當成殘留清掉
                    if (!editedWaiting) {
                        beforeFile?.delete()
                        AzuDirectJournal.remove(op)
                    } else if (AzuDirectJournal.put(AzuDirectJournal.editedOnly(entry))) {
                        beforeFile?.delete()
                        // 還留在暫存區的：寫入前那份刪掉之後有位置了，搬進救援資料夾（暫存區會被系統清；紀錄兩個位置都認得）
                        leftInCache?.let { moveIntoRescue(it, rescueDir) }
                    }
                }
                // 兩份裡哪一份沒保住都要照實說，而且說得出是幾份
                val timeLost = (if (exported?.timeKept == false) 1 else 0) + (if (editedTimeKept) 0 else 1)
                val takenDiffers = (if (exported?.takenKept == false) 1 else 0) + (if (editedTakenKept) 0 else 1)
                val result = DirectResult(
                    Direct.RESCUED, exportedTo = exported?.to, editedExported = edited,
                    exportTimeKept = timeLost == 0, exportTakenKept = takenDiffers == 0,
                    exportTimeLost = timeLost, exportTakenDiffers = takenDiffers,
                )
                try {
                    onRescued?.invoke(t.name, result)
                } catch (_: Exception) {
                }
                result
            }
        }
    }

    /** 檔案路徑的直接寫目標（[open]／[read] 用 App 的讀寫函式，記憶卡、網址都能開） */
    fun fileTarget(
        path: String,
        exists: () -> Boolean,
        open: () -> OutputStream?,
        read: () -> java.io.InputStream?,
        discard: () -> Unit = {},
        takenOf: () -> String = { AzuDirectJournal.NO_TAKEN },
        expect: AzuHash.Copied? = null,
        timeOf: () -> Long = { File(path).lastModified() },
        setTime: (Long) -> Boolean = { setTimeChecked(File(path), it) },
        // azu27 第九輪（Codex 抽查第 5 項）：檔案路徑的寫入（編輯、另存、旋轉、縮小、復原）動手前都在 AzuTakenKeep 登記過這個路徑
        editedTakenOf: () -> String? = { AzuDirectJournal.plannedTakenCode(path) },
    ): DirectTarget = DirectTarget(
        file = File(path), uri = null, name = File(path).name,
        presence = { if (exists()) Presence.HAS else Presence.NONE },
        open = open, read = read,
        timeOf = timeOf,
        setTime = setTime,
        discard = discard,
        takenOf = takenOf,
        expect = expect,
        editedTakenOf = editedTakenOf,
    )

    /**
     * [direct] 的舊寫法（目標在不在由呼叫的人先查好 [targetExists]）。給了 [target] 才照「原本 + 1 秒」改時間、記到 [stamp]；
     * 新的呼叫端用 [direct] + [fileTarget]（在不在也在寫入鎖裡查）。
     */
    fun writeDirect(
        stageDir: File,
        rescueDir: File,
        targetName: String,
        targetExists: Boolean,
        open: () -> OutputStream?,
        read: () -> java.io.InputStream?,
        discard: () -> Unit = {},
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        target: File? = null,
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        write: (OutputStream) -> Boolean,
    ): Direct = direct(
        DirectTarget(
            file = target, uri = null, name = targetName,
            presence = { if (targetExists) Presence.HAS else Presence.NONE },
            open = open, read = read,
            timeOf = { target?.lastModified() ?: 0L },
            setTime = { t -> target != null && setTimeChecked(target, t) },
            discard = discard,
            timeRule = target != null,
        ),
        stageDir, rescueDir, newFileTime, stamp, verify = verify, prepare = prepare, write = write,
    ).direct

    /** 開 App 時：上次直接寫到一半被砍掉留下的暫存檔（超過 1 小時的）清掉 */
    fun cleanupDirectStage(stageDir: File, now: Long = System.currentTimeMillis()) {
        // 還有直接寫紀錄要用的（下次開 App 比對用）不刪
        stageDir.listFiles()?.forEach { if (now - it.lastModified() > 60 * 60 * 1000L && !AzuDirectJournal.uses(it)) it.delete() }
    }

    // ---------------------------------------------------------------- 記憶卡（SAF）

    private fun safJournalDir(): File? = safDir

    /**
     * Android 8～10 記憶卡這類只能走系統文件介面的位置：一樣先寫暫存檔、確認好，再用 renameDocument 換上（見 [AzuDocSwap]）。
     * 回傳 NO_DIRECT_ACCESS = 拿不到資料夾的文件權限、或檔案系統不支援改名，原檔沒動，呼叫的人走原本的寫法（已先備份）。
     * [prepare] 拿到暫存檔的路徑（抄 EXIF 用；AzuKeepDates.writeExif 寫不進路徑時會自己改走 SAF）。
     */
    fun replaceViaSaf(
        context: android.content.Context,
        target: File,
        prepare: (String) -> Boolean = { true },
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        expect: AzuHash.Copied? = null,
        write: (OutputStream) -> Boolean,
    ): Result = synchronized(lockFor(target.absolutePath)) {
        val parentPath = target.parent ?: return Result.NO_DIRECT_ACCESS
        val docs = SafDocs.of(context, parentPath) ?: return Result.NO_DIRECT_ACCESS
        replaceInDocs(docs, target, { d, n -> d.open(n)?.use { decodes(it) } == true }, prepare, newFileTime, stamp, expect, write)
    }

    /**
     * [replaceViaSaf] 拿到資料夾之後的部分（azu27 第十輪抽出來：資料夾的操作都走 [docs]，單元測試拿假的資料夾直接跑整段）。
     * [verify]：暫存檔寫好之後確認打得開（正式的是解得出寬高）
     */
    internal fun replaceInDocs(
        docs: AzuDocSwap.Docs,
        target: File,
        verify: (AzuDocSwap.Docs, String) -> Boolean,
        prepare: (String) -> Boolean = { true },
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        expect: AzuHash.Copied? = null,
        write: (OutputStream) -> Boolean,
    ): Result = synchronized(lockFor(target.absolutePath)) {
        val parentPath = target.parent ?: return Result.NO_DIRECT_ACCESS
        // azu27 第十七輪：這張上一次存檔還在待確認（[unconfirmed]）就不開始——還沒記、還沒建任何檔
        if (isUnconfirmed(target.absolutePath)) return@synchronized Result.PENDING
        // azu27 第五輪（Codex 第 10 項）：寫入前的時間在鎖裡讀、算（見 [replace]）；記憶卡上檔案時間通常改不了（applied = false），
        // 上層用 [restamp] 改媒體庫的
        val existed = target.exists()
        // azu27 第七輪（Codex 第 10 項）：同 [replace]，先補上一次沒改成的時間，再照這次實際讀到的算
        if (existed) settlePendingTime(target.absolutePath, { target.lastModified() }, { hashOf(target) }) { setTimeChecked(target, it) }
        val actual = if (existed) target.lastModified() else 0L
        if (existed && actual <= 0L) return@synchronized Result.FAILED
        val time = AzuMediaDates.afterSave(existed, actual, newFileTime)
        stamp?.direct = null
        // azu27 第七輪：要蓋掉的應該是哪一份（[expect]）在換上之前核對，不是就不換（目標沒動）；順便記下寫入前的內容
        val (may, beforeHash) = checkExpected(target, expect, stamp)
        if (!may) return@synchronized Result.FAILED
        val names = AzuDocSwap.Names.forTarget(target.name, java.lang.Long.toHexString(tmpCounter.incrementAndGet()))
        val journal = safJournalDir()?.let { File(it, safRecordName(parentPath, names.tmp)) }
        // azu27 第十五輪：新內容的大小和雜湊（ready 量的），換上之後讀回目標核對用
        var fresh: AzuHash.Copied? = null
        // azu27 第十輪（Codex 抽查 A4、(b)）：紀錄多記一行（[AzuDocSwap.Meta]）——原檔寫入前的修改時間、換上之後該有的修改時間、
        // 原檔和這次寫進去的內容各自該有的媒體庫拍攝時間（這次操作登記的那個值；沒登記就跟原檔一樣）。
        // 換到一半被砍掉、下次開 App 救回之後，補修改時間、對拍攝時間用（[recoverSaf]）
        val path = target.absolutePath
        val takenBefore = if (!existed) AzuDirectJournal.NO_TAKEN else try {
            takenProbe?.invoke(path)
        } catch (_: Exception) {
            null
        } ?: AzuDirectJournal.NO_TAKEN
        val meta = AzuDocSwap.Meta(
            beforeTime = actual,
            newTime = time,
            taken = takenBefore,
            editedTaken = AzuDirectJournal.plannedTakenCode(path) ?: takenBefore,
        )
        var result: Result? = null
        try {
            result = AzuDocSwap.replace(
                docs, names,
                verify = verify,
                prepare = { n -> prepare("$parentPath/$n") },
                write = write,
                // azu27 第八輪（Codex 第 17 項）：交換的紀錄確定寫到儲存裝置上才開始（建暫存檔、換上）；寫不進去（App 的空間滿了…）
                // 就不做——目標沒動，回傳 NO_DIRECT_ACCESS，呼叫的人走原本的寫法。原本寫紀錄不看結果照樣交換：
                // 換到一半又被砍掉，原檔就停在看不到的暫存檔名上，沒有紀錄可以救
                record = { journal != null && writeSafRecord(journal, AzuDocSwap.Record(parentPath, names, meta).encode()) },
                // azu27 第十輪：新內容確認好、要開始換上之前，把它的大小和雜湊補記進同一筆紀錄（救回時拿來認「留著的是不是這一份」）。
                // 讀不到、記不下來就不換
                // azu27 第十四輪（Codex 抽查第十三輪 A1）：同時記原檔的大小和雜湊（寫入前核對過的就用那個，沒有就在這裡讀一次）。
                // 救回時改名留著的「-原圖」對得上，才照原檔的值收尾。
                // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）：原本有檔、量不到原檔的內容就不換（回傳 NO_DIRECT_ACCESS，走原本的寫法）。
                // 原本量不到照樣換、記 -1：換到一半被砍掉的話，改名留著的「-原圖」證明不了是原檔，救回時被普通重掃、日期被洗成檔案時間
                // azu27 第十六輪：量不到原檔時，新內容的大小和雜湊照樣先記進紀錄再回 false——暫存檔現在會留著（A2），
                // 之後留給救回的話，才證明得了它就是確認過的那一份（叫「-編輯後」、照新內容收尾；證明不了的叫「-可能不完整」、不寫日期）
                ready = {
                    val now = hashOfDoc(docs, names.tmp)
                    val before = if (existed) beforeHash ?: hashOfDoc(docs, target.name) else null
                    fresh = now
                    val saved = now != null && journal != null &&
                        writeSafRecord(journal, AzuDocSwap.Record(parentPath, names, meta.copy(newSize = now.size, newSha = now.sha, beforeSize = before?.size ?: -1L, beforeSha = before?.sha ?: "")).encode())
                    saved && (!existed || before != null)
                },
                // azu27 第十五輪（規則 (b)）：換上之後讀回目標，核對得上新內容才刪換下來的原檔。
                // azu27 第十六輪（Codex 抽查第十五輪 A1）：核對得上才回 OK（另存新檔也核對）；核對不了是 PENDING
                confirm = {
                    val f = fresh
                    f != null && hashOfDoc(docs, target.name)?.let { it.size == f.size && it.sha == f.sha } == true
                },
                // azu27 第八輪（Codex 第 12 項）：一開始這個位置沒有檔、準備好要換上的時候卻有了（別的 App 剛存的）：
                // AzuDocSwap 不換掉它、回傳 FAILED；原因記在 [stamp]，呼叫的人照「準備期間有變動」說
                appeared = { stamp?.direct = DirectResult(Direct.FAILED, Why.CHANGED) },
                // azu27 第十六輪（Codex 抽查第十五輪 A3）：上面的時間、原檔雜湊是照檔案路徑看到的 [existed] 準備的；
                // 資料夾（SAF）查到的不一樣就不開始
                had = existed,
            )
            when (result) {
                // 只有讀回核對過的才收尾（寫修改時間、縮圖鍵、通知「寫進去的是哪一份」——這次知道是哪一份了，直接交出去，不用再讀一次）
                Result.OK -> {
                    stampWritten(target, time, stamp, actual)
                    AzuThumbKeys.contentChanged(target.absolutePath)
                    written(target.absolutePath, beforeHash, fresh)
                }
                // 待確認：不寫任何日期、不算寫過。只換縮圖鍵（目標的內容可能已經換了，格子不要拿舊圖；這不是日期）
                // azu27 第十七輪：記下這張待確認（[unconfirmed]），救回收掉這筆紀錄之前不再寫它
                Result.PENDING -> {
                    AzuThumbKeys.contentChanged(target.absolutePath)
                    journal?.let { noteUnconfirmed(target.absolutePath, it.name) }
                }
                // 退回別的寫法、沒存成（別人放了同名檔、換上前查不出目標）：驗證過的暫存檔還留著的話登記起來，
                // 之後同一張寫成了、內容對得上才收（[settleLeftovers]；使用者再存一次同樣的內容，就不會多一份「-編輯後」）
                Result.NO_DIRECT_ACCESS, Result.FAILED -> fresh?.let { noteLeftover(target.absolutePath, Leftover(docs, names, journal, it)) }
                else -> Unit
            }
            result ?: Result.FAILED
        } finally {
            // azu27 第九輪（Codex 抽查第 6 項）：暫存檔、換下來的原檔都「確定不在」才收紀錄（原本查詢失敗也算不在）。
            // azu27 第十六輪：待確認的一律不收（另存新檔換上了卻核對不了，兩個暫存的名字都空了，紀錄還是要留給救回）
            if (result != Result.PENDING && AzuDocSwap.settled(docs, names)) journal?.delete()
        }
    }

    /** 記憶卡交換紀錄的檔名：資料夾和暫存檔名算出來的（救回時拿來核對紀錄裡的檔名那幾行沒壞，azu27 第十五輪） */
    internal fun safRecordName(parentPath: String, tmp: String): String = Integer.toHexString((parentPath + tmp).hashCode()) + ".txt"

    /**
     * 記憶卡交換的紀錄（[replaceViaSaf]）：確定寫到儲存裝置上才回傳 true（先寫 .part、fsync，再一步改成正式檔名）。
     * 寫不進去回傳 false，寫到一半的那份收掉
     */
    internal fun writeSafRecord(file: File, text: String): Boolean {
        val part = File(file.parentFile, file.name + PART_SUFFIX)
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(part).use {
                it.write(text.toByteArray(Charsets.UTF_8))
                it.flush()
                it.fd.sync()
            }
            java.nio.file.Files.move(
                part.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
            true
        } catch (_: Exception) {
            part.delete()
            false
        }
    }

    /**
     * 開 App 時（背景）：記憶卡上換到一半被砍掉的照紀錄修好；回傳要重新掃描的路徑，連每個路徑的媒體庫該怎麼收尾
     * （交給 [AzuDirectRecover.settleItems]）。
     * [setAside]（azu27 第八輪，Codex 第 17 項）：原本的位置後來有了別的檔（第十一輪起：或證明不了那個位置現在的檔就是那次存的新內容）、
     * 原檔改成看得到的名字留著的時候叫（資料夾、原本的檔名、原檔現在的名字、那次編輯的結果現在的名字——沒改成是 null），拿來告訴使用者。
     * [editedAside]（azu27 第十一輪，Codex 抽查 A-1）：那次編輯的結果沒有換上、改成看得到的名字留著的時候叫
     * （資料夾、原本的檔名、它現在的名字、原檔是不是已經不在了）。
     * [settle]（azu27 第十一輪，Codex 抽查 A-4）：一筆紀錄動到的路徑，在那張照片的操作鎖裡就交給它對媒體庫（沒有預設值，見 [recoverSafIn]）
     */
    internal fun recoverSaf(
        context: android.content.Context,
        settle: (List<AzuDirectRecover.Item>) -> Unit,
        editedAside: (dir: String, target: String, edited: String, originalGone: Boolean) -> Unit = { _, _, _, _ -> },
        setAside: (dir: String, target: String, original: String, edited: String?) -> Unit = { _, _, _, _ -> },
    ): List<AzuDirectRecover.Item> = recoverSafIn(
        { SafDocs.of(context, it) }, org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken(),
        settle = settle, editedAside = editedAside, setAside = setAside,
    )

    /**
     * [recoverSaf] 拿資料夾以外的部分（azu27 第十輪抽出來：資料夾的操作走 [docsOf] 給的，單元測試拿假的資料夾直接跑整段）。
     * [docsOf]：一個資料夾的操作，拿不到權限回傳 null。[mayWrite]＝Android 8～10（App 可以改媒體庫的拍攝時間）。
     * [fileOf]：路徑對到的檔（單元測試拿來模擬修改時間改不上去的記憶卡）。
     *
     * azu27 第十輪（Codex 抽查 A4、(b)）：救回之後照「現在留在目標位置的是哪一份」（[AzuDocSwap.leftAfter]）收尾——
     * - 那次存檔的新內容：走正常存檔的補時間（[stampWritten]：改成原本的 + 1 秒，改不上去就留一筆「只差修改時間」的紀錄，
     *   下次寫這張之前、下次開 App 再補），媒體庫的修改時間掃描完補、拍攝時間照新內容該有的對。
     *   整個換完、只差收尾就被砍掉的（什麼檔都不用動）也一樣——原本這種直接收掉紀錄，連重新掃描都沒有。
     * - 原檔放回去了：拍攝時間照原檔的對。
     * - 舊紀錄沒記這些、認不出是哪一份：照舊只重新掃描。
     * 原本救回之後一律只重新掃描。
     *
     * azu27 第十一輪（Codex 抽查 A-4）：一筆紀錄從頭到尾在那張照片的操作鎖（[AzuPhotoOp]，跟編輯、旋轉、復原同一把）和寫入鎖裡做，
     * 它動到的路徑在鎖裡就交給 [settle] 對媒體庫（登記拍攝時間、開始重新掃描；回傳值照舊是全部的清單，給測試看）。
     * 原本只拿寫入鎖，而且全部紀錄都做完、鎖都放掉之後才一起收尾：等其他紀錄的那段時間同一個路徑又被存進別張的話，
     * 舊的拍攝時間會被登記到新的那一份上。每一筆也多記鎖裡看到的檔案身分（[idOf]）和寫入次數，收尾時拿來認還是不是那一份。
     *
     * azu27 第十五輪（見決策紀錄「第十五輪審查修正（一）」，三條規則）：
     * - 紀錄的檔名那幾行讀不懂、不合命名規則、紀錄檔名對不上資料夾和暫存檔名：整筆留著、什麼都不動（原本讀不懂就刪紀錄）。
     * - 收尾只發給內容證明過的（規則 (c)）：目標是換上的新內容（不是 [AzuDocSwap.Plan.hold]、那次編輯的結果沒有改名留著）、
     *   目標是放回去的原檔、改名留著的原檔、改名留著的那次編輯結果，各自在現在的名字上讀回核對得上才發。
     *   其他一律不發——不再有「普通重掃」（Android 8～10 的記憶卡上重掃會把沒有 EXIF 的拍攝時間洗成檔案時間）。
     * - 讀不到內容、收尾出錯（[settle] 丟例外）：紀錄留著、延後次數加一寫回紀錄，下次開 App 再做；
     *   延後到 [AzuDocSwap.MAX_TRIES] 次就不再延後，證明不了的照證明不了處理、紀錄收掉（原本收尾出錯每次開 App 都重做，沒有上限）。
     * - 收尾過的記進紀錄（還有檔沒改成名字、紀錄要留著的時候，下次不重做）。
     */
    internal fun recoverSafIn(
        docsOf: (String) -> AzuDocSwap.Docs?,
        mayWrite: Boolean,
        now: Long = System.currentTimeMillis(),
        fileOf: (String) -> File = { File(it) },
        idOf: (String) -> org.fossify.commons.helpers.AzuTakenKeep.FileId? = { org.fossify.commons.helpers.AzuTakenKeep.fileId(it) },
        settle: (List<AzuDirectRecover.Item>) -> Unit = {},
        editedAside: (dir: String, target: String, edited: String, originalGone: Boolean) -> Unit = { _, _, _, _ -> },
        setAside: (dir: String, target: String, original: String, edited: String?) -> Unit = { _, _, _, _ -> },
    ): List<AzuDirectRecover.Item> {
        val out = ArrayList<AzuDirectRecover.Item>()

        // 一個要重新掃描的路徑。[time]：媒體庫的修改時間該是多少（0＝不補）；[code]：拍攝時間該照哪個值
        // azu27 第十九輪：[id] 是核對內容「之前」看到的檔案身分（[provenAt] 記的），不是建這一筆的時候才去看的
        fun item(path: String, time: Long, code: String, id: org.fossify.commons.helpers.AzuTakenKeep.FileId?, fresh: Boolean = false) = AzuDirectRecover.Item(
            path, time, AzuDirectRecover.planForSwap(code, fresh, mayWrite), AzuDirectRecover.seenOf(fileOf(path)), true,
            writeGen(path), id,
        )

        // 一筆紀錄在 [path] 這張照片的操作鎖、寫入鎖裡做（azu27 第十一輪，Codex 抽查 A-4）
        fun locked(path: String, block: () -> Unit) = AzuPhotoOp.run(path) {
            synchronized(lockFor(path)) { block() }
        }
        safJournalDir()?.listFiles()?.forEach { entry ->
            // 剛寫的紀錄可能是現在正在存的那張，不碰（跟 cleanupLeftovers 一樣等 60 秒）
            if (now - entry.lastModified() < RECORD_QUIET_MS) return@forEach
            // 寫到一半的紀錄（.part）還沒生效（那時候還沒開始建暫存檔、交換；救回時寫到一半的，正式的那份還在），不是紀錄：收掉
            if (entry.name.endsWith(PART_SUFFIX)) {
                entry.delete()
                return@forEach
            }
            try {
                val record = AzuDocSwap.Record.decode(entry.readText())
                val names = record?.names
                // azu27 第十五輪（規則 (a)）：檔名那幾行讀不懂、不合命名規則、紀錄檔名對不上資料夾和暫存檔名的，照它動檔可能動到別的檔：
                // 整筆留著、什麼都不動。原本讀不懂就把紀錄刪掉——停在暫存檔名上的原檔就再也沒有人去放回來
                if (record == null || names == null || !names.wellFormed() || entry.name != safRecordName(record.parentPath, names.tmp)) {
                    logSaf("記憶卡存檔修復：紀錄的檔名對不上，留著不動 ${entry.name}", warn = true)
                    return@forEach
                }
                val parentPath = record.parentPath
                val docs = docsOf(parentPath)
                if (docs == null) {
                    logSaf("記憶卡存檔修復：拿不到資料夾權限，下次再試 $parentPath", warn = true)
                    return@forEach
                }
                val path = "$parentPath/${names.target}"
                locked(path) one@{
                    // azu27 第十八輪：救回現在會在 App 開著時再跑（[recheck]）。上面讀紀錄的時候還沒拿鎖——等鎖的期間，拿著鎖的那次存檔
                    // 可能做完了、把自己的紀錄收掉或改寫了（存超過 60 秒的大檔）。拿到鎖之後紀錄不是剛才讀到的那一份就不做，
                    // 留給下一次（照舊的那一份去動檔、補日期都不對）
                    val unchanged = try {
                        entry.isFile && AzuDocSwap.Record.decode(entry.readText()) == record
                    } catch (_: Exception) {
                        false
                    }
                    if (!unchanged) return@one
                    // 紀錄不可信（[AzuDocSwap.Record.intact]）：meta 是 null——什麼都證明不了，只保留、不收尾；也當成原本可能有檔（unsure）
                    val meta = record.meta
                    val proof = AzuDocSwap.Proof(meta, unsure = !record.intact) { name -> hashOfDoc(docs, name) }
                    var plan = record.plan
                    val final = plan.tries >= AzuDocSwap.MAX_TRIES
                    // 救回計畫寫回同一筆紀錄（[AzuDocSwap.Plan]：先寫進紀錄再動檔）
                    fun save(next: AzuDocSwap.Plan): Boolean =
                        writeSafRecord(entry, record.copy(plan = next).encode()).also { if (it) plan = next }
                    var later = false
                    val did = AzuDocSwap.recover(
                        docs, names, proof,
                        kept = { edited, originalGone ->
                            try {
                                editedAside(parentPath, names.target, edited, originalGone)
                            } catch (_: Exception) {
                            }
                        },
                        plan = plan,
                        save = { save(it) },
                        final = final,
                        later = { later = true },
                    ) { original, edited ->
                        try {
                            setAside(parentPath, names.target, original, edited)
                        } catch (_: Exception) {
                        }
                    }
                    if (did == AzuDocSwap.UNSURE || did == AzuDocSwap.NOT_SAVED) {
                        // azu27 第十一輪（Codex 抽查 A-2）：看不出來就整筆留到下次
                        logSaf("記憶卡存檔修復：$did，下次再試 ${names.target}", warn = true)
                        return@one
                    }
                    if (did.isNotEmpty()) logSaf("記憶卡存檔修復：$did ${names.target}")

                    // 收尾：只發給內容證明過的（規則 (c)）。讀不到的這次不發、延後
                    fun sure(m: AzuDocSwap.Match): AzuDocSwap.Match? {
                        if (m != AzuDocSwap.Match.UNREADABLE || final) return m
                        later = true
                        return null
                    }
                    // 在不在：查不出來也延後（規則 (a)，不當成不在）。原本收尾時查不出來的當成不在、照樣收紀錄，就再也補不到了
                    fun there(name: String): Boolean = when (AzuDocSwap.seenOf(docs, name)) {
                        AzuDocSwap.Seen.YES -> true
                        AzuDocSwap.Seen.NO -> false
                        AzuDocSwap.Seen.UNKNOWN -> {
                            if (!final) later = true
                            false
                        }
                    }
                    // azu27 第十九輪（Codex 抽查第十八輪 A1）：核對內容之前先記這個路徑的檔案身分，核對得上之後再看一次，
                    // 不一樣就不收尾（延後）；收尾項目帶的也是核對前的那個身分（媒體庫那一半拿它跟現在的比，[AzuDirectRecover.stillRecovered]）。
                    // 原本核對完才照路徑補修改時間、建收尾項目時才去看身分：救回現在會在 App 開著時跑（[recheck]），
                    // 搬移、刪除、回收桶不跟救回共用鎖——核對完之後使用者把這張搬走、再搬一張同名的進來，日期就補到另一張上。
                    // 兩次看身分之間隔著整個讀檔算雜湊；第二次看完到補修改時間之間只剩幾行程式，沒有再讀檔
                    val seenIds = HashMap<String, org.fossify.commons.helpers.AzuTakenKeep.FileId?>()
                    fun provenAt(at: String, match: () -> AzuDocSwap.Match?): Boolean {
                        val before = idOf(at)
                        if (match() != AzuDocSwap.Match.YES) return false
                        if (idOf(at) != before) {
                            if (!final) later = true
                            logSaf("記憶卡存檔修復：核對內容的期間檔案換了，不收尾 $at", warn = true)
                            return false
                        }
                        seenIds[at] = before
                        return true
                    }
                    val from = out.size
                    var done = plan
                    if (meta != null) {
                        // 目標：換上的新內容（修改時間＝原本＋1 秒、拍攝時間照那次編輯登記的），或放回去的原檔（照原檔的）
                        // azu27 第十六輪（Codex 抽查第十五輪 A4）：目標是誰照紀錄記的（[AzuDocSwap.Plan.back]），內容只拿來確認。
                        // 記著「放回去的是原檔」就只核對原檔、用原檔的值；核對不了就延後，不改判成新內容。
                        // 原本先比新內容：原檔和編輯成果位元組相同時（另存蓋過內容一樣、日期不同的另一張），放回去的原檔
                        // 被當成新內容，修改時間＋1 秒、拍攝日期用編輯後的
                        if (!plan.hold && !plan.doneTarget && there(names.target)) {
                            if (plan.back) {
                                if (provenAt(path) { sure(proof.ofOriginal(names.target)) }) {
                                    out.add(item(path, meta.beforeTime, meta.taken, seenIds[path]))
                                    done = done.copy(doneTarget = true)
                                }
                            } else if (plan.edited == null && provenAt(path) { sure(proof.of(names.target)) }) {
                                // azu27 第十六輪（窮舉測試找到的，跟 A4 同一類）：原檔和編輯成果位元組相同、還沒換上就被砍掉、
                                // 暫存檔又不見了——留在原位的原檔內容「對得上新內容」，會被當成換好的新內容（修改時間＋1 秒、拍攝日期用編輯後的）。
                                // 內容分不出來，看修改時間：還是存檔前記的那個值＝沒換過的原檔（新寫的檔是寫檔當下的時間，收尾過的是＋1 秒），
                                // 什麼日期都不寫
                                // azu27 第十七輪（Codex 抽查第十六輪 A1）：上面那條只在「內容分不出來」時才成立——紀錄記著原檔和新內容
                                // 大小、雜湊都一樣。原本沒有先看這個：內容確定不同的新圖（待確認、剛換上就被砍掉），修改時間剛好等於
                                // 存檔前的值時也被當成沒換過的原檔，修改時間沒＋1 秒、拍攝日期沒登記、沒重掃。
                                // 紀錄沒記到原檔的內容（量不到；那種情況交換不會開始，目標還是原檔）一樣分不出來，照舊看修改時間
                                val indistinct = !meta.hasBefore || (meta.beforeSize == meta.newSize && meta.beforeSha == meta.newSha)
                                if (indistinct && meta.beforeTime > 0L && fileOf(path).lastModified() == meta.beforeTime) {
                                    done = done.copy(doneTarget = true)
                                } else {
                                    stampWritten(fileOf(path), meta.newTime, null, meta.beforeTime)
                                    AzuThumbKeys.contentChanged(path)
                                    out.add(item(path, meta.newTime, meta.editedTaken, seenIds[path], fresh = true))
                                    done = done.copy(doneTarget = true)
                                }
                            }
                        }
                        // 改名留著的原檔：媒體庫的修改時間維持原本的（改名不動檔案時間）、拍攝時間照原本的
                        val original = plan.original
                        if (original != null && !plan.doneOriginal && there(original) &&
                            provenAt("$parentPath/$original") { sure(proof.ofOriginal(original)) }
                        ) {
                            out.add(item("$parentPath/$original", meta.beforeTime, meta.taken, seenIds["$parentPath/$original"]))
                            done = done.copy(doneOriginal = true)
                        }
                        // 改名留著的那次編輯結果：跟換上新內容一樣
                        val edited = plan.edited
                        if (edited != null && !plan.doneEdited && there(edited) &&
                            provenAt("$parentPath/$edited") { sure(proof.of(edited)) }
                        ) {
                            val at = "$parentPath/$edited"
                            stampWritten(fileOf(at), meta.newTime, null, meta.beforeTime)
                            out.add(item(at, meta.newTime, meta.editedTaken, seenIds[at], fresh = true))
                            done = done.copy(doneEdited = true)
                        }
                    }
                    val mine = out.subList(from, out.size).toList()
                    // azu27 第十五輪（Codex 抽查第十四輪 B1）：收尾出錯（[settle] 丟例外，正式的是 [AzuDirectRecover.settleItems] 回報沒做完）
                    // 不算收尾過，延後
                    val settled = mine.isEmpty() || try {
                        settle(mine)
                        true
                    } catch (_: Exception) {
                        false
                    }
                    if (!settled) done = plan
                    val deferred = later || !settled
                    // 暫存檔、換下來的原檔都「確定不在」才收紀錄（azu27 第九輪）；延後的等下次，延後次數到了照樣收
                    if (AzuDocSwap.settled(docs, names) && (!deferred || final)) {
                        entry.delete()
                        // azu27 第十七輪：這張待確認的那一筆收掉了（[unconfirmed]），可以再寫。
                        // 第十八輪：放行改成查的時候看紀錄檔還在不在（[isUnconfirmedKey]），這裡不用另外通知
                    } else {
                        if (deferred && !final) {
                            done = done.copy(tries = plan.tries + 1)
                            logSaf("記憶卡存檔修復：現在確認不了內容或收尾沒做完，下次再看 ${names.target}", warn = true)
                        }
                        if (done != plan) save(done)
                    }
                }
            } catch (e: Exception) {
                logSaf("記憶卡存檔修復失敗", warn = true, e = e)
            }
        }
        return out
    }

    /** 資料夾裡這個檔現在的大小和雜湊（走 [AzuDocSwap.Docs.open]，跟確認暫存檔打得開用的是同一條路；打不開、讀不到是 null） */
    private fun hashOfDoc(docs: AzuDocSwap.Docs, name: String): AzuHash.Copied? = try {
        var n = -1L
        AzuHash.sha256({ docs.open(name) }) { n = it }?.let { AzuHash.Copied(n, it) }
    } catch (_: Exception) {
        null
    }

    /** 記憶卡存檔修復的系統紀錄（單元測試裡沒有 android.util.Log：接住） */
    private fun logSaf(text: String, warn: Boolean = false, e: Throwable? = null) {
        try {
            if (warn) android.util.Log.w("AzuSafeWrite", text, e) else android.util.Log.i("AzuSafeWrite", text)
        } catch (_: Throwable) {
        }
    }

    /** 解得出寬高（從串流讀） */
    private fun decodes(input: java.io.InputStream): Boolean = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(input, null, opts)
        opts.outWidth > 0 && opts.outHeight > 0
    } catch (_: Exception) {
        false
    }

    /** 一個資料夾的 SAF 操作（只認檔名） */
    private class SafDocs(private val context: android.content.Context, private val dir: androidx.documentfile.provider.DocumentFile) : AzuDocSwap.Docs {
        private val resolver = context.contentResolver

        // 系統內建的「外部儲存空間」文件提供者：文件 ID 就是「磁碟區:路徑」，可以直接組出檔案的網址、查一次就知道在不在。
        // DocumentFile.findFile 每次都要列出整個資料夾（記憶卡上幾千張的資料夾很慢），只有別家提供者才用它。
        private val parentId: String? = try {
            if (dir.uri.authority == "com.android.externalstorage.documents") android.provider.DocumentsContract.getDocumentId(dir.uri) else null
        } catch (_: Exception) {
            null
        }

        /**
         * 查一個文件的檔名：沒有這一筆（查詢成功、一列都沒有）回傳 null；有這一筆但沒有檔名回傳 ""。
         * 查詢出錯（授權沒了、提供者掛了）會丟例外，不在這裡吞掉——azu27 第九輪（Codex 抽查第 6 項）：
         * 原本吞掉之後回傳「找不到」，跟「確定不在」分不出來，交換和救回就照「檔不在」處理（刪暫存檔、收紀錄）。
         * 系統的提供者對不存在的檔也是丟例外（不是回空的）：哪一種例外算「沒有這一筆」由 [AzuDocSwap.saysMissing] 認，不在這裡分。
         * azu27 第十輪（Codex 抽查 A2）：提供者沒有回答（回傳的 Cursor 是 null）也丟例外（[AzuDocSwap.NoAnswer]），
         * 不再跟「一列都沒有」一樣回傳 null（三種怎麼分在 [AzuDocSwap.nameFrom]，單元測試直接跑）
         */
        private fun queryName(uri: android.net.Uri): String? =
            resolver.query(uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                .use { c -> AzuDocSwap.nameFrom(c, first = { it.moveToFirst() }, name = { it.getString(0) }) }

        /** 這個資料夾自己查得到嗎（出錯、提供者沒有回答會丟例外）。記憶卡被拔掉時，裡面的檔和它自己都查不到 */
        private fun dirThere(): Boolean =
            resolver.query(dir.uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                .use { c -> AzuDocSwap.rowFrom(c) { it.moveToFirst() } }

        /** [name] 在不在（三種，見 [AzuDocSwap.seenBy]），在的話連網址一起回傳 */
        private fun look(name: String): Pair<AzuDocSwap.Seen, android.net.Uri?> {
            try {
                val pid = parentId
                if (pid != null) {
                    val id = if (pid.endsWith(":")) pid + name else "$pid/$name"
                    val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(dir.uri, id)
                    val seen = AzuDocSwap.seenBy(name, child = { queryName(uri) }, parentThere = { dirThere() }, missing = AzuDocSwap::saysMissing)
                    return seen to uri.takeIf { seen == AzuDocSwap.Seen.YES }
                }
                // 別家提供者：自己列這個資料夾。DocumentFile.findFile 查詢失敗時會當成空資料夾（回傳找不到），分不出「不在」和「查不到」
                val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(
                    dir.uri, android.provider.DocumentsContract.getDocumentId(dir.uri),
                )
                val c = resolver.query(
                    children,
                    arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID, android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null,
                ) ?: return AzuDocSwap.Seen.UNKNOWN to null
                return c.use {
                    // 還在載入的清單不完整：沒看到不等於不在
                    val loading = it.extras?.getBoolean(android.provider.DocumentsContract.EXTRA_LOADING, false) == true
                    var hit: android.net.Uri? = null
                    while (hit == null && it.moveToNext()) {
                        if (it.getString(1) == name) hit = android.provider.DocumentsContract.buildDocumentUriUsingTree(dir.uri, it.getString(0))
                    }
                    when {
                        hit != null -> AzuDocSwap.Seen.YES to hit
                        loading -> AzuDocSwap.Seen.UNKNOWN to null
                        else -> AzuDocSwap.Seen.NO to null
                    }
                }
            } catch (_: Exception) {
                return AzuDocSwap.Seen.UNKNOWN to null
            }
        }

        private fun find(name: String): android.net.Uri? = look(name).second

        /** 建好、改好名之後核對用：查不到、出錯都回傳 null（名字對不上就當成沒做成） */
        private fun nameOf(uri: android.net.Uri): String? = try {
            queryName(uri)
        } catch (_: Exception) {
            null
        }

        override fun seen(name: String): AzuDocSwap.Seen = look(name).first

        override fun exists(name: String) = seen(name) == AzuDocSwap.Seen.YES

        override fun create(name: String): OutputStream? {
            // 這個名字確定沒有檔才建（查不出來的不建：提供者遇到同名會自己改名字）
            if (seen(name) != AzuDocSwap.Seen.NO) return null
            val uri = android.provider.DocumentsContract.createDocument(resolver, dir.uri, "application/octet-stream", name) ?: return null
            // 有些系統會幫檔名加副檔名或 (1)：名字不對就不用，刪掉
            val created = nameOf(uri)
            if (created != name) {
                try {
                    android.provider.DocumentsContract.deleteDocument(resolver, uri)
                } catch (_: Exception) {
                }
                return null
            }
            return resolver.openOutputStream(uri, "w")
        }

        override fun open(name: String) = find(name)?.let { resolver.openInputStream(it) }

        override fun rename(from: String, to: String): Boolean {
            val uri = find(from) ?: return false
            // 目的名字確定沒有檔才改（查不出來的不改：有的提供者改名會直接蓋掉同名的檔）
            if (seen(to) != AzuDocSwap.Seen.NO) return false
            val renamed = try {
                android.provider.DocumentsContract.renameDocument(resolver, uri, to)
            } catch (_: Exception) {
                null
            } ?: return false
            val got = nameOf(renamed)
            if (got == to) return true
            // 提供者自己改了名字（加 (1)、改副檔名）：改回原本的名字，當作失敗（不要讓檔案留在奇怪的名字底下）
            if (got != null && got != from) {
                try {
                    android.provider.DocumentsContract.renameDocument(resolver, renamed, from)
                } catch (_: Exception) {
                }
            }
            return false
        }

        override fun delete(name: String): Boolean {
            val uri = find(name) ?: return false
            return android.provider.DocumentsContract.deleteDocument(resolver, uri)
        }

        companion object {
            fun of(context: android.content.Context, dirPath: String): SafDocs? = try {
                context.getDocumentFile(dirPath)?.takeIf { it.isDirectory }?.let { SafDocs(context, it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** 把 [source] 的內容整份複製到 [target]（先寫好再比大小） */
    private fun copyInto(source: File, target: File): Boolean = try {
        FileOutputStream(target).use { o ->
            source.inputStream().use { it.copyTo(o) }
            o.flush()
            try { o.fd.sync() } catch (_: Exception) {}
        }
        target.length() == source.length()
    } catch (_: Exception) {
        false
    }

    /** 檔案解得出寬高（不是空檔、不是寫一半的壞檔） */
    fun decodes(file: File): Boolean = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        opts.outWidth > 0 && opts.outHeight > 0
    } catch (_: Exception) {
        false
    }

    private fun isPng(h: ByteArray) = h.size >= 8 && h[0] == 0x89.toByte() && h[1] == 'P'.code.toByte() &&
        h[2] == 'N'.code.toByte() && h[3] == 'G'.code.toByte()

    private fun isWebp(h: ByteArray) = h.size >= 16 && String(h, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
        String(h, 8, 4, Charsets.ISO_8859_1) == "WEBP"

    private fun readIntBE(b: ByteArray, p: Int): Int =
        ((b[p].toInt() and 0xff) shl 24) or ((b[p + 1].toInt() and 0xff) shl 16) or
            ((b[p + 2].toInt() and 0xff) shl 8) or (b[p + 3].toInt() and 0xff)

    private fun readIntLE(b: ByteArray, p: Int): Int {
        if (p + 4 > b.size) return -1
        return (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8) or
            ((b[p + 2].toInt() and 0xff) shl 16) or ((b[p + 3].toInt() and 0xff) shl 24)
    }
}
