package org.fossify.gallery.azu

import android.content.Context
import android.net.Uri
import org.fossify.commons.extensions.getDoesFilePathExist
import org.fossify.commons.extensions.getFileInputStreamSync
import org.fossify.commons.extensions.getFileOutputStreamSync
import org.fossify.commons.extensions.getFileUrisFromFileDirItems
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.getRealPathFromURI
import org.fossify.commons.extensions.isRestrictedWithSAFSdk30
import org.fossify.commons.extensions.tryFastDocumentDelete
import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTransfer
import org.fossify.commons.models.FileDirItem
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * 直接寫打開目標（打開就清空）：Android 11 以上 Download 根目錄這類 App 只能用媒體庫網址寫的，先用網址開；
 * 其他照 App 一般的寫法（記憶卡、資料夾授權都能開）。打不開回傳 null（目標沒動）。
 */
fun Context.azuOpenTargetSync(path: String): OutputStream? {
    if (isRestrictedWithSAFSdk30(path)) {
        try {
            val uri = getFileUrisFromFileDirItems(listOf(FileDirItem(path, path.getFilenameFromPath()))).firstOrNull()
            if (uri != null) contentResolver.openOutputStream(uri, "wt")?.let { return it }
        } catch (ignored: Exception) {
        }
    }
    return getFileOutputStreamSync(path, path.getMimeType())
}

/** 直接寫原本沒有的檔、寫到一半失敗：刪掉這次寫的半份（呼叫的地方先證明過那是這次寫的） */
fun Context.azuDeletePartialTarget(path: String) {
    try {
        val f = File(path)
        if (f.exists() && !f.delete() && f.exists()) tryFastDocumentDelete(path, false)
    } catch (ignored: Exception) {
    }
}

/** 檔案路徑的直接寫目標（在不在、打開、讀回都用 App 的讀寫函式；在寫入鎖裡才叫） */
fun Context.azuDirectTarget(path: String, expect: org.fossify.commons.helpers.AzuHash.Copied? = null): AzuSafeWrite.DirectTarget = AzuSafeWrite.fileTarget(
    path,
    exists = { getDoesFilePathExist(path) },
    open = { azuOpenTargetSync(path) },
    read = { getFileInputStreamSync(path) },
    discard = { azuDeletePartialTarget(path) },
    // azu27 第七輪（Codex 第 14 項）：寫入前媒體庫的拍攝時間記進紀錄，被砍掉、救回之後拿來核對
    takenOf = { AzuDirectJournal.takenCode(AzuTakenKeep.before(this, path)) },
    // azu27 第七輪（Codex 第 11 項）：要蓋掉的應該是哪一份（復原原圖：證明過的那一份），不是就不寫
    expect = expect,
)

/**
 * azu27 第六輪（原則 4；Codex 第 7、20 項，Claude 建議 1）：開 App 時處理上次「直接寫到一半」留下的紀錄（[AzuDirectJournal]）。
 *
 * 只處理別的行程留下的（這個行程自己正在寫的不碰），每一筆在那張照片的寫入鎖裡看目標現在是哪一份。
 *
 * azu27 第七輪（原則 4「救回絕不覆蓋別人的修改」；Codex 第 6、7、8、9、14、24、26、30 項，Claude 建議 2、小問題 1～4）：
 * - 跟這次要寫的新內容一模一樣：寫完了，只差收尾（修改時間改成該有的）。
 * - 跟寫入前一模一樣：根本沒動到（或已經放回），修改時間放回寫入前的。
 * - **證明得了**目標還停在那次寫到一半的樣子，才用寫入前的版本寫回去。三樣都要成立：
 *   1. 內容：是空的，或是那次要寫的新內容的開頭一段（放回到一半被砍掉的：寫入前版本的開頭一段也算）；
 *   2. 時間：目標檔的修改時間落在那次寫入還在寫的那段時間裡（紀錄檔的心跳，見 [inWriteWindow]）——之後又被動過就不算；
 *   3. 沒有人正在寫：讀內容前後修改時間一樣，真的打開之前再看一次還是一樣。
 *   原本只看第 1 樣，別的 App 之後改過、剛好清空或截短的檔也會被蓋回舊內容。
 * - 證明不了、讀不到、放不回去：目標不動，寫入前的版本匯出到看得到的資料夾（帶原本的修改時間），這次編輯的結果也存一份。
 *   匯出確認過才清掉 App 裡那份；匯不出去就留著紀錄，下次開 App 再試（寧可多一份）。
 * - 寫入前的版本跟當初記下的對不上：絕不拿來放回、也絕不因此刪掉（原本會刪）；照現況匯出（檔名標明），確認過才收掉。
 * - 修改時間改不上去：留一筆「只差修改時間」的紀錄，下次開 App 再試，不算完整救回（原本不看結果、直接清掉紀錄）。
 * - 讀檔一律一塊一塊算雜湊、比開頭，整張不進記憶體。
 *
 * 救援資料夾裡沒有紀錄指著的檔（上一版留下的 before-／after-）：匯出後才刪。
 *
 * azu27 第八輪：
 * - Claude 小 2：救回的期間拿著每一張的操作鎖（[AzuPhotoOp]）。原本只拿寫入鎖——救回還在處理前面那幾筆的時候，
 *   使用者先對後面某一張按了編輯、縮小，原圖備份就會備到「寫到一半的那一份」，之後復原原圖拿到的是壞的。
 * - Codex 第 19 項：寫入前的版本處理好了、這次編輯的結果卻匯不出去：紀錄改記成「只差這一份」留著（[AzuDirectJournal.EDITED]），
 *   下次開 App 只補它，檔名、修改時間、拍攝時間都還在。原本直接拿掉紀錄。
 *
 * azu27 第九輪（Codex 抽查第 2、3、5 項）：
 * - App 裡留的那一份檔分成四種狀態（[stateOf]）：對得上、內容不同、確定沒有、現在讀不到。原本「內容不同」和「讀不到」混在一起，
 *   一時打不開的也被當成壞掉的刪掉。現在讀不到的留著下次再試；內容不同的不刪，照現況另存出去（檔名標明）、確認過才收掉。
 * - 改記成「只差這一份」確定寫進去了，才收掉寫入前那一份；記不下來就什麼都不收，下次開 App 照舊紀錄再做一次。
 * - 另存出去的「這次編輯的結果」帶它自己該有的拍攝時間（[AzuDirectJournal.Entry.takenForEdited]），不是被蓋掉那一張的。
 *
 * azu27 第十輪（Codex 抽查 A1）：救回之後對媒體庫的收尾，拍攝時間照「現在留在目標位置的是哪一份」選（[Settled]）。
 * 原本每一筆都拿紀錄裡被蓋掉那一張寫入前的值：把甲另存、蓋過乙，內容寫完才被關掉的，重開確認內容是甲，對媒體庫用的卻是乙的拍攝時間。
 * 而且只收「真的改到」的那幾筆：修改時間本來就對、或改不上去的，拍攝時間完全沒處理。
 */
object AzuDirectRecover {
    /** 救援資料夾裡沒有紀錄指著的檔，放多久才當成上一版留下的 */
    const val ORPHAN_AGE_MS = 10 * 60 * 1000L

    /** 比修改時間的寬限：檔案系統的時間精度（FAT 是 2 秒）加上排程誤差 */
    const val TIME_SLACK_MS = 3000L

    /** 「只差修改時間」的紀錄最多留多久（目標一直讀不到、一直改不上去） */
    const val TIME_ONLY_KEEP_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * 「只差修改時間」的紀錄，開 App 時最多試幾次（azu27 第八輪）：每試一次要把那張照片整份讀一次核對內容（Codex 第 15 項），
     * 試了這麼多次都改不上去的多半是這個位置不讓改（記憶卡），再試也一樣——不再每次開 App 都整份讀。
     * 紀錄照樣留到過期：下次寫這一張之前還會再試一次（[AzuSafeWrite] 的 settlePendingTime）
     */
    const val TIME_ONLY_START_TRIES = 5

