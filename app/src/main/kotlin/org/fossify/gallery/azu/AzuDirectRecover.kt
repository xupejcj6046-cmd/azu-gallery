package org.fossify.gallery.azu

import android.content.Context
import android.net.Uri
import org.fossify.commons.extensions.getDoesFilePathExist
import org.fossify.commons.extensions.getFileInputStreamSync
import org.fossify.commons.extensions.getFileOutputStreamSync
import org.fossify.commons.extensions.getFileUrisFromFileDirItems
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.getRealPathFromURI
import org.fossify.commons.extensions.isRestrictedWithSAFSdk30
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.extensions.tryFastDocumentDelete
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

/** 直接寫原本沒有的檔、寫到一半失敗：刪掉這次寫的半份 */
fun Context.azuDeletePartialTarget(path: String) {
    try {
        val f = File(path)
        if (f.exists() && !f.delete() && f.exists()) tryFastDocumentDelete(path, false)
    } catch (ignored: Exception) {
    }
}

/** 檔案路徑的直接寫目標（在不在、打開、讀回都用 App 的讀寫函式；在寫入鎖裡才叫） */
fun Context.azuDirectTarget(path: String): AzuSafeWrite.DirectTarget = AzuSafeWrite.fileTarget(
    path,
    exists = { getDoesFilePathExist(path) },
    open = { azuOpenTargetSync(path) },
    read = { getFileInputStreamSync(path) },
    discard = { azuDeletePartialTarget(path) },
)

/**
 * azu27 第六輪（原則 4；Codex 第 7、20 項，Claude 建議 1）：開 App 時處理上次「直接寫到一半」留下的紀錄（[AzuDirectJournal]）。
 *
 * 只處理別的行程留下的（這個行程自己正在寫的不碰），每一筆在那張照片的寫入鎖裡看目標現在是哪一份：
 * - 跟這次要寫的新內容一模一樣：寫完了，只差收尾（修改時間改成該有的、清掉寫入前版本）。
 * - 跟寫入前一模一樣：根本沒動到（或已經放回），修改時間放回寫入前的、清掉。
 * - 停在半張（空的、或是新內容的開頭一段）：用寫入前的版本寫回去、讀回比對，修改時間放回寫入前的。
 * - 看不出來（讀不到、或內容是別的——可能是別的 App 後來改過）：目標不動，寫入前的版本匯出到看得到的資料夾。
 * 放回失敗也一樣匯出。匯出成功才清掉 App 裡那份；匯不出去就留著紀錄，下次開 App 再試（寧可多一份）。
 *
 * 救援資料夾裡沒有紀錄指著的檔（上一版留下的 before-／after-）：匯出後才刪。
 */
object AzuDirectRecover {
    /** 救援資料夾裡沒有紀錄指著的檔，放多久才當成上一版留下的 */
    const val ORPHAN_AGE_MS = 10 * 60 * 1000L

    /** 讀寫目標用的（單元測試換成假的） */
    class Io(
        val read: (AzuDirectJournal.Entry) -> InputStream?,
        val open: (AzuDirectJournal.Entry) -> OutputStream?,
        val discard: (AzuDirectJournal.Entry) -> Unit,
        val timeOf: (AzuDirectJournal.Entry) -> Long,
        val setTime: (AzuDirectJournal.Entry, Long) -> Boolean,
        /** 把 App 裡的檔匯出到看得到的資料夾（檔名用第二個參數），讀回比對過才回傳位置；失敗回傳 null */
        val export: (File, String) -> String?,
    )

    class Done(
        /** 寫完了、這次只補收尾的 */
        val finished: Int = 0,
        /** 停在半張、這次放回寫入前版本的 */
        val restored: Int = 0,
        /** 看不出來或放不回去、寫入前版本匯出的 */
        val exported: Int = 0,
        /** 匯不出去、紀錄留著下次再試的 */
        val waiting: Int = 0,
        /** 匯出到哪裡（給提示用） */
        val exportedTo: String? = null,
        /**
         * 這次救回動過目標的（寫回內容、改修改時間、刪掉沒寫完的新檔）。Android 11 以上要重新掃描這些，
         * 媒體庫才會跟放回去的檔一致（被砍掉那一刻系統已經照寫到一半的檔掃描過，之後改回修改時間不會自己重掃）
         */
        val touched: List<AzuDirectJournal.Entry> = emptyList(),
    )

