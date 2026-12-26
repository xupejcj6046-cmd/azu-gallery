package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第八輪（Codex 第 29 項）：救回匯出的那一份，媒體庫的拍攝時間有沒有真的保住。
 *
 * 原本 Android 8～10 登記好、叫了系統掃描就回報「保住了」，不等掃描完、也不讀回來看——這時候 App 被砍掉（登記只在記憶體裡）、
 * 掃描失敗、掃完的值不一樣，呼叫的地方都已經照「保住了」收掉 App 裡那份和紀錄，也不會告訴使用者。
 * 現在的判斷抽成 [AzuRescueExport.takenKept]（不碰 Android），這裡直接跑它：每一種情況實際做了哪些事、最後回報什麼。
 * 接到真的媒體庫的那幾行（settleTaken）單元測試跑不到，最後用原始碼釘住接線。
 */
class AzuRescueTakenTest {
    private val taken = AzuTakenKeep.Taken.Value(1684030825000L)
    private val recomputed = AzuTakenKeep.Taken.Value(1684059625000L) // 系統照 EXIF 重算的（差 8 小時）

    /** 假的媒體庫：[scanDone] 等不等得到掃描完；[after] 每次查到什麼（用到最後一個為止）；[writes] 寫不寫得進去 */
    private class Fake(val scanDone: Boolean = true, after: List<AzuTakenKeep.Taken>, val writes: Boolean = true) {
        private val left = ArrayList(after)
        val log = ArrayList<String>()
        val io = AzuRescueExport.TakenIo(
            keep = { log.add("keep $it") },
            scan = { wait ->
                log.add(if (wait) "scan+wait" else "scan")
                !wait || scanDone
            },
            stored = {
                log.add("stored")
                if (left.size > 1) left.removeAt(0) else left[0]
            },
            write = {
                log.add("write $it")
                writes
            },
            pause = { log.add("pause") },
        )
    }

    private fun android8(f: Fake, t: AzuTakenKeep.Taken? = taken, pathKnown: Boolean = true, scanAlways: Boolean = false) =
        AzuRescueExport.takenKept(mayWrite = true, pathKnown = pathKnown, taken = t, scanAlways = scanAlways, io = f.io)

    private fun android11(f: Fake, t: AzuTakenKeep.Taken? = taken, pathKnown: Boolean = true, scanAlways: Boolean = false) =
        AzuRescueExport.takenKept(mayWrite = false, pathKnown = pathKnown, taken = t, scanAlways = scanAlways, io = f.io)

    // ---------------------------------------------------------------- Android 8～10

    @Test
    fun android8to10_keptOnlyAfterTheScanFinished_andTheValueReadBackIsTheSame() {
        val f = Fake(after = listOf(taken))
        assertTrue(android8(f))
        assertEquals("登記 → 掃描並等它掃完 → 讀回來看", listOf("keep $taken", "scan+wait", "stored"), f.log)
    }

    @Test
    fun android8to10_scanNeverFinishes_isNotReportedAsKept() {
        // 原本：叫了掃描就回傳 true。等不到掃描完（很慢、失敗、App 馬上要被砍掉）就是還沒確認
        val f = Fake(scanDone = false, after = listOf(taken))
        assertFalse(android8(f))
        assertEquals("沒掃完就不用往下讀、更不能寫", listOf("keep $taken", "scan+wait"), f.log)
    }

    @Test
    fun android8to10_scannedValueDiffers_isWrittenBack_andCountsOnlyIfThatWorked() {
        // 掃完之後媒體庫的值是系統照 EXIF 重算的（登記的值沒放回去）：自己再寫一次，寫得進去、讀回對了才算
        val ok = Fake(after = listOf(recomputed))
        assertTrue(android8(ok))
        assertEquals(listOf("keep $taken", "scan+wait", "stored", "write " + AzuTakenKeep.Action.Write(taken.millis)), ok.log)
        val no = Fake(after = listOf(recomputed), writes = false)
        assertFalse("寫不回去：沒保住，要照實說", android8(no))
        assertEquals(1, no.log.count { it.startsWith("write") })
    }

    @Test
    fun android8to10_photoThatHadNoTakenTime_isPutBackToEmpty() {
        val same = Fake(after = listOf(AzuTakenKeep.Taken.Null))
        assertTrue(android8(same, AzuTakenKeep.Taken.Null))
        assertFalse(same.log.any { it.startsWith("write") })
        val filled = Fake(after = listOf(recomputed))
        assertTrue(android8(filled, AzuTakenKeep.Taken.Null))
        assertTrue(filled.log.contains("write " + AzuTakenKeep.Action.WriteNull))
        assertFalse(android8(Fake(after = listOf(recomputed), writes = false), AzuTakenKeep.Taken.Null))
    }

    @Test
    fun android8to10_rowCannotBeRead_isNotReportedAsKept() {
        // 掃完了卻查不到那一筆、或查詢失敗：確認不了
        for (now in listOf(AzuTakenKeep.Taken.Failed, AzuTakenKeep.Taken.Absent)) {
            val f = Fake(after = listOf(now))
            assertFalse(now.toString(), android8(f))
            assertFalse("看不到那一筆就不寫", f.log.any { it.startsWith("write") })
        }
    }