    /** 讀寫目標用的（單元測試換成假的） */
    class Io(
        val read: (AzuDirectJournal.Entry) -> InputStream?,
        val open: (AzuDirectJournal.Entry) -> OutputStream?,
        val discard: (AzuDirectJournal.Entry) -> Unit,
        val timeOf: (AzuDirectJournal.Entry) -> Long,
        val setTime: (AzuDirectJournal.Entry, Long) -> Boolean,
        /** 把 App 裡的檔匯出到看得到的資料夾：確定公開了、讀回雜湊相同才回傳結果；失敗回傳 null（見 [AzuRescueCopy.run]） */
        val export: (AzuRescueCopy.Request) -> AzuRescueCopy.Result?,
        /** 目標現在在不在：true 在、false 確定不在、null 看不出來（「只差修改時間」的紀錄用） */
        val exists: (AzuDirectJournal.Entry) -> Boolean? = { null },
        /** 目標現在的大小（不用讀內容就拿得到的；拿不到是 -1） */
        val sizeOf: (AzuDirectJournal.Entry) -> Long = { -1L },
        /** 這筆紀錄最後一次心跳（[AzuDirectJournal.beatOf]） */
        val beatOf: (AzuDirectJournal.Entry) -> Long = { AzuDirectJournal.beatOf(it.op) },
        /** 打開 App 裡留的那一份檔（寫入前的版本、這次要寫的內容）來讀；打不開回傳 null 或丟例外（[stateOf] 當成現在讀不到） */
        val openKept: (File) -> InputStream? = { it.inputStream() },
        /**
         * 這些目標在媒體庫現在的樣子（azu27 第十一輪，Codex 抽查 (i)；鍵是 [AzuDirectJournal.Entry.op]）。一次查完（一批一個查詢，
         * 不是每一筆查一次）。沒有那一筆、查不到、這個 Android 版本 App 不能改媒體庫（11 以上）的都不在回傳的表裡——不在表裡的不動
         */
        val mediaOf: (List<AzuDirectJournal.Entry>) -> Map<String, AzuMediaRow.Now> = { emptyMap() },
        /** 把媒體庫那一筆補回去：修改時間補成第二個參數（毫秒）、拍攝時間補成第三個（null＝不動），補完讀回確認（[AzuMediaRow.fix]） */
        val fixMedia: (AzuDirectJournal.Entry, Long, AzuTakenKeep.Taken?) -> AzuMediaRow.Fix = { _, _, _ -> AzuMediaRow.Fix.NOT_NEEDED },
    )

    class Done(
        /** 寫完了、這次只補收尾的 */
        val finished: Int = 0,
        /** 停在半張、這次放回寫入前版本的（內容和修改時間都放回了） */
        val restored: Int = 0,
        /** 看不出來或放不回去、寫入前版本匯出的 */
        val exported: Int = 0,
        /** 匯不出去、紀錄留著下次再試的 */
        val waiting: Int = 0,
        /** 匯出到哪裡（給提示用） */
        val exportedTo: String? = null,
        /**
         * 這次救回動過目標的（寫回內容、改修改時間、刪掉沒寫完的新檔）。媒體庫要跟放回去的檔一致、
         * 拍攝時間要跟寫入前記的一樣，見 [run]
         */
        val touched: List<AzuDirectJournal.Entry> = emptyList(),
        /** [touched] 裡每一筆（用 op 查）現在該有的修改時間 */
        val times: Map<String, Long> = emptyMap(),
        /** 內容放回了、修改時間放不回去的（不算完整救回，紀錄留著下次再試） */
        val restoredNoTime: Int = 0,
        /** 修改時間還沒補上、紀錄留著的（全部） */
        val timePending: Int = 0,
        /** 其中這次救回才發現補不上的（要告訴使用者；之前就留著、這次重試還是不行的不再說） */
        val timeToTell: Int = 0,
        /** 之前沒補上、這次補上了的 */
        val timeFixed: Int = 0,
        /** 寫入前的版本跟當初記下的對不上、照現況匯出的 */
        val damaged: Int = 0,
        /** 寫入前的版本找不到了、沒辦法放回也沒得匯出的檔名 */
        val lost: List<String> = emptyList(),
        /** 這次編輯的結果也匯出了幾份 */
        val edited: Int = 0,
        /** 匯出了、但那一份的修改時間沒設成原本的 */
        val exportTimeLost: Int = 0,
        /** 匯出了、但那一份在媒體庫的拍攝時間跟寫入前記的不一樣（Android 11 以上 App 不能改） */
        val exportTakenDiffers: Int = 0,
        /** 這次編輯的結果匯不出去、或現在讀不到，紀錄留著下次再補的 */
        val editedWaiting: Int = 0,
        /** 這次編輯的結果跟當初記下的對不上、照現況匯出的份數（azu27 第九輪，Codex 抽查第 2 項：原本直接刪掉） */
        val editedDamaged: Int = 0,
        /** 媒體庫那一筆被系統重新掃描過、這次補回去了的（azu27 第十一輪，Codex 抽查 (i)；見 restoreMedia） */
        val mediaFixed: Int = 0,
        /** 其中修改時間補回去了、但拍攝時間當初沒記到，App 保證不了的檔名（每一筆只說一次） */
        val mediaUnsure: List<String> = emptyList(),
        /** 媒體庫那一筆被系統重新掃描過、這次沒補成的檔名（每一筆只說一次） */
        val mediaFailed: List<String> = emptyList(),
    )

    /** 救回結果裡要告訴使用者的事（[AzuTempFiles] 換成文字） */
    enum class Tell {
        RESTORED, RESTORED_NO_TIME, EXPORTED, EDITED, DAMAGED, EDITED_DAMAGED, LOST, WAITING, EDITED_WAITING, TIME, EXPORT_TIME, EXPORT_TAKEN,
        MEDIA_UNSURE, MEDIA_FAILED,
    }

    class Line(val tell: Tell, val count: Int)

    /**
     * 這次救回要告訴使用者的每一項（Codex 第 30 項：原本只說放回幾張、匯出幾張；匯不出去還在等的、對不上的、找不到的都沒說）。
     * 只補了收尾的（[Done.finished]）、之前就留著這次還是補不上修改時間的不用再說
     */
    fun tell(done: Done): List<Line> {
        val out = ArrayList<Line>()
        fun add(tell: Tell, count: Int) {
            if (count > 0) out.add(Line(tell, count))
        }
        add(Tell.RESTORED, done.restored)
        add(Tell.RESTORED_NO_TIME, done.restoredNoTime)
        add(Tell.EXPORTED, done.exported)
        add(Tell.EDITED, done.edited)
        add(Tell.DAMAGED, done.damaged)
        add(Tell.EDITED_DAMAGED, done.editedDamaged)
        add(Tell.LOST, done.lost.size)
        add(Tell.WAITING, done.waiting)
        add(Tell.EDITED_WAITING, done.editedWaiting)
        // 內容放回了、時間放不回去的已經在上面說了
        add(Tell.TIME, done.timeToTell - done.restoredNoTime)
        add(Tell.EXPORT_TIME, done.exportTimeLost)
        add(Tell.EXPORT_TAKEN, done.exportTakenDiffers)
        // azu27 第十一輪（Codex 抽查 (i)）：媒體庫被系統重掃改掉、App 保證不了或補不回去的要明講
        add(Tell.MEDIA_UNSURE, done.mediaUnsure.size)
        add(Tell.MEDIA_FAILED, done.mediaFailed.size)
        return out
    }

    private class Tally {
        var finished = 0
        var restored = 0
        var exported = 0
        var waiting = 0
        var exportedTo: String? = null
        var restoredNoTime = 0
        var timePending = 0
        var timeToTell = 0
        var timeFixed = 0
        var damaged = 0
        val lost = ArrayList<String>()
        var edited = 0
        var exportTimeLost = 0
        var exportTakenDiffers = 0
        var editedWaiting = 0
        var editedDamaged = 0
        var mediaFixed = 0
        val mediaUnsure = ArrayList<String>()
        val mediaFailed = ArrayList<String>()
        val times = HashMap<String, Long>()

        /** 這次確認過「現在留在目標位置的是哪一份」的（操作編號 → 收尾要用的那一筆，見 [Settled]） */
        val settled = HashMap<String, Settled>()

        fun exportedOne(r: AzuRescueCopy.Result) {
            if (exportedTo == null) exportedTo = r.to
            if (!r.timeKept) exportTimeLost++
            if (!r.takenKept) exportTakenDiffers++
        }
    }