    /** 開 App 時（背景執行緒）：照紀錄救回別的行程留下、直接寫到一半的照片 */
    fun run(context: Context): Done {
        val app = context.applicationContext
        fun uri(e: AzuDirectJournal.Entry) = Uri.parse(e.target)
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
            export = { f, name -> AzuRescueExport.export(app, f, name) },
        )
        val done = recover(AzuDirectJournal.all(), AzuSafeWrite.processToken, File(app.filesDir, AzuSafeWrite.RESCUE_DIR), io, System.currentTimeMillis()) { e, block ->
            val lockPath = if (e.isUri) {
                try {
                    app.getRealPathFromURI(uri(e))
                } catch (ignored: Exception) {
                    null
                }
            } else {
                e.target
            }
            AzuSafeWrite.withDirectLock(AzuSafeWrite.directKey(lockPath, e.target), block)
        }
        // Android 11 以上：放回、補時間、刪掉半張之後重新掃描，媒體庫的修改時間、大小（和照修改時間推算的拍攝時間）才會跟檔案一致。
        // Android 8～10 不重新掃描（被砍掉時系統沒有自己掃，媒體庫還是原本的；重掃反而可能蓋掉使用者手動修過的拍攝日期）
        if (org.fossify.commons.helpers.isRPlus()) {
            val paths = done.touched.mapNotNull { e ->
                if (!e.isUri) {
                    e.target
                } else {
                    try {
                        app.getRealPathFromURI(uri(e))
                    } catch (ignored: Exception) {
                        null
                    }
                }
            }.distinct()
            if (paths.isNotEmpty()) {
                try {
                    app.rescanPaths(ArrayList(paths))
                } catch (ignored: Exception) {
                }
            }
        }
        return done
    }

    fun recover(
        entries: List<AzuDirectJournal.Entry>,
        token: String,
        rescueDir: File,
        io: Io,
        now: Long = System.currentTimeMillis(),
        inLock: (AzuDirectJournal.Entry, () -> Unit) -> Unit = { _, block -> block() },
    ): Done {
        var finished = 0
        var restored = 0
        var exported = 0
        var waiting = 0
        var exportedTo: String? = null
        val touched = LinkedHashSet<AzuDirectJournal.Entry>()
        val tracked = Io(
            read = io.read,
            open = { e -> touched.add(e); io.open(e) },
            discard = { e -> touched.add(e); io.discard(e) },
            timeOf = io.timeOf,
            setTime = { e, t -> touched.add(e); io.setTime(e, t) },
            export = io.export,
        )
        for (e in entries) {
            if (e.token == token) continue
            try {
                inLock(e) {
                    when (val o = one(e, rescueDir, tracked)) {
                        Outcome.FINISHED -> finished++
                        Outcome.UNTOUCHED -> Unit
                        Outcome.RESTORED -> restored++
                        is Outcome.EXPORTED -> {
                            exported++
                            if (exportedTo == null) exportedTo = o.to
                        }
                        Outcome.WAITING -> waiting++
                    }
                }
            } catch (ignored: Exception) {
                waiting++
            }
        }
        // 上一版留下、沒有紀錄指著的救援檔：匯出後才刪（匯不出去就留著）。
        // 剛建的不碰（這個行程正在直接寫的那張，寫入前版本存好了、紀錄還沒寫進去的那一下）
        rescueDir.listFiles()?.forEach { f ->
            if (f.isFile && !AzuDirectJournal.uses(f) && now - f.lastModified() > ORPHAN_AGE_MS) {
                val to = try {
                    io.export(f, f.name.removePrefix("before-").removePrefix("after-"))
                } catch (ignored: Exception) {
                    null
                }
                if (to != null) {
                    if (exportedTo == null) exportedTo = to
                    exported++
                    f.delete()
                } else {
                    waiting++
                }
            }
        }
        return Done(finished, restored, exported, waiting, exportedTo, touched.toList())
    }

    private sealed class Outcome {
        object FINISHED : Outcome()
        object UNTOUCHED : Outcome()
        object RESTORED : Outcome()
        class EXPORTED(val to: String) : Outcome()
        object WAITING : Outcome()
    }

    private fun one(e: AzuDirectJournal.Entry, rescueDir: File, io: Io): Outcome {
        val before = e.before.takeIf { it.isNotEmpty() }?.let { File(it) }
        val beforeOk = before != null && before.isFile && before.length() == e.beforeSize && AzuSafeWrite.sha256(before) == e.beforeSha
        val stage = File(e.stage)
        val target = readAll(e, io)
        val now = target?.let { sha(it) }

        fun cleanup() {
            before?.delete()
            if (!e.keepStage) stage.delete()
            File(rescueDir, "after-" + stage.name).takeIf { !e.keepStage }?.delete()
            AzuDirectJournal.remove(e.op)
        }

        fun putTime(t: Long) {
            if (t <= 0L) return
            try {
                if (!AzuMediaDates.sameTime(io.timeOf(e), t)) io.setTime(e, t)
            } catch (ignored: Exception) {
            }
        }

        fun exportBefore(): Outcome {
            if (!beforeOk) {
                // 寫入前的版本不見或壞了（不應該發生）：沒東西可給，紀錄留著也沒用
                cleanup()
                return Outcome.UNTOUCHED
            }
            val to = try {
                io.export(before!!, e.name)
            } catch (ignored: Exception) {
                null
            }
            if (to == null) return Outcome.WAITING
            cleanup()
            return Outcome.EXPORTED(to)
        }

        // 1. 寫完了（只差收尾）
        if (target != null && target.size.toLong() == e.newSize && now == e.newSha) {
            putTime(e.newTime)
            cleanup()
            return Outcome.FINISHED
        }
        // 2. 根本沒動到（或已經放回）
        if (target != null && before != null && target.size.toLong() == e.beforeSize && now == e.beforeSha) {
            putTime(e.beforeTime)
            cleanup()
            return Outcome.UNTOUCHED
        }
        // 3. 停在半張：空的，或是新內容的開頭一段（暫存檔還在才比得出來）
        val partial = target != null && target.size.toLong() < e.newSize && (target.isEmpty() || isPrefixOf(target, stage))
        if (before == null) {
            // 原本沒有這個檔：寫到一半的半份能證明是這次寫的才刪，不然不動
            if (partial) try {
                io.discard(e)
            } catch (ignored: Exception) {
            }
            cleanup()
            return Outcome.UNTOUCHED
        }
        if (partial && beforeOk) {
            val back = try {
                io.open(e)?.use { o -> before!!.inputStream().use { it.copyTo(o) }; o.flush(); true } ?: false
            } catch (ignored: Exception) {
                false
            }
            val check = if (back) readAll(e, io) else null
            if (check != null && check.size.toLong() == e.beforeSize && sha(check) == e.beforeSha) {
                putTime(e.beforeTime)
                cleanup()
                return Outcome.RESTORED
            }
        }
        // 4. 看不出來、或放不回去：目標不動，寫入前的版本匯出
        return exportBefore()
    }

    private fun sha(b: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** 整份讀進來（直接寫只用在照片，最多幾十 MB）；讀不到回傳 null */
    private fun readAll(e: AzuDirectJournal.Entry, io: Io): ByteArray? = try {
        io.read(e)?.use { it.readBytes() }
    } catch (ignored: Exception) {
        null
    } catch (ignored: OutOfMemoryError) {
        null
    }

    private fun isPrefixOf(head: ByteArray, stage: File): Boolean = try {
        if (!stage.isFile || stage.length() < head.size) {
            false
        } else {
            stage.inputStream().use { s ->
                val buf = ByteArray(head.size)
                var read = 0
                while (read < buf.size) {
                    val n = s.read(buf, read, buf.size - read)
                    if (n < 0) break
                    read += n
                }
                read == buf.size && buf.contentEquals(head)
            }
        }
    } catch (ignored: Exception) {
        false
    }
}