    @Test
    fun nothingRecorded_thereIsNothingToCompare() {
        // 沒記寫入前的拍攝時間（新檔、對不回路徑的網址…）：沒得比，算保住。Android 8～9 直接建檔的照樣要請系統掃描（相簿才看得到），不用等
        val scanned = Fake(after = listOf(recomputed))
        assertTrue(android8(scanned, t = null, scanAlways = true))
        assertEquals(listOf("scan"), scanned.log)
        val quiet = Fake(after = listOf(recomputed))
        assertTrue(android8(quiet, t = null, scanAlways = false))
        assertTrue(quiet.log.isEmpty())
        // 連存成的路徑都不知道：沒有東西可以掃
        val noPath = Fake(after = listOf(recomputed))
        assertTrue(android8(noPath, t = null, pathKnown = false, scanAlways = true))
        assertTrue(noPath.log.isEmpty())
        // Android 11 以上沒記的也不掃（用媒體庫新增的，系統自己會掃）
        val eleven = Fake(after = listOf(recomputed))
        assertTrue(android11(eleven, t = null, scanAlways = true))
        assertTrue(eleven.log.isEmpty())
    }

    @Test
    fun recordedButThePathIsUnknown_isNotReportedAsKept() {
        // 原本：路徑查不到就回傳 true。記了拍攝時間卻不知道存成哪個檔，沒辦法確認
        for (mayWrite in listOf(true, false)) {
            val f = Fake(after = listOf(taken))
            assertFalse(AzuRescueExport.takenKept(mayWrite, pathKnown = false, taken = taken, scanAlways = true, io = f.io))
            assertTrue("沒有路徑：什麼都不做", f.log.isEmpty())
        }
    }

    // ---------------------------------------------------------------- Android 11 以上：只比對，絕不寫

    @Test
    fun android11_onlyCompares_neverWrites() {
        val same = Fake(after = listOf(taken))
        assertTrue(android11(same))
        assertEquals(listOf("stored"), same.log)
        // 系統還在處理：等一下再查，最多三次
        val late = Fake(after = listOf(recomputed, AzuTakenKeep.Taken.Failed, taken))
        assertTrue(android11(late))
        assertEquals(listOf("stored", "pause", "stored", "pause", "stored"), late.log)
        // 三次都不一樣：照實回報沒保住——但是不寫（Android 11 以上不能寫 datetaken）、不登記、不另外叫掃描
        val differs = Fake(after = listOf(recomputed))
        assertFalse(android11(differs))
        assertEquals(listOf("stored", "pause", "stored", "pause", "stored"), differs.log)
        for (f in listOf(same, late, differs)) {
            assertTrue(f.log.none { it.startsWith("write") || it.startsWith("keep") || it.startsWith("scan") })
        }
        // 查不到也是沒保住
        assertFalse(android11(Fake(after = listOf(AzuTakenKeep.Taken.Absent))))
    }

    // ---------------------------------------------------------------- 接線（單元測試跑不到 Android 的部分）

    @Test
    fun app_waitsForTheRealScan_andTreatsErrorsAsNotConfirmed() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val code = File(root, "kotlin/org/fossify/gallery/azu/AzuRescueExport.kt").readText().replace("\r\n", "\n")
        val settle = code.substringAfter("private fun settleTaken(app: Context, path: String?, code: String, scanAlways: Boolean): Boolean {").substringBefore("\n    }\n")
        assertTrue(settle.contains("AzuTakenKeep.mayWriteTaken(), path != null, taken, scanAlways,"))
        assertTrue(settle.contains("keep = { AzuTakenKeep.keepCommitted(p, it) },"))
        // 等的是「掃描完、登記的值放回去之後」才會叫的回呼
        assertTrue(settle.contains("AzuTakenKeep.scanFiles(app, listOf(p)) { scanned.countDown() }"))
        assertTrue(settle.contains("scanned.await(SCAN_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)"))
        assertTrue(settle.contains("stored = { AzuTakenKeep.stored(app, p) },"))
        assertTrue(settle.contains("write = { AzuTakenKeep.write(app, p, it) },"))
        assertTrue("出錯就是確認不了（沒記的才算保住）", Regex("""\} catch \(e: Exception\) \{\s+taken == null\s+\}""").containsMatchIn(settle))
        assertFalse("不能再有「出錯也回傳 true」", Regex("""catch \(e: Exception\) \{\s+true\s+\}""").containsMatchIn(settle))
        assertTrue(AzuRescueExport.SCAN_WAIT_MS in 5_000L..60_000L)
        // 匯出的結果用的就是這個判斷
        val export = code.substringAfter("fun export(context: Context, request: AzuRescueCopy.Request): AzuRescueCopy.Result? {").substringBefore("\n    }\n")
        assertTrue(export.contains("val takenKept = settleTaken(app, path, request.taken, scanAlways = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)"))
        assertTrue(export.contains("return AzuRescueCopy.Result(result.to, result.name, result.timeKept, takenKept)"))
    }
}