    /** 開 App 時（背景執行緒）：照紀錄救回別的行程留下、直接寫到一半的照片 */
    fun run(context: Context): Done {
        val app = context.applicationContext
        fun uri(e: AzuDirectJournal.Entry) = Uri.parse(e.target)
        fun pathOf(e: AzuDirectJournal.Entry): String? = if (!e.isUri) {
            e.target
        } else {
            try {
                app.getRealPathFromURI(uri(e))
            } catch (ignored: Exception) {
                null
            }
        }
        val io = Io(
            read = { e -> if (e.isUri) app.contentResolver.openInputStream(uri(e)) else app.getFileInputStreamSync(e.target) },
            open = { e -> if (e.isUri) app.contentResolver.openOutputStream(uri(e), "wt") else app.azuOpenTargetSync(e.target) },
            discard = { e -> if (!e.isUri) app.azuDeletePartialTarget(e.target) },
            timeOf = { e -> if (e.isUri) AzuKeepDates.sourceTime(app, uri(e)) else File(e.target).lastModified() },
            setTime = { e, t ->
                if (e.isUri) {
                    AzuKeepDates.restoreContentUri(app, uri(e), t)
                    AzuMediaDates.sameTime(AzuKeepDates.sourceTime(app, uri(e)), t)
                } else {
                    AzuSafeWrite.setTimeChecked(File(e.target), t)
                }
            },
            export = { r -> AzuRescueExport.export(app, r) },
            exists = { e ->
                if (e.isUri) {
                    null
                } else if (app.getDoesFilePathExist(e.target)) {
                    true
                } else if (app.getDoesFilePathExist(e.target.getParentPath())) {
                    false // 資料夾在、檔不在：確定不在了
                } else {
                    null // 連資料夾都看不到（記憶卡沒插？）：看不出來
                }
            },
            sizeOf = { e -> if (e.isUri) -1L else File(e.target).let { f -> if (f.isFile) f.length() else -1L } },
            // azu27 第十一輪（Codex 抽查 (i)）：只在 App 可以改媒體庫的版本（Android 8～10）看、補。
            // 11 以上媒體庫的修改時間、拍攝時間一律跟著檔案走，App 也不准寫，沒有東西可以補
            mediaOf = { list ->
                if (!AzuTakenKeep.mayWriteTaken()) {
                    emptyMap()
                } else {
                    val rows = AzuMediaRow.query(app, list.filter { !it.isUri }.map { it.target })
                    list.mapNotNull { e -> rows[e.target]?.let { e.op to it } }.toMap()
                }
            },
            fixMedia = { e, want, taken ->
                if (e.isUri || !AzuTakenKeep.mayWriteTaken()) AzuMediaRow.Fix.NOT_NEEDED else AzuMediaRow.fix(app, e.target, want, taken)
            },
        )
        val done = recover(
            AzuDirectJournal.all(), AzuSafeWrite.processToken, File(app.filesDir, AzuSafeWrite.RESCUE_DIR), io, System.currentTimeMillis(),
            inLock = { e, block -> AzuSafeWrite.withDirectLock(AzuSafeWrite.directKey(pathOf(e), e.target), block) },
            // 操作鎖的鍵跟編輯、縮小、復原原圖用的一樣：對得回實際路徑就用路徑，對不回來用網址（見 EditActivity.saveBitmapToContentUri）
            opKeyOf = { e -> pathOf(e) ?: e.target },
            // azu27 第八輪（Codex 第 16 項）：媒體庫的收尾也在操作鎖裡做（原本整批救回完、鎖都放掉了才做：
            // 這時候前面救回的那幾張可能已經被使用者重新編輯、改名，舊的拍攝時間、修改時間就會寫到新的那一份上）
            settle = { settled, times -> settleMediaStore(app, settled, times, ::pathOf) },
        )
        return done
    }

    /**
     * 救回之後要拿去對媒體庫的一筆（azu27 第十輪，Codex 抽查 A1）。
     * [taken]：媒體庫的拍攝時間該照哪個值（紀錄裡的寫法，[AzuDirectJournal.takenCode]），照「現在留在目標位置的是哪一份」選——
     * - 這次寫進去的新內容（[fresh]）：這份內容自己該有的（[AzuDirectJournal.Entry.takenForEdited]；另存蓋到別張上時是來源那張的）；
     * - 寫入前的版本（根本沒動到、放回去了）：被蓋掉那一張寫入前的（[AzuDirectJournal.Entry.taken]）；
     * - 只動過、沒確認內容是哪一份的（刪掉寫到一半的新檔、打開了卻沒放回成、補上修改時間的舊紀錄）：[AzuDirectJournal.NO_TAKEN]，不拿任何值去對。
     */
    class Settled(val entry: AzuDirectJournal.Entry, val taken: String, val fresh: Boolean)

    /**
     * 一筆收尾要對媒體庫做什麼（不碰 Android，單元測試直接跑）。
     * [keep]：掃描前登記的值（掃描後由 AzuTakenKeep 放回），null＝不登記；[scan]：要不要請系統重新掃描；
     * [check]：最後要對的值（跟媒體庫不一樣、又改不回去就告訴使用者），null＝不對
     */
    internal class Plan(val keep: AzuTakenKeep.Taken?, val scan: Boolean, val check: AzuTakenKeep.Taken?)

    /**
     * [mayWrite]＝Android 8～10（App 可以改媒體庫的拍攝時間，[AzuTakenKeep.mayWriteTaken]）。
     * - Android 11 以上：一律重新掃描（被砍掉那一刻系統已經照寫到一半的檔掃過，之後改回修改時間不會自己重掃），修改時間、大小才會跟檔案一致。
     *   拍攝時間 App 不能寫：知道的值登記、掃完只比對，不一樣就告訴使用者（第七輪 Codex 第 14 項）。
     * - Android 8～10、留著的是寫入前的版本：不重新掃描（直接寫檔不會觸發系統掃描，媒體庫還是寫入前的；重掃反而可能蓋掉使用者手動修過的拍攝日期）。
     *   拿寫入前記下的值對一次，不一樣就放回原值（只寫「保住原值」）。
     * - Android 8～10、留著的是這次寫進去的新內容（azu27 第十輪）：媒體庫那一筆還是被蓋掉那一張的資料（拍攝時間、大小、修改時間），
     *   比照正常存檔的收尾——登記這份內容該有的拍攝時間、請系統重新掃描、掃完放回。
     *   紀錄裡記的是「不知道」（查詢失敗、沒有那一筆、0）：照樣重掃，登記成「沒有這一筆」——掃描後不寫任何值，
     *   也不讓掃描前那一筆（可能是被蓋掉那一張的）被當成原本的值放回去。
     *   紀錄裡根本沒記（[AzuDirectJournal.NO_TAKEN]，第六輪以前的舊紀錄）：照舊不重掃、不寫。
     */
    internal fun planFor(s: Settled, mayWrite: Boolean): Plan {
        val taken = AzuDirectJournal.takenOf(s.taken)
        val known = taken?.takeIf { it is AzuTakenKeep.Taken.Value || it is AzuTakenKeep.Taken.Null }
        return when {
            !mayWrite -> Plan(keep = known, scan = true, check = known)
            !s.fresh -> Plan(keep = null, scan = false, check = known)
            taken == null -> Plan(keep = null, scan = false, check = null)
            else -> Plan(keep = known ?: AzuTakenKeep.Taken.Absent, scan = true, check = known)
        }
    }

    /**
     * 同一個路徑有兩筆收尾時留哪一筆（照理不會有；紀錄檔列出來的順序不固定）：確認過內容的優先，其餘照原本的順序。
     * 回傳每個路徑一筆
     */
    internal fun <T> onePerPath(items: List<T>, pathOf: (T) -> String, confirmed: (T) -> Boolean): List<T> =
        items.sortedByDescending { confirmed(it) }.distinctBy { pathOf(it) }

    /**
     * 救回確認過、動過的目標，媒體庫要跟著對（每一筆要做什麼見 [planFor]）。
     * azu27 第十輪（Codex 抽查 A1）：拿來對的拍攝時間照 [Settled.taken]（現在留著的是哪一份），不是一律用被蓋掉那一張寫入前的值
     */
    private fun settleMediaStore(app: Context, settled: List<Settled>, times: Map<String, Long>, pathOf: (AzuDirectJournal.Entry) -> String?) {
        val mayWrite = AzuTakenKeep.mayWriteTaken()
        settleItems(
            app,
            settled.mapNotNull { s ->
                pathOf(s.entry)?.let {
                    Item(
                        it, times[s.entry.op] ?: 0L, planFor(s, mayWrite), seenOf(File(it)), s.taken != AzuDirectJournal.NO_TAKEN,
                        AzuSafeWrite.writeGen(it), AzuTakenKeep.fileId(it),
                    )
                }
            },
        )
    }

    /**
     * 一個路徑的媒體庫收尾（[settleItems]）。[time]：媒體庫的修改時間該是多少（0＝不補）；[plan]：拍攝時間怎麼對；
     * [seen]：救回剛做完的那一刻檔案的樣子（掃描是之後才回來的，那時候要對一下還是不是這一份）；
     * [confirmed]：確認過留著的是哪一份內容（同一個路徑有兩筆時留這種的）；
     * [gen]、[id]（azu27 第十一輪，Codex 抽查 A-4）：救回剛做完、這張照片的操作鎖還拿著的那一刻，App 寫過這個路徑幾次
     * （AzuSafeWrite.writeGen）、檔案的身分（拿不到是 null）。沒有預設值：建這一筆的地方都要在鎖裡量好交進來
     */
    internal class Item(
        val path: String, val time: Long, val plan: Plan, val seen: Seen, val confirmed: Boolean,
        val gen: Long, val id: AzuTakenKeep.FileId?,
    )

    /**
     * [item] 的路徑現在還是救回當下那一份嗎（azu27 第十一輪，Codex 抽查 A-4）。登記的拍攝時間每次要用之前、
     * 掃描完要動媒體庫之前都問這個：
     * - 檔案的樣子（修改時間、大小）沒變，而且還在（[unchanged]，第八輪就有的）；
     * - App 這段時間沒有再寫過它（[Item.gen]）——存回一樣大小、時間又改回去的也算變了；
     * - 檔案身分沒換（同一個路徑刪掉再放、換上別張）。救回當下拿不到身分的不比這一項；當下拿得到、現在拿不到算換了。
     */
    internal fun stillRecovered(item: Item, seenNow: Seen, genNow: Long, idNow: AzuTakenKeep.FileId?): Boolean {
        if (!sameSeen(item.seen, seenNow)) return false
        if (item.gen != genNow) return false
        return item.id == null || item.id == idNow
    }

    /**
     * 重新掃描之前登記每一筆該放回的拍攝時間（azu27 第十一輪，Codex 抽查 A-4）。
     * 綁的是救回當下、操作鎖裡看到的那一份：身分用 [Item.id]（不是登記這一刻才去看的），外加一個每次要用之前都再問一次的條件
     * [stillOf]（[stillRecovered]）。原本登記時才去看檔案身分、也沒有條件：救回之後到登記之前這個路徑又被存進別張的話，
     * 舊的拍攝時間就綁到新的那一份上，掃描完被寫進它的媒體庫紀錄
     */
    internal fun registerForScan(scans: List<Item>, stillOf: (Item) -> (() -> Boolean)) {
        scans.forEach { item -> item.plan.keep?.let { AzuTakenKeep.keepCommitted(item.path, it, id = item.id, still = stillOf(item)) } }
    }

    /**
     * 記憶卡交換救回之後（AzuSafeWrite.recoverSaf）一個路徑要對媒體庫做什麼（azu27 第十輪，Codex 抽查 A4、(b)）。
     * 檔案是改名換上、換回去的，媒體庫那一筆不一定還在、還對得上（中間被系統重新掃描過就不對了）：一律重新掃描。
     * [code]：紀錄裡記的拍攝時間——留著新內容（[fresh]）的是新內容該有的，放回原檔的是原檔的；
     * null＝舊紀錄沒記、認不出留著的是哪一份：照舊只重新掃描，不登記、不比（不強制寫入任何值）。
     * - 記的是知道的值（有值、原本就是空的）：掃描前登記、掃完放回（Android 11 以上 App 不能寫，只比對）。
     * - 記的是「不知道」（查詢失敗、沒有那一筆、0）、留著的是新內容、Android 8～10：登記成「沒有這一筆」——掃描後不寫任何值，
     *   也不讓掃描前那一筆（可能是被換掉那一張的）被當成原本的值放回去。放回原檔的不用：掃描前那一筆就是它自己的。
     */
    internal fun planForSwap(code: String?, fresh: Boolean, mayWrite: Boolean): Plan {
        val taken = code?.let { AzuDirectJournal.takenOf(it) } ?: return Plan(keep = null, scan = true, check = null)
        val known = taken.takeIf { it is AzuTakenKeep.Taken.Value || it is AzuTakenKeep.Taken.Null }
        return Plan(keep = known ?: AzuTakenKeep.Taken.Absent.takeIf { fresh && mayWrite }, scan = true, check = known)
    }

    /**
     * 把每一筆照它的 [Plan] 對媒體庫做完（直接寫的救回、記憶卡交換的救回共用）。同一個路徑只做一筆（[onePerPath]）
     */
    internal fun settleItems(app: Context, all: List<Item>) {
        val items = onePerPath(
            all,
            pathOf = { it.path }, confirmed = { it.confirmed },
        )
        if (items.isEmpty()) return
        fun tell(count: Int) {
            if (count > 0) AzuNotice.postImportant(app.getString(org.fossify.gallery.R.string.azu_direct_recovered_taken, count))
        }
        try {
            // azu27 第十一輪（Codex 抽查 A-4）：這個路徑現在還是救回當下那一份嗎。登記的值每次要用之前、掃描完要動媒體庫之前都問
            val still: (Item) -> Boolean = {
                stillRecovered(it, seenOf(File(it.path)), AzuSafeWrite.writeGen(it.path), AzuTakenKeep.fileId(it.path))
            }
            // 不重新掃描的：拿記下的值對一次，不一樣就放回
            var differs = 0
            for (item in items) {
                if (item.plan.scan) continue
                val taken = item.plan.check ?: continue
                try {
                    val action = AzuTakenKeep.decide(taken, AzuTakenKeep.stored(app, item.path))
                    if (action !is AzuTakenKeep.Action.None &&
                        !AzuTakenKeep.write(app, item.path, action, expectId = item.id, still = { still(item) })
                    ) differs++
                } catch (ignored: Exception) {
                }
            }
            val scans = items.filter { it.plan.scan }
            if (scans.isEmpty()) {
                tell(differs)
                return
            }
            registerForScan(scans) { item -> { still(item) } }
            val byPath = scans.associateBy { it.path }
            val late = java.util.concurrent.atomic.AtomicInteger(differs)
            val left = java.util.concurrent.atomic.AtomicInteger(scans.size)
            AzuTakenKeep.scanFiles(app, scans.map { it.path }) { path ->
                try {
                    // 掃描完才回來（這時候操作鎖已經放掉了）：檔案已經不是救回當下那一份（使用者又編輯過、換過）就不碰它的媒體庫紀錄，
                    // 也不拿舊的拍攝時間去比（azu27 第八輪，Codex 第 16 項：原本會把救回那一份該有的修改時間寫到新的那一份上）。
                    // azu27 第十一輪（A-4）：除了檔案的樣子，App 有沒有再寫過、檔案身分也一起看（[stillRecovered]）
                    val item = byPath[path]?.takeIf(still)
                    if (item != null) {
                        // 檔案時間改不回去的（掃描會拿現在的時間登記），把媒體庫的修改時間改回該有的
                        AzuKeepDates.afterRescan(app, path, item.time)
                        val taken = item.plan.check
                        if (taken != null && !AzuTakenKeep.settled(app, path, taken)) late.incrementAndGet()
                    }
                } finally {
                    if (left.decrementAndGet() == 0) tell(late.get())
                }
            }
        } catch (ignored: Exception) {
        }
    }

    fun recover(
        entries: List<AzuDirectJournal.Entry>,
        token: String,
        rescueDir: File,
        io: Io,
        now: Long = System.currentTimeMillis(),
        inLock: (AzuDirectJournal.Entry, () -> Unit) -> Unit = { _, block -> block() },
        opKeyOf: (AzuDirectJournal.Entry) -> String = { it.target },
        /**
         * 每一筆都處理完、操作鎖還拿著的時候叫（azu27 第八輪，Codex 第 16 項）：拿去對媒體庫的每一筆（[Settled]）和它們現在該有的修改時間。
         * azu27 第十輪（Codex 抽查 A1）：除了真的動過的目標，確認過內容是哪一份的也在裡面（修改時間不用補、補不上去的也要對拍攝時間）；
         * 試了、沒動到也沒確認內容的照舊不在
         */
        settle: (settled: List<Settled>, times: Map<String, Long>) -> Unit = { _, _ -> },
    ): Done {
        val tally = Tally()
        val touched = LinkedHashMap<String, AzuDirectJournal.Entry>()
        val tracked = Io(
            read = io.read,
            // azu27 第八輪（Codex 第 16 項）：真的動到目標的才記——打開成功（內容已經被清掉）、刪掉了、修改時間改成了。
            // 原本一試就記：打不開、改不上去的那幾張也會進到媒體庫的收尾，被當成「救回動過的」
            open = { e -> io.open(e)?.also { touched[e.op] = e } },
            discard = { e ->
                io.discard(e)
                touched[e.op] = e
            },
            timeOf = io.timeOf,
            setTime = { e, t -> io.setTime(e, t).also { if (it) touched[e.op] = e } },
            export = io.export,
            exists = io.exists,
            sizeOf = io.sizeOf,
            beatOf = io.beatOf,
            openKept = io.openKept,
            mediaOf = io.mediaOf,
            fixMedia = io.fixMedia,
        )
        // 只處理別的行程留下的（這個行程自己正在寫的不碰）
        val theirs = entries.filter { it.token != token }
        // azu27 第八輪（Claude 小 2）：先把要救回的每一張的操作鎖都拿到手（跟編輯、縮小、復原原圖排同一隊；一次拿多張照固定順序，
        // 不會互相卡死），全部處理完才放。只在輪到那一筆時才拿的話，前面那幾筆還在處理（例如在匯出大檔）的時候，
        // 使用者照樣可以先動到後面那一張「寫到一半的樣子」
        val opKeys = theirs.map { e ->
            try {
                opKeyOf(e)
            } catch (ignored: Exception) {
                e.target
            }
        }
        AzuPhotoOp.run(opKeys) {
            // azu27 第十一輪（Codex 抽查 (i)）：「只差修改時間」的目標在媒體庫現在的樣子，這裡一次查完（不是每一筆查一次）
            val media = try {
                theirs.filter { it.timeOnly && !it.isUri }.takeIf { it.isNotEmpty() }?.let { tracked.mediaOf(it) } ?: emptyMap()
            } catch (ignored: Exception) {
                emptyMap()
            }
            for (e in theirs) {
                try {
                    inLock(e) {
                        when {
                            e.timeOnly -> timeOnly(e, tracked, now, tally, media[e.op])
                            e.phase == AzuDirectJournal.EDITED -> editedOnly(e, rescueDir, tracked, tally)
                            else -> one(e, rescueDir, tracked, tally)
                        }
                    }
                } catch (ignored: Exception) {
                    tally.waiting++
                }
            }
            try {
                settle(toSettle(theirs, tally.settled, touched), HashMap(tally.times))
            } catch (ignored: Exception) {
            }
        }
        // 上一版留下、沒有紀錄指著的救援檔：匯出後才刪（匯不出去就留著）。
        // 剛建的不碰（這個行程正在直接寫的那張，寫入前版本存好了、紀錄還沒寫進去的那一下）
        rescueDir.listFiles()?.forEach { f ->
            if (!f.isFile || now - f.lastModified() <= ORPHAN_AGE_MS) return@forEach
            if (f.name.endsWith(AzuSafeWrite.PART_SUFFIX)) {
                // 存到一半就被砍掉的（還沒改成正式檔名 = 還沒記紀錄、目標還沒被打開）：不是救援檔，清掉
                f.delete()
                return@forEach
            }
            // azu27 第十輪（Codex 抽查 A5）：這裡要分的是「有讀得懂的紀錄會照著處理它」（[AzuDirectJournal.named]）。
            // 原本問 uses()：現在有讀不懂的紀錄時 uses() 一律回答還要用（各處清理暫停），但寫入前的版本正是這時候該另存出去的
            // （另存成功才刪，不會丟）。紀錄沒讀全（列不出來）的時候照舊都不動
            if (!AzuDirectJournal.listed()) return@forEach
            if (AzuDirectJournal.named(f)) return@forEach
            // 檔名是亂碼（看不出原本叫什麼）：用它存下來的時間取名（Claude 小問題 4），修改時間也帶過去
            val r = try {
                io.export(AzuRescueCopy.Request(f, AzuRescueCopy.orphanName(f.name, f.lastModified()), f.lastModified()))
            } catch (ignored: Exception) {
                null
            }
            if (r != null) {
                tally.exportedOne(r)
                tally.exported++
                f.delete()
            } else {
                tally.waiting++
            }
        }
        return Done(
            tally.finished, tally.restored, tally.exported, tally.waiting, tally.exportedTo, touched.values.toList(), tally.times,
            tally.restoredNoTime, tally.timePending, tally.timeToTell, tally.timeFixed, tally.damaged, tally.lost, tally.edited,
            tally.exportTimeLost, tally.exportTakenDiffers, tally.editedWaiting, tally.editedDamaged,
            mediaFixed = tally.mediaFixed, mediaUnsure = ArrayList(tally.mediaUnsure), mediaFailed = ArrayList(tally.mediaFailed),
        )
    }

    /**
     * 這次救回要拿去對媒體庫的清單（照紀錄的順序，一筆紀錄最多一筆）：確認過內容是哪一份的（[confirmed]）照它；
     * 沒確認內容、但真的動過目標的（[touched]）不帶拍攝時間；兩樣都沒有的不在裡面
     */
    internal fun toSettle(
        entries: List<AzuDirectJournal.Entry>,
        confirmed: Map<String, Settled>,
        touched: Map<String, AzuDirectJournal.Entry>,
    ): List<Settled> = entries.mapNotNull { e ->
        confirmed[e.op] ?: touched[e.op]?.let { Settled(it, AzuDirectJournal.NO_TAKEN, fresh = false) }
    }

    /** 檔案某一刻的樣子（修改時間、大小；不在是 -1） */
    internal class Seen(val time: Long, val size: Long)

    internal fun seenOf(f: File): Seen = try {
        Seen(f.lastModified(), if (f.isFile) f.length() else -1L)
    } catch (ignored: Exception) {
        Seen(0L, -1L)
    }

    /** [f] 還是 [seen] 那時候的那一份（修改時間、大小都沒變，而且還在） */
    internal fun unchanged(seen: Seen, f: File): Boolean = sameSeen(seen, seenOf(f))

    /** [now] 跟 [seen] 是同一個樣子（修改時間、大小都沒變），而且 [seen] 那時候檔案在 */
    internal fun sameSeen(seen: Seen, now: Seen): Boolean = seen.size >= 0L && now.size == seen.size && now.time == seen.time

    /**
     * 目標檔現在的修改時間 [targetTime] 落在「那次寫入還在寫的那段時間」裡：不早於開始寫（[startedAt]，紀錄寫好的時間）、
     * 不晚於那個行程最後一次心跳（[lastBeat]）再多一個心跳間隔。兩頭各留 [TIME_SLACK_MS]。讀不到時間的不算。
     * 之後又被別人寫過的檔，修改時間會比最後一次心跳晚——那就證明不了是那次留下的。
     */
    fun inWriteWindow(targetTime: Long, startedAt: Long, lastBeat: Long): Boolean =
        targetTime > 0L && lastBeat > 0L && targetTime >= startedAt - TIME_SLACK_MS &&
            targetTime <= lastBeat + AzuDirectJournal.BEAT_MS + TIME_SLACK_MS

    /**
     * 目標檔現在的修改時間 [cur] 還是「內容確認當下」記下的 [wroteTime]（差在檔案系統的時間精度以內）：之後沒有再被動過。
     * 只拿來決定要不要補修改時間（不動內容）
     */
    fun sameAsWritten(cur: Long, wroteTime: Long): Boolean = cur > 0L && wroteTime > 0L && Math.abs(cur - wroteTime) <= TIME_SLACK_MS

    /**
     * App 裡留的那一份檔（寫入前的版本、這次要寫的內容）現在的狀態（azu27 第九輪，Codex 抽查第 2 項）。
     * 原本只有「對得上／對不上／不在」：對不上包了「內容不同」和「現在讀不到」（開檔失敗、讀到一半出錯；[File.length] 出錯時也是回 0），
     * 一時讀不到的就被當成壞掉的刪掉。
     * - [OK]：整份讀得出來，大小、雜湊都跟紀錄一樣
     * - [DIFFERENT]：整份讀得出來、有內容，但跟紀錄不一樣：不刪，照現況另存出去（檔名標明）
     * - [GONE]：確定沒有東西可救——檔確定不存在（[surelyGone]），或整份讀得出來、是空的
     * - [UNREADABLE]：其他（打不開、讀到一半出錯、名字在卻不是一般的檔、往上的資料夾都列不出來）：可能只是暫時讀不到，留著下次再試
     * [NONE]＝紀錄裡本來就沒有這一份
     */
    internal enum class Kept { NONE, OK, DIFFERENT, GONE, UNREADABLE }

    /** [open]：打開這個檔來讀（打不開回傳 null 或丟例外）。一律整份讀一次才下結論，不看 [File.length] */
    internal fun stateOf(file: File?, size: Long, sha: String, open: (File) -> InputStream? = { it.inputStream() }): Kept {
        if (file == null) return Kept.NONE
        val isFile = try {
            file.isFile
        } catch (ignored: Exception) {
            false
        }
        if (!isFile) return if (surelyGone(file)) Kept.GONE else Kept.UNREADABLE
        var n = -1L
        val now = AzuHash.sha256({ open(file) }) { n = it }
        return when {
            now == null -> Kept.UNREADABLE
            n == size && now == sha -> Kept.OK
            n == 0L -> Kept.GONE
            else -> Kept.DIFFERENT
        }
    }

    /**
     * [f] 確定不存在（azu27 第九輪，Codex 抽查第 2 項）：上一層資料夾列得出來、裡面沒有它。
     * 上一層也列不出來的時候（暫存區被系統清掉會連資料夾一起不見；救援資料夾還沒建過）：一層一層往上，找到第一個列得出來的資料夾——
     * 它要是 App 寫得進去的地方（App 自己的資料夾），而且裡面沒有往下的那一層，才算。
     * 其他情況都不算——名字在卻不是一般的檔、往上都列不出來、列得出來的那一層 App 寫不進去：記憶卡被拔掉、儲存空間暫時讀不到的時候，
     * 檔可能還在（記憶卡被拔掉時掛載點整個不見，往上第一個列得出來的是 /storage，那裡 App 寫不進去）
     */
    internal fun surelyGone(f: File): Boolean = try {
        var child = f.absoluteFile
        var parent = child.parentFile
        var direct = true
        var gone = false
        while (parent != null) {
            val names = parent.list()
            if (names != null) {
                gone = child.name !in names && (direct || parent.canWrite())
                break
            }
            child = parent
            parent = parent.parentFile
            direct = false
        }
        gone
    } catch (ignored: Exception) {
        false
    }

    /**
     * 這次要寫的內容（這次編輯的結果）在 App 裡的那一份現在的樣子。可能還在暫存區原位，也可能已經搬進救援資料夾（after-）；
     * 搬到一半被砍掉的話兩邊都有，所以兩個位置都看。[ok]：跟紀錄對得上的；[different]：內容不同的；[gone]：確定沒有東西可救的；
     * [unreadable]：有位置現在讀不到
     */
    private class Edited(val ok: List<File>, val different: List<File>, val gone: List<File>, val unreadable: Boolean)

    private fun editedOf(e: AzuDirectJournal.Entry, rescueDir: File, io: Io): Edited {
        if (e.stage.isEmpty()) return Edited(emptyList(), emptyList(), emptyList(), false)
        val at = File(e.stage)
        val places = listOf(at, File(rescueDir, "after-" + at.name)).distinctBy { it.absolutePath }
        val states = places.map { stateOf(it, e.newSize, e.newSha, io.openKept) }
        fun pick(want: Kept) = places.filterIndexed { i, _ -> states[i] == want }
        return Edited(pick(Kept.OK), pick(Kept.DIFFERENT), pick(Kept.GONE), Kept.UNREADABLE in states)
    }

    private fun exportOrNull(io: Io, file: File, name: String, time: Long, taken: String): AzuRescueCopy.Result? = try {
        io.export(AzuRescueCopy.Request(file, name, time, taken))
    } catch (ignored: Exception) {
        null
    }

    /**
     * 把這次編輯的結果（[edited]）另存到看得到的資料夾。回傳 true＝還有沒交出去的（這次匯不出去、或現在讀不到）：紀錄要留著等下次。
     * - 對得上的：檔名「原檔名-編輯後」，帶該有的修改時間和它自己該有的拍攝時間（azu27 第九輪，Codex 抽查第 5 項：原本帶的是
     *   被蓋掉那一張寫入前的拍攝時間——把甲另存、蓋到日期不同的乙上時，這一份的內容是甲的，卻帶乙的日期）。確認匯出了才收掉 App 裡的。
     * - 內容不同的（azu27 第九輪，Codex 抽查第 2 項）：不能當成編輯的結果交出去，也不刪（原本直接刪）——照現況另存、
     *   檔名標明「可能不完整」，確認匯出了才收掉；匯不出去就留著。
     * - 現在讀不到的：不動，留著。確定沒有東西可救的（不存在、空的）：收掉。
     * 復原原圖時那一份是原圖備份本身，不會叫到這裡
     */
    private fun exportEdited(e: AzuDirectJournal.Entry, edited: Edited, io: Io, tally: Tally): Boolean {
        var waiting = edited.unreadable
        val good = edited.ok.firstOrNull()
        if (good != null) {
            val r = exportOrNull(io, good, AzuRescueCopy.editedName(e.name), e.newTime, e.takenForEdited)
            if (r != null) {
                edited.ok.forEach { it.delete() }
                tally.edited++
                tally.exportedOne(r)
            } else {
                waiting = true
            }
        }
        for (f in edited.different) {
            val r = exportOrNull(io, f, AzuRescueCopy.damagedName(AzuRescueCopy.editedName(e.name)), e.newTime, e.takenForEdited)
            if (r != null) {
                f.delete()
                tally.editedDamaged++
                tally.exportedOne(r)
            } else {
                waiting = true
            }
        }
        edited.gone.forEach { it.delete() }
        return waiting
    }

    private fun timeOrZero(io: Io, e: AzuDirectJournal.Entry): Long = try {
        io.timeOf(e)
    } catch (ignored: Exception) {
        0L
    }

    private fun one(e: AzuDirectJournal.Entry, rescueDir: File, io: Io, tally: Tally) {
        val before = e.before.takeIf { it.isNotEmpty() }?.let { File(it) }
        val beforeState = stateOf(before, e.beforeSize, e.beforeSha, io.openKept)
        // 這次要寫的新內容：暫存區原位、或已經搬進救援區的那一份裡，跟紀錄對得上的（都對不上是 null）
        val edited = editedOf(e, rescueDir, io)
        val stage = edited.ok.firstOrNull()

        // 目標現在的樣子：一塊一塊讀、算雜湊（整張不進記憶體）。讀之前、之後各看一次修改時間，一樣才算「沒有人正在寫它」
        val seenTime = timeOrZero(io, e)
        var size = -1L
        val sha = AzuHash.sha256({ io.read(e) }) { size = it }
        val steady = sha != null && timeOrZero(io, e) == seenTime

        /** 收掉 App 裡這一筆用的檔。[record] = 紀錄也拿掉（還要留著補修改時間的不拿） */
        fun cleanup(record: Boolean) {
            before?.delete()
            if (!e.keepStage) {
                File(e.stage).delete()
                File(rescueDir, "after-" + File(e.stage).name).delete()
            }
            if (record) AzuDirectJournal.remove(e.op)
        }

        /**
         * 內容確認好了，補修改時間。回傳 true = 對了（或本來就不用改）。
         * 改不上去回傳 false，這一筆改記成「只差修改時間」（[phase]），下次開 App、下次寫這一張之前再試（Codex 第 9 項：原本不看結果就清掉紀錄）
         */
        fun settleTime(want: Long, phase: String): Boolean {
            if (want <= 0L) return true
            tally.times[e.op] = want
            if (AzuMediaDates.sameTime(timeOrZero(io, e), want)) return true
            val set = try {
                io.setTime(e, want)
            } catch (ignored: Exception) {
                false
            }
            if (set) return true
            // 留下的這一筆只管修改時間：App 裡的檔（下面會收掉）、寫入前的拍攝時間（這次救回就核對，之後使用者可能自己改過）都不再帶著
            AzuDirectJournal.put(
                e.copy(
                    phase = phase, wroteTime = timeOrZero(io, e), tries = e.tries + 1, before = "", stage = "",
                    taken = AzuDirectJournal.NO_TAKEN, editedTaken = null,
                    // azu27 第十一輪（Codex 抽查 (i)）：留著的那一份在媒體庫該有的拍攝時間另外留著（新內容＝這份內容自己的，
                    // 寫入前的版本＝被蓋掉那一張寫入前的）：之後系統整卷重掃把媒體庫那一筆改掉時，照它補回去
                    mediaTaken = AzuDirectJournal.mediaCode(if (phase == AzuDirectJournal.TIME_NEW) e.takenForEdited else e.taken),
                    mediaNote = null,
                )
            )
            tally.timePending++
            tally.timeToTell++
            return false
        }

        // 1. 寫完了（只差收尾）。留著的是這次寫進去的新內容：媒體庫的拍攝時間照這份內容該有的（azu27 第十輪，Codex 抽查 A1）
        if (sha != null && size == e.newSize && sha == e.newSha) {
            tally.settled[e.op] = Settled(e, e.takenForEdited, fresh = true)
            cleanup(record = settleTime(e.newTime, AzuDirectJournal.TIME_NEW))
            tally.finished++
            return
        }
        // 2. 根本沒動到（或已經放回）。留著的是寫入前的版本：照它寫入前的拍攝時間
        if (sha != null && before != null && size == e.beforeSize && sha == e.beforeSha) {
            tally.settled[e.op] = Settled(e, e.taken, fresh = false)
            cleanup(record = settleTime(e.beforeTime, AzuDirectJournal.TIME_BEFORE))
            return
        }

        // 3. 證明得了目標還停在那次寫到一半的樣子嗎（內容、時間、沒有人正在寫，三樣都要）
        fun headOf(whole: File, wholeSize: Long) = size < wholeSize && AzuTransfer.samePrefix({ whole.inputStream() }, { io.read(e) }, size)
        val ourContent = steady && (
            size == 0L ||
                (stage != null && headOf(stage, e.newSize)) ||
                // 放回到一半又被砍掉的：目標是「寫入前版本的開頭一段」（Claude 小問題 1）
                (e.phase == AzuDirectJournal.RESTORING && beforeState == Kept.OK && headOf(before!!, e.beforeSize))
            )
        val ours = ourContent && inWriteWindow(seenTime, e.at, io.beatOf(e))

        /** 真的要動目標之前再看一次：修改時間（拿得到大小的也看大小）跟剛剛讀內容的時候一樣 */
        fun stillAsSeen(): Boolean {
            if (timeOrZero(io, e) != seenTime) return false
            val n = try {
                io.sizeOf(e)
            } catch (ignored: Exception) {
                -1L
            }
            return n < 0L || n == size
        }

        /**
         * azu27 第八輪（Codex 第 10 項）：打開（會清空）、刪掉目標之前的最後一步——整份再讀一次，內容雜湊也要跟剛剛判斷的時候一樣。
         * 只看修改時間、大小的話，別的 App 在這幾秒內把它換成「大小、時間都一樣」的另一份內容看不出來（網址目標連大小都拿不到）。
         * 這時候目標是寫到一半的那一份（不會比整張大），多讀這一次不貴
         */
        fun sameContentAsSeen(): Boolean {
            if (sha == null) return false
            var n = -1L
            return AzuHash.sha256({ io.read(e) }) { n = it } == sha && n == size && timeOrZero(io, e) == seenTime
        }

        fun export(file: File, name: String, time: Long, taken: String = AzuDirectJournal.NO_TAKEN): AzuRescueCopy.Result? =
            exportOrNull(io, file, name, time, taken)

        // 這次編輯的結果也存一份（Claude 小問題 3：原本匯出寫入前版本之後就把它刪了）。復原原圖時那一份是原圖備份本身：不匯出、不刪。
        // 回傳 true = 這次編輯的結果還在 App 裡、還沒交出去（這次匯不出去，或現在讀不到）：紀錄要留著等下次（見 close、exportEdited）
        fun settleEdited(): Boolean = !e.keepStage && exportEdited(e, edited, io, tally)

        /**
         * 寫入前那一份處理完了（放不回去的已經匯出、或本來就沒有）：收掉它。這次編輯的結果還沒交出去（[editedWaiting]）的話，
         * 紀錄改記成「只差這一份」留著，下次開 App 只補它（azu27 第八輪，Codex 第 19 項）。原本直接拿掉紀錄，它就變成沒有紀錄的救援檔：
         * 匯出時檔名是時間、不帶拍攝時間（Android 8～10 系統會照 EXIF 重算）；搬不進救援資料夾的 1 小時後還會被當成殘留清掉。
         * 還在暫存區的搬進救援資料夾（暫存區會被系統清；寫入前那份收掉之後有位置了），紀錄兩個位置都認得。
         *
         * azu27 第九輪（Codex 抽查第 3 項）：改記確定寫進去了，才收掉寫入前那一份。記不下來（多半是空間滿了）就什麼都不收——
         * 舊紀錄、寫入前那一份、這次編輯的結果都原樣留著，下次開 App 照舊紀錄再做一次（寫入前的版本可能因此多匯出一份）。
         * 原本記不下來照樣收掉寫入前那一份、拿掉舊紀錄：編輯結果就沒有紀錄指著，留在暫存區的之後被當成殘留清掉
         */
        fun close(editedWaiting: Boolean) {
            if (!editedWaiting) {
                before?.delete()
                AzuDirectJournal.remove(e.op)
                return
            }
            tally.editedWaiting++
            // 先改記、再收掉寫入前那一份：中間被砍掉的話，下次開 App 不會看到「紀錄說有寫入前的版本、檔卻不見了」而說成遺失
            if (!AzuDirectJournal.put(AzuDirectJournal.editedOnly(e))) return
            before?.delete()
            val at = File(e.stage)
            if (at.isFile && at.parentFile?.absolutePath != rescueDir.absolutePath) AzuSafeWrite.moveIntoRescue(at, rescueDir)
        }

        if (before == null) {
            // 原本沒有這個檔：寫到一半的半份證明得了是那次寫的才刪，不然不動。這次要存的內容還在的話存一份到看得到的資料夾
            if (ours && stillAsSeen() && sameContentAsSeen()) {
                try {
                    io.discard(e)
                } catch (ignored: Exception) {
                }
            }
            close(settleEdited())
            return
        }

        if (ours && beforeState == Kept.OK) {
            // 目標沒變才記下「正在放回」（記不下來就不放）：放回到一半又被砍掉，下次認得出那半份。期間照樣打心跳。
            // 記好之後、真的打開之前再看一次（記那一下要寫到儲存裝置上，會花一點時間）
            val back = AzuDirectJournal.beating(e.op) {
                stillAsSeen() &&
                    (e.phase == AzuDirectJournal.RESTORING || AzuDirectJournal.put(e.copy(phase = AzuDirectJournal.RESTORING))) &&
                    stillAsSeen() &&
                    sameContentAsSeen() &&
                    try {
                        val o = io.open(e)
                        if (o == null) {
                            false
                        } else {
                            // azu27 第九輪（Codex 抽查第 4 項的同一類）：抄的時候丟例外不直接當成沒放回——整份寫完、關檔才出錯的，
                            // 內容其實已經放回了（原本算成放不回去，另外匯出兩份）。打開過就照下面整份讀回來的結果算
                            try {
                                o.use { w -> before.inputStream().use { AzuHash.copy(it, w) } }
                            } catch (ignored: Exception) {
                            }
                            true
                        }
                    } catch (ignored: Exception) {
                        false
                    }
            }
            if (back) {
                var n = -1L
                if (AzuHash.sha256({ io.read(e) }) { n = it } == e.beforeSha && n == e.beforeSize) {
                    // 放回去了、整份讀回來對得上：留著的是寫入前的版本
                    tally.settled[e.op] = Settled(e, e.taken, fresh = false)
                    val timed = settleTime(e.beforeTime, AzuDirectJournal.TIME_BEFORE)
                    cleanup(record = timed)
                    // 內容放回了、修改時間放不回去：不算完整救回（Codex 第 9 項）
                    if (timed) tally.restored++ else tally.restoredNoTime++
                    return
                }
            }
        }

        // 4. 證明不了、讀不到、放不回去：目標不動，寫入前的版本匯出到看得到的資料夾（確認過才收掉 App 裡這份）
        when (beforeState) {
            Kept.OK -> {
                val r = export(before, e.name, e.beforeTime, e.taken)
                if (r == null) {
                    tally.waiting++
                    return
                }
                close(settleEdited())
                tally.exported++
                tally.exportedOne(r)
            }

            Kept.DIFFERENT -> {
                // 寫入前的版本跟當初記下的對不上（Codex 第 7 項）：不能拿來放回，也絕不因此刪掉（原本直接刪）。
                // 照現況匯出、檔名標明；匯出那份讀回雜湊相同、確定公開了，才收掉 App 裡這份
                val r = export(before, AzuRescueCopy.damagedName(e.name), e.beforeTime, e.taken)
                if (r == null) {
                    tally.waiting++
                    return
                }
                close(settleEdited())
                tally.damaged++
                tally.exportedOne(r)
            }

            Kept.UNREADABLE -> {
                // azu27 第九輪（Codex 抽查第 2 項）：寫入前的版本現在讀不到（不是不見了）——什麼都不收，紀錄和兩份檔都留著，
                // 下次開 App 再試。原本跟「內容不同」混在一起；檔一時看不到的還會被說成「找不到」、紀錄被收掉
                tally.waiting++
            }

            else -> {
                // 紀錄說有寫入前的版本，檔卻確定不在了（或是空的）：沒有東西可以放回或匯出。告訴使用者是哪一張；這次編輯的結果還在就存一份
                close(settleEdited())
                tally.lost.add(e.name)
            }
        }
    }

    /**
     * 「只差這次編輯的結果還沒匯出去」的紀錄（azu27 第八輪，Codex 第 19 項）：寫入前的版本上一次已經處理好了，這次只補這一份——
     * 檔名（原檔名-編輯後）、該有的修改時間、寫入前媒體庫的拍攝時間都照紀錄帶著。目標不碰。
     * 匯不出去就留著下次再試。
     *
     * azu27 第九輪（Codex 抽查第 2 項）：原本兩個位置都沒有「對得上」的那一份就兩邊都刪、紀錄也收掉——現在讀不到的、內容不同的都算在裡面。
     * 現在照 [exportEdited]：讀不到的留著（紀錄也留著）；內容不同的照現況另存（檔名標明）、確認過才收掉；
     * 兩個位置都確定沒有東西可救了，才收掉紀錄
     */
    private fun editedOnly(e: AzuDirectJournal.Entry, rescueDir: File, io: Io, tally: Tally) {
        // 復原原圖時那一份是原圖備份本身：不匯出、不刪（照理不會留下這種紀錄）
        if (e.keepStage || e.stage.isEmpty()) {
            AzuDirectJournal.remove(e.op)
            return
        }
        // 那一份可能還在暫存區原位，也可能已經搬進救援資料夾（搬到一半被砍掉的話兩邊都有）
        if (exportEdited(e, editedOf(e, rescueDir, io), io, tally)) {
            tally.editedWaiting++
            return
        }
        AzuDirectJournal.remove(e.op)
    }

    /**
     * 「只差修改時間」的紀錄：再試一次。目標還是內容確認當下的那一份（修改時間、大小跟記下的一樣）才補；
     * 對不上 = 之後被別人動過，紀錄作廢、不碰。還是改不上去就留著（最多留 [TIME_ONLY_KEEP_MS]）。
     * azu27 第八輪（Codex 第 15 項）：內容雜湊也要跟記下的一樣才補（修改時間本來就容許差 3 秒，別的 App 剛好在那幾秒內
     * 改成一樣大的另一份內容，只看時間、大小會把舊的修改時間補到新的那一份上）；紀錄裡沒有雜湊的證明不了，作廢。
     * 核對要整份讀一次，所以同一筆在開 App 時最多試 [TIME_ONLY_START_TRIES] 次
     */
    private fun timeOnly(e: AzuDirectJournal.Entry, io: Io, now: Long, tally: Tally, media: AzuMediaRow.Now?) {
        val want = e.wantTime
        fun drop() = AzuDirectJournal.remove(e.op)
        if (want <= 0L) {
            drop()
            return
        }
        val exists = try {
            io.exists(e)
        } catch (ignored: Exception) {
            null
        }
        if (exists == false) {
            drop()
            return
        }
        val expired = now - e.at > TIME_ONLY_KEEP_MS
        val cur = timeOrZero(io, e)
        if (cur <= 0L) {
            // 現在讀不到（記憶卡沒插？）：留著下次再看
            if (expired) drop() else tally.timePending++
            return
        }
        if (AzuMediaDates.sameTime(cur, want)) {
            drop()
            return
        }
        // azu27 第十一輪（Codex 抽查 B (ii)）：這裡原本還先問資料夾現在的大小，跟記下的不一樣就作廢。有些 Android 8.0 的記憶卡
        // 剛換過內容的檔回報的還是舊的大小：內容明明還是那一份，紀錄卻提前作廢。大小改成只看下面整份讀那一次讀到的
        // （跟雜湊同一次讀取）
        if (!sameAsWritten(cur, e.wroteTime)) {
            drop()
            return
        }
        if (e.wantSha.isEmpty()) {
            // 沒記內容雜湊：證明不了還是那一份，不補
            drop()
            return
        }
        if (e.tries >= TIME_ONLY_START_TRIES) {
            // 試過很多次都改不上去：開 App 時不再整份讀、不再試；紀錄留到過期（下次寫這一張之前還會再試）。
            // azu27 第十一輪（Codex 抽查 (i)）：媒體庫那一筆被系統重新掃描過的照樣要補（發現了才整份讀一次核對內容；
            // 核對出來已經不是記下的那一份＝紀錄作廢）
            if (!restoreMedia(e, io, tally, media, cur, verified = false)) return
            if (expired) drop() else tally.timePending++
            return
        }
        var readSize = -1L
        val shaNow = AzuHash.sha256({ io.read(e) }) { readSize = it }
        if (shaNow == null) {
            // 現在讀不到內容：留著下次再看
            if (expired) drop() else tally.timePending++
            return
        }
        if (shaNow != e.wantSha || readSize != e.wantSize || timeOrZero(io, e) != cur) {
            // 內容不是那一份、或讀的時候有人正在動它
            drop()
            return
        }
        val set = try {
            io.setTime(e, want)
        } catch (ignored: Exception) {
            false
        }
        // azu27 第十一輪（Codex 抽查 (i)）：內容剛核對過是記下的那一份。媒體庫那一筆被系統重新掃描過的話補回去
        // （檔案時間這次改成了也要看：媒體庫那一筆不會自己跟著改）
        restoreMedia(e, io, tally, media, cur, verified = true)
        if (set) {
            drop()
            tally.times[e.op] = want
            tally.timeFixed++
        } else if (expired) {
            drop()
        } else {
            // 還是不行：留著下次再試。發現的當下已經說過（存檔時的提示，或那次救回的通知），不再每次開 App 都說。
            // 只把次數加一：這一筆剛才可能被 restoreMedia 記了「說過了」，不能拿手上舊的那一份整筆蓋回去
            AzuDirectJournal.amendTimeOnly(e.op) { it.copy(tries = it.tries + 1) }
            tally.timePending++
        }
    }

    /**
     * 補完媒體庫之後，這筆紀錄要記什麼、要不要告訴使用者（不碰 Android，單元測試直接跑）。
     * 回傳（新的 [AzuDirectJournal.Entry.mediaNote]，這次要說的事）。[takenSettled]＝拍攝時間不用擔心（見 restoreMedia）
     * - 沒有東西要補：照舊。
     * - 沒補成：說一次（[Tell.MEDIA_FAILED]）、記成說過了。
     * - 補好了、拍攝時間不用擔心：不用說；之前記的拿掉。
     * - 補好了、但拍攝時間當初沒記到：修改時間補了，拍攝時間 App 保證不了——說一次（[Tell.MEDIA_UNSURE]）、記成說過了
     *   （之前說過「沒補成」的也算說過了，不再說）。
     */
    internal fun afterMediaFix(result: AzuMediaRow.Fix, takenSettled: Boolean, note: String?): Pair<String?, Tell?> = when (result) {
        AzuMediaRow.Fix.NOT_NEEDED -> note to null
        AzuMediaRow.Fix.FAILED -> AzuDirectJournal.MEDIA_TOLD_FAILED to Tell.MEDIA_FAILED.takeIf { note != AzuDirectJournal.MEDIA_TOLD_FAILED }
        AzuMediaRow.Fix.DONE ->
            if (takenSettled) null to null else AzuDirectJournal.MEDIA_TOLD_UNSURE to Tell.MEDIA_UNSURE.takeIf { note == null }
    }

    /**
     * azu27 第十一輪（Codex 抽查 (i)）：「只差修改時間」的目標，媒體庫那一筆被系統重新掃描過的話補回去。
     * 檔案的修改時間改不上去的位置（記憶卡、有些裝置的全部位置），「原本 + 1 秒」是 App 補在媒體庫裡的；Android 8～10 的系統
     * 整卷重掃會照檔案把那一筆重算——修改時間變回檔案實際的時間，拍攝時間照 EXIF 重算（沒有 EXIF 日期的變成修改時間）。
     * - 怎麼知道被重掃過：媒體庫的修改時間（秒）不是 App 補的那個值（[seen]，這次救回一開始整批查的）。還是那個值就不動，
     *   拍攝時間也不比——沒被重掃過的話，跟記的不一樣是使用者自己改的。
     * - 補之前內容要核對過是記下的那一份：[verified]＝這次已經整份讀過；還沒有就在這裡讀一次（[cur] 是讀之前檔案的修改時間，
     *   讀的時候有人動它不算數）。對不上＝紀錄作廢，回傳 false（呼叫的人不用再管這一筆）。
     * - 拍攝時間只補記得到的值（有值、原本就是空的）。使用者自己修正過的、當時媒體庫根本沒有那一筆的（新檔，沒有「原本的」可言）
     *   不寫任何值、也不用說；當初沒記到的（舊紀錄、當時查詢失敗）只補修改時間，並告訴使用者一次：拍攝時間 App 保證不了。
     * - 沒補成也告訴使用者一次。說過「沒補成」的，除非這次本來就整份讀過內容，不再試（不然每次開 App 都要為它整份讀一次）。
     * 網址目標、[seen] 是 null（媒體庫沒有那一筆、Android 11 以上）的不動。
     */
    private fun restoreMedia(e: AzuDirectJournal.Entry, io: Io, tally: Tally, seen: AzuMediaRow.Now?, cur: Long, verified: Boolean): Boolean {
        if (seen == null || e.isUri) return true
        val want = e.wantTime
        if (seen.modified == want / 1000L) return true
        if (!verified) {
            if (e.mediaNote == AzuDirectJournal.MEDIA_TOLD_FAILED) return true
            var readSize = -1L
            val shaNow = AzuHash.sha256({ io.read(e) }) { readSize = it } ?: return true
            if (shaNow != e.wantSha || readSize != e.wantSize || timeOrZero(io, e) != cur) {
                AzuDirectJournal.remove(e.op)
                return false
            }
        }
        val recorded = e.mediaTaken?.let { AzuDirectJournal.takenOf(it) }
        val taken = recorded?.takeIf { it is AzuTakenKeep.Taken.Value || it is AzuTakenKeep.Taken.Null }
        val takenSettled = taken != null || e.mediaTaken == AzuDirectJournal.MEDIA_TAKEN_USER || recorded is AzuTakenKeep.Taken.Absent
        val result = try {
            io.fixMedia(e, want, taken)
        } catch (ignored: Exception) {
            AzuMediaRow.Fix.FAILED
        }
        if (result == AzuMediaRow.Fix.DONE) tally.mediaFixed++
        val (note, tell) = afterMediaFix(result, takenSettled, e.mediaNote)
        when (tell) {
            Tell.MEDIA_UNSURE -> tally.mediaUnsure.add(e.name)
            Tell.MEDIA_FAILED -> tally.mediaFailed.add(e.name)
            else -> Unit
        }
        if (note != e.mediaNote) AzuDirectJournal.amendTimeOnly(e.op) { it.copy(mediaNote = note) }
        return true
    }
}
