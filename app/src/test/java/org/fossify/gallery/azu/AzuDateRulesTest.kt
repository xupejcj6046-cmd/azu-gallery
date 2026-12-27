package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.models.DateTaken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 審查（12/25 第四輪）拍攝日期規則：
 * - Codex 第 3 項：復原成原始照片放回「備份原圖當下」記的日期，不是復原前那張的。
 * - Codex 第 7 項：Android 8～10 查不到原本的拍攝時間（重試過），會覆蓋、搬走、刪掉原檔的動作停手。
 * - Codex 第 15 項：旋轉、縮小另存時 App 日期表跟著原圖。
 * - Claude 第 1 項：複製、搬移前先讀好來源的 App 日期紀錄。
 * - Codex 第 2 項：手動「修正拍攝日期」在 Android 11 以上不送出改媒體庫的請求。
 */
class AzuDateRulesTest {
    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    private val a2020 = 1577836800000L
    private val b2025 = 1735689600000L

    @After
    fun clear() = AzuTakenKeep.clearForTest()

    // ---------------- Codex 第 3 項：備份時記的日期 ----------------

    @Test
    fun backupDates_roundTripAllKinds() {
        val cases = listOf(
            AzuOriginals.Dates(Taken.Value(a2020), a2020, appKnown = true),
            AzuOriginals.Dates(Taken.Null, null, appKnown = true),      // 原本媒體庫 NULL、App 表沒有紀錄
            AzuOriginals.Dates(null, b2025, appKnown = true),           // 媒體庫不知道、App 表有
            AzuOriginals.Dates(Taken.Value(a2020), null, appKnown = false), // App 表查失敗
            AzuOriginals.Dates(null, null, appKnown = false),
        )
        cases.forEach { d -> assertEquals(d.toString(), d, AzuOriginals.decodeDates(AzuOriginals.encodeDates(d))) }
        // azu27 第十輪（Codex 抽查 (a)）：現在記的開頭是 s2:；更早記的（s:）讀進來標成「不是第十輪起記的」，照原樣存回去也還是 s:
        assertEquals("s2:v:$a2020|a:$a2020", AzuOriginals.encodeDates(cases[0]))
        assertEquals(AzuOriginals.Dates(Taken.Null, null, appKnown = true, trusted = false), AzuOriginals.decodeDates("s:null|none"))
        assertEquals("s:null|none", AzuOriginals.encodeDates(AzuOriginals.decodeDates("s:null|none")!!))
        // azu27 第五輪（Codex 第 7 項）：查詢失敗、沒有這一筆、0 分開記（原本都併成「不知道」），也不會記成 1970
        listOf(Taken.Failed, Taken.Absent, Taken.Zero).forEach { t ->
            assertEquals(t, AzuOriginals.decodeDates(AzuOriginals.encodeDates(AzuOriginals.Dates(t, null, appKnown = true)))!!.store)
        }
        // 舊版記的「-」：還是「不知道」
        assertNull(AzuOriginals.decodeDates("s:-|none")!!.store)
        // 舊版備份沒有記、壞資料：回傳 null（復原時照舊）
        assertNull(AzuOriginals.decodeDates(null))
        assertNull(AzuOriginals.decodeDates("v:123"))
        assertNull(AzuOriginals.decodeDates(123L))
        assertNull(AzuOriginals.decodeDates("s:v:1"))
    }

    @Test
    fun revert_putsBackTheBackupTimeValue_notTheEditedPhotos() {
        // A（2020）的備份；B（2025）另存蓋過 A；復原時要放回 2020，不能是現在（B 的）2025
        val p = "/sdcard/DCIM/A.jpg"
        val dates = AzuOriginals.Dates(Taken.Value(a2020), a2020, appKnown = true)
        val op = AzuOriginals.keepForRevert(p, dates, sdk = 28) { Taken.Value(b2025) }
        assertNotNull(op)
        val t = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(p, op!!, id = null, now = t))
        assertEquals(true to Taken.Value(a2020), AzuTakenKeep.peekForTest(p, t + 1, null))
        // 備份時原本是 NULL：維持 NULL
        val q = "/sdcard/DCIM/Q.jpg"
        val nullOp = AzuOriginals.keepForRevert(q, AzuOriginals.Dates(Taken.Null, null, appKnown = true), sdk = 28) { Taken.Value(b2025) }!!
        // azu27 第十輪：這裡原本沿用上面那個 t——那是登記 q「之前」讀的時鐘，登記用的卻是真的時鐘。兩行之間只要隔超過 1 毫秒，
        // 查看的時間（t + 1）就比登記的時間早，這一筆會被當成還沒到而查不到（第十輪整套測試偶發失敗過一次：
        // expected:<(true, NULL)> but was:<(false, null)>）。改成登記之後再讀一次時鐘，跟上面那一段的寫法一樣；斷言沒有變
        val t2 = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(q, nullOp, id = null, now = t2))
        assertEquals(true to Taken.Null, AzuTakenKeep.peekForTest(q, t2 + 1, null))
    }

    @Test
    fun revert_zeroAtBackup_putsBackNull_neverBorrowsTheCurrentPhotosDate() {
        // azu27 第六輪（原則 6；Codex 第 11 項）：B 備份時拍攝時間是 0（1970 年的壞資料）；之後 2025 年的 A 另存蓋過 B，
        // 媒體庫現在是 A 的 2025。復原 B 不能拿 A 的日期（第五輪的測試把「保留現在的值」當成對的，這裡改成正確的行為）。
        // 0 不寫成 1970，放回 NULL（一樣是「沒有日期」）；連現在的值都不查。
        // azu27 第十輪（Codex 抽查 (a)）：這一項原本把「媒體庫沒有這一筆」跟 0 放在一起、一樣放回 NULL。沒有這一筆不代表原圖沒有
        // 拍攝日期（照片放在隱藏資料夾時建的備份記到的就是它），那一半搬到下一項、換成更嚴的；0 這一半的斷言一條都沒少
        val p = "/sdcard/DCIM/Z0.jpg"
        var asked = false
        val op = AzuOriginals.keepForRevert(p, AzuOriginals.Dates(Taken.Zero, null, appKnown = true), sdk = 28, identity = { true }) {
            asked = true
            Taken.Value(b2025)
        }
        assertNotNull(op)
        assertFalse("不查、不借用現在這張的", asked)
        val t = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(p, op!!, id = null, now = t))
        assertEquals(true to Taken.Null, AzuTakenKeep.peekForTest(p, t + 1, null))
        // 掃描後是 A 的 2025：寫回 NULL；掃描後本來就是 NULL：不用寫；不會寫成 0
        assertEquals(AzuTakenKeep.Action.WriteNull, AzuTakenKeep.decide(Taken.Null, Taken.Value(b2025)))
        assertEquals(AzuTakenKeep.Action.None, AzuTakenKeep.decide(Taken.Null, Taken.Null))
    }

    @Test
    fun revert_noRowAtBackup_neverBorrowsAnotherPhotosDate_andNeverWritesAnEmptyOne() {
        // azu27 第十輪（Codex 抽查 (a)）。備份時媒體庫沒有這一筆（照片那時放在隱藏資料夾）。第六輪跟 0 一樣放回 NULL：
        // 「不借用別張的日期」守住了，但取消隱藏、系統掃出日期之後復原，這張自己的日期也被寫成空的。換成更嚴的，兩條都要守：
        val dates = AzuOriginals.Dates(Taken.Absent, null, appKnown = true)
        // (1) 第六輪那個情境照舊：2025 年的 A 另存蓋過 B（確認不了現在的值是 B 自己的）。不借用 A 的 2025、也不寫成空的——
        //     Android 8～10 什麼都不登記、停手（原圖留著）；Android 11 以上本來就不寫，照做
        val covered = "/sdcard/DCIM/Z1.jpg"
        assertNull(AzuOriginals.keepForRevert(covered, dates, sdk = 28, identity = { false }) { Taken.Value(b2025) })
        assertNull(AzuOriginals.keepForRevert(covered, dates, sdk = 29, identity = { false }) { Taken.Value(b2025) })
        assertNull("沒給確認方式也一樣", AzuOriginals.keepForRevert(covered, dates, sdk = 28) { Taken.Value(b2025) })
        assertNull("沒有登記任何要放回的值（借來的、空的都沒有）", AzuTakenKeep.entryForTest(covered))
        assertNotNull(AzuOriginals.keepForRevert(covered, dates, sdk = 30, identity = { false }) { Taken.Value(b2025) })
        // (2) 一直是 B 自己（確認得了）：沿用現在查到的值——取消隱藏之後系統掃出來的 2020 年，復原後還是它，不會變成空的
        val own = "/sdcard/DCIM/Z2.jpg"
        var checked: Taken? = null
        val op = AzuOriginals.keepForRevert(own, dates, sdk = 28, identity = { checked = it; true }) { Taken.Value(a2020) }
        assertNotNull(op)
        assertEquals("確認的是現在查到的值", Taken.Value(a2020), checked)
        val t = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(own, op!!, id = null, now = t))
        assertEquals(true to Taken.Value(a2020), AzuTakenKeep.peekForTest(own, t + 1, null))
        assertEquals("掃描後系統重算成別的值：放回 2020", AzuTakenKeep.Action.Write(a2020), AzuTakenKeep.decide(Taken.Value(a2020), Taken.Value(a2020 + 8 * 3600_000L)))
        // 查不到現在的值：Android 8～10 停手
        assertNull(AzuOriginals.keepForRevert("/sdcard/DCIM/Z3.jpg", dates, sdk = 28, identity = { true }) { Taken.Failed })
    }

    @Test
    fun revert_unknownBackupValue_keepsTheCurrentValueOnlyWhenItIsThisPhotos() {
        // 不知道備份當下的值（舊版「-」、查詢失敗）：Android 8～10 要先核對現在的值是這張原圖自己的，對得上才保留；
        // 對不上（被別張蓋過）就停手（原圖留著、不寫任何日期）；查不到現在的值也停手
        val unknowns = listOf<Taken?>(null, Taken.Failed)
        unknowns.forEachIndexed { i, store ->
            val p = "/sdcard/DCIM/U$i.jpg"
            var checked: Taken? = null
            val op = AzuOriginals.keepForRevert(p, AzuOriginals.Dates(store, null, appKnown = false), sdk = 28, identity = { checked = it; true }) { Taken.Value(a2020) }
            assertNotNull("$store", op)
            assertEquals("$store：核對的是現在查到的值", Taken.Value(a2020), checked)
            val t = System.currentTimeMillis()
            assertTrue(AzuTakenKeep.commit(p, op!!, id = null, now = t))
            assertEquals(true to Taken.Value(a2020), AzuTakenKeep.peekForTest(p, t + 1, null))
            assertNull("$store：對不上就停手", AzuOriginals.keepForRevert(p, AzuOriginals.Dates(store, null, appKnown = false), sdk = 28, identity = { false }) { Taken.Value(b2025) })
            assertNull("$store：沒給核對方式也停手", AzuOriginals.keepForRevert(p, AzuOriginals.Dates(store, null, appKnown = false), sdk = 28) { Taken.Value(a2020) })
            assertNull("$store：Android 9 查不到現在的值就停手", AzuOriginals.keepForRevert(p, AzuOriginals.Dates(store, null, appKnown = false), sdk = 28, identity = { true }) { Taken.Failed })
            assertNotNull("Android 11 以上照做（本來就不寫）", AzuOriginals.keepForRevert(p, AzuOriginals.Dates(store, null, appKnown = false), sdk = 30) { Taken.Failed })
        }
        // 有記到值、NULL 的：放回記的值，不查現在的、也不用核對
        var asked = false
        assertNotNull(AzuOriginals.keepForRevert("/sdcard/DCIM/V.jpg", AzuOriginals.Dates(Taken.Value(a2020), null, appKnown = true), sdk = 28, identity = { asked = true; false }) { asked = true; Taken.Failed })
        assertNotNull(AzuOriginals.keepForRevert("/sdcard/DCIM/N.jpg", AzuOriginals.Dates(Taken.Null, null, appKnown = true), sdk = 28, identity = { asked = true; false }) { asked = true; Taken.Failed })
        assertFalse(asked)
    }

    @Test
    fun revertIdentity_isProvenByContent_notByHowCloseTheDatesAre() {
        // azu27 第七輪（Codex 第 11 項）。這裡原本是 sameAsBackup_tellsThisPhotosDateFromAnotherPhotos：釘住「拍攝日期接不接近」
        // 來認照片的規則（差 8 小時、差不到 1 天都算同一張；兩張都沒有 EXIF 也算）。那個規則本身就是問題——同一天拍的另一張
        // 蓋過來會被當成這張，復原時借用別張的日期。規則和那幾個函式（sameAsBackup、identityForRevert、ExifTaken）都拿掉了，
        // 測試換成更嚴的：只有內容雜湊接得上（備份時記的原圖 → App 最後寫進去的那一份 = 照片現在的內容）才在原位復原，
        // 日期完全不看。照情境跑的行為測試在 AzuRevertProofTest（Codex 第八節那兩個 P0）
        val original = AzuHash.Copied(4000L, "a".repeat(64))
        val edited = AzuHash.Copied(3000L, "b".repeat(64))
        // 同一天拍的另一張：大小都一樣，內容不同
        val other = AzuHash.Copied(3000L, "c".repeat(64))
        val marks = AzuOriginals.Marks(original, edited)
        assertEquals(AzuOriginals.Revert.InPlace, AzuOriginals.planRevert(marks, original, edited))
        // 舊規則會放行的（日期一樣、差 8 小時、差不到 1 天、兩張都沒有 EXIF）：現在這張不是 App 最後寫的那一份就不在原位復原
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), AzuOriginals.planRevert(marks, original, other))
        // 舊版留下的備份（沒有身分紀錄）、讀不到現在的內容、App 兩次寫入之間被改過：都證明不了
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.OLD_BACKUP), AzuOriginals.planRevert(null, original, edited))
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), AzuOriginals.planRevert(marks, original, null))
        assertEquals(AzuOriginals.Revert.SaveCopy(AzuOriginals.Unproven.CHANGED), AzuOriginals.planRevert(AzuOriginals.Marks(original, null), original, edited))
        // 留著的原圖讀不到、跟備份時記的不一樣：不復原
        assertEquals(AzuOriginals.Revert.BackupDamaged, AzuOriginals.planRevert(marks, null, edited))
        assertEquals(AzuOriginals.Revert.BackupDamaged, AzuOriginals.planRevert(marks, edited, edited))
        // 核對的函式根本拿不到日期：只收三份雜湊
        val orig = code("azu/AzuOriginals.kt")
        assertTrue(orig.contains("fun planRevert(marks: Marks?, backup: AzuHash.Copied?, current: AzuHash.Copied?): Revert = when {"))
        listOf("sameAsBackup", "identityForRevert", "ExifTaken", "SAME_PHOTO_WINDOW_MS").forEach { assertFalse(it, orig.contains(it)) }
        // 另存原圖那條（證明不了）不登記任何拍攝時間、不碰 App 日期表
        val copy = orig.substringAfter("is Revert.SaveCopy -> {").substringBefore("Revert.InPlace -> {")
        assertTrue(copy.contains("io.export(request)"))
        assertFalse(copy.contains("keepForRevert(") || copy.contains("AzuTakenKeep.") || copy.contains("restoreAppDate") || copy.contains("io.takenNow"))
    }

    @Test
    fun backupRecords_bothOrNeither() {
        // azu27 第五輪（Codex 第 7 項）：記日期、記備份檔名任何一筆沒寫成功都算備份失敗，兩筆都拿掉（原本不看 commit 的結果）
        class Store { val log = ArrayList<String>() }
        fun attempt(dates: () -> Boolean, name: () -> Boolean): Pair<Boolean, List<String>> {
            val st = Store()
            val ok = AzuOriginals.recordBoth(
                putDates = { st.log += "putDates"; dates() },
                putName = { st.log += "putName"; name() },
                removeName = { st.log += "removeName" },
                removeDates = { st.log += "removeDates" },
            )
            return ok to st.log
        }
        assertEquals(true to listOf("putDates", "putName"), attempt({ true }, { true }))
        assertEquals("日期沒記到：檔名不記、兩筆都拿掉", false to listOf("putDates", "removeName", "removeDates"), attempt({ false }, { true }))
        assertEquals(false to listOf("putDates", "putName", "removeName", "removeDates"), attempt({ true }, { false }))
        assertEquals("出錯也一樣", false to listOf("putDates", "removeName", "removeDates"), attempt({ throw IllegalStateException("disk") }, { true }))
        // 拿掉的時候出錯，另一筆照樣拿
        val log = ArrayList<String>()
        assertFalse(AzuOriginals.recordBoth({ true }, { false }, removeName = { throw IllegalStateException("x") }, removeDates = { log += "removeDates" }))
        assertEquals(listOf("removeDates"), log)
    }

    @Test
    fun backup_refusedWhenTheTargetsDateIsUnknownOnAndroid8To10() {
        // azu27 第五輪（Codex 第 7 項）：A 另存蓋掉 B，B 的拍攝時間查不到（重試過）：Android 8～10 不備份、不覆蓋
        assertFalse(AzuOriginals.mayBackup(AzuOriginals.Dates(Taken.Failed, null, appKnown = true), sdk = 28))
        assertFalse(AzuOriginals.mayBackup(AzuOriginals.Dates(Taken.Failed, null, appKnown = false), sdk = 29))
        assertTrue("Android 11 以上本來就不寫拍攝時間，照做", AzuOriginals.mayBackup(AzuOriginals.Dates(Taken.Failed, null, appKnown = true), sdk = 30))
        listOf(Taken.Value(a2020), Taken.Null, Taken.Zero, Taken.Absent).forEach {
            assertTrue("$it", AzuOriginals.mayBackup(AzuOriginals.Dates(it, null, appKnown = true), sdk = 28))
        }
        // 備份的流程：先查（readDates）、查不到就不複製；記日期、記檔名兩個 commit 都要成功，失敗兩筆都拿掉、備份檔刪掉
        val orig = code("azu/AzuOriginals.kt")
        val backup = orig.substringAfter("fun backupOrWhy(context: Context, path: String").substringBefore("\n    /**")
        assertTrue(backup.indexOf("if (!mayBackup(dates, sdk)) return Backup.DATE_UNKNOWN") in 0 until backup.indexOf("copyOriginal("))
        assertTrue(backup.indexOf("val ok = recordBoth(") in 0 until backup.indexOf("dst.delete()"))
        assertTrue(backup.indexOf("dst.delete()") < backup.indexOf("changed()"))
        assertTrue(backup.contains("Dates(Taken.Failed, null, appKnown = false)"))
        // 編輯器「儲存」不再先備份（備份在 saveBitmapToPath 檢查完才做）
        val edit = code("activities/EditActivity.kt")
        val overwrite = edit.substringAfter("private fun saveBitmap(overwrite: Boolean").substringBefore("\n    private fun ")
        assertFalse(overwrite.contains("AzuOriginals.backup"))
        // 旋轉、縮小、編輯器：查不到拍攝時間跟備份失敗分開提示
        val act = code("extensions/Activity.kt")
        assertTrue(act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ").contains("AzuOriginals.Backup.DATE_UNKNOWN"))
        assertTrue(act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ").contains("AzuOriginals.Backup.DATE_UNKNOWN"))
        assertTrue(edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun ").contains("AzuOriginals.Backup.DATE_UNKNOWN ->"))
    }

    @Test
    fun revert_oldBackupWithoutDates_keepsTheCurrentValue_orStopsOnAndroid8To10() {
        val p = "/sdcard/DCIM/A.jpg"
        // azu27 第六輪（Codex 第 11 項）：核對得上是這張原圖的才保留現在的值
        val op = AzuOriginals.keepForRevert(p, null, sdk = 28, identity = { it == Taken.Value(a2020) }) { Taken.Value(a2020) }!!
        val t = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(p, op, id = null, now = t))
        assertEquals(true to Taken.Value(a2020), AzuTakenKeep.peekForTest(p, t + 1, null))
        assertNull("被別張蓋過（核對不上）就停手", AzuOriginals.keepForRevert(p, null, sdk = 28, identity = { it == Taken.Value(a2020) }) { Taken.Value(b2025) })
        // 查不到現在的值：Android 8～10 停手，Android 11 以上照做（本來就不寫）
        assertNull(AzuOriginals.keepForRevert(p, null, sdk = 29, identity = { true }) { Taken.Failed })
        assertNotNull(AzuOriginals.keepForRevert(p, null, sdk = 30) { Taken.Failed })
    }

    @Test
    fun revertFlowUsesTheBackupDates() {
        // azu27 第七輪（Codex 第 11、16 項）：復原的流程從看圖頁搬進 AzuOriginals.revert（不碰畫面，照情境跑的行為測試在
        // AzuRevertProofTest，比只看原始碼的順序嚴）。這裡照新的位置釘住順序和接線：讀備份記的日期、登記在寫之前；
        // 查不到就停手（不寫）；寫好了才 commit、放回 App 日期表；看圖頁給它的就是備份時記的日期
        val orig = code("azu/AzuOriginals.kt")
        val revert = orig.substringAfter("fun revert(path: String, backup: File, confirmed: Revert, io: RevertIo): Reverted = AzuPhotoOp.run(path) {")
            .substringBefore("\n    /** 復原完成後呼叫")
        assertTrue(revert.length > 200)
        val inPlace = revert.substringAfter("Revert.InPlace -> {")
        val write = inPlace.indexOf("io.write(backup, File(path), stamp, expect)")
        assertTrue(inPlace.indexOf("val dates = io.dates()") in 0 until write)
        // azu27 第十輪（Codex 抽查 (a)）：原本釘的是 identity = { true }（現在的值一律當成這張自己的）；
        // 換成要身分紀錄說「App 沒把別張的內容寫進過這個路徑」才算
        assertTrue(inPlace.indexOf("val ownDate = marks?.own == true") in 0 until write)
        assertTrue(inPlace.indexOf("keepForRevert(path, dates, io.sdk, identity = { ownDate }, current = io.takenNow) ?: return@run Reverted.DateUnsure") in 0 until write)
        assertFalse(orig.contains("identity = { true }"))
        val ok = inPlace.substringAfter("AzuSafeWrite.Result.OK -> {").substringBefore("}")
        assertTrue(ok.indexOf("AzuTakenKeep.commit(path, takenOp)") in 0 until ok.indexOf("io.restoreAppDate(dates)"))
        val pager = code("activities/ViewPagerActivity.kt")
        val confirmed = pager.substringAfter("private fun azuRevertConfirmed(").substringBefore("\n    private fun ")
        assertTrue(confirmed.contains("dates = { AzuOriginals.datesFor(this, backup) },"))
        assertTrue(confirmed.contains("takenNow = { org.fossify.commons.helpers.AzuTakenKeep.before(this, path) },"))
        assertTrue(confirmed.contains("restoreAppDate = { dates -> AzuOriginals.restoreAppDate(this, path, dates) },"))
        // 停手時說清楚是拍攝日期確認不了（原本借用「讀不到原本的拍攝日期」那句）。
        // azu27 第十一輪（Codex 抽查 (a)）：原本釘的是「只跳這一句提示就結束」。換成更嚴的：同一句原因照樣要說，
        // 而且要接著問要不要把原圖另存一份（問句、另存的細節釘在 AzuRevertRound11Test）
        assertTrue(confirmed.contains("AzuOriginals.Reverted.DateUnsure -> azuOfferOriginalCopy(path)"))
        val offer = pager.substringAfter("private fun azuOfferOriginalCopy(path: String) {").substringBefore("\n    /**")
        assertTrue(offer.indexOf("getString(R.string.azu_revert_date_unsure),") in 0 until offer.indexOf("ConfirmationDialog("))
        // 舊的 start(path)、看圖頁自己寫回、靠日期認照片的寫法都不再用
        val flow = pager.substringAfter("private fun azuRevertOriginal() {").substringBefore("\n    override fun onActivityResult(")
        assertTrue(flow.length > 200)
        assertFalse(flow.contains("AzuTakenKeep.start(this, path)"))
        assertFalse(flow.contains("identityForRevert") || flow.contains("AzuOriginals.writeBack(") || flow.contains("AzuOriginals.keepForRevert("))
        // 直接寫回（azu27 第六輪：原本的 azuRevertBySafWrite 併進 azuRevertDirect）：寫成功才 commit、放回 App 日期表
        val direct = pager.substringAfter("private fun azuRevertDirect(").substringBefore("\n    override fun ")
        assertTrue(direct.indexOf("if (!r.ok) {") in 0 until direct.indexOf("AzuTakenKeep.commit(path, takenOp)"))
        assertTrue(direct.indexOf("AzuTakenKeep.commit(path, takenOp)") in 0 until direct.indexOf("AzuOriginals.restoreAppDate(this, path, dates)"))
        // 備份時記、刪備份時一起清
        val backup = orig.substringAfter("fun backupOrWhy(context: Context, path: String").substringBefore("\n    /**")
        assertTrue(backup.indexOf("readDates()") in 0 until backup.indexOf("copyOriginal("))
        assertTrue(backup.contains("datesPrefs(context).edit().putString(dst.name, encodeDates(dates)).commit()"))
        assertTrue(orig.substringAfter("fun forget(context: Context, path: String)").substringBefore("\n    /**").contains("datesPrefs(context).edit().remove(b.name).commit()"))
        assertTrue(orig.substringAfter("fun cleanup(context: Context)").substringBefore("\n    /**").contains("if (it !in kept) { datesEditor.remove(it)"))
        assertTrue(orig.substringAfter("fun clearAll(context: Context)").contains("datesPrefs(context).edit().clear().commit()"))
        // 手動修正拍攝日期後，備份時記的日期作廢。azu27 第六輪（Codex 第 12 項）：只對真的修好的、寫進日期表之後才作廢
        val act = code("extensions/Activity.kt")
        val fixFn = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("\n/** Azu 相簿：[onFailure]")
        assertFalse(fixFn.substringBefore("for (path in paths)").contains("forgetDates("))
        assertEquals(1, Regex("""AzuOriginals\.forgetDates\(""").findAll(fixFn).count())
        assertTrue(fixFn.indexOf("dateTakensDB.insertAll(dateTakens)") in 0 until fixFn.indexOf("AzuOriginals.forgetDates(this, dateTakens.map { it.fullPath })"))
    }

    // ---------------- Codex 第 2 項：手動修正在 Android 11 以上不送出 ----------------

    @Test
    fun manualFixOnAndroid11SaysOnlyTheAppsDatesChanged() {
        // azu27 第五輪（Claude 第 6 項）：Android 11 以上只改了 App 自己的日期表，不能說「日期修復完成」讓人以為照片本身改好了
        val act = code("extensions/Activity.kt")
        val fix = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("\n/** Azu 相簿：[onFailure]")
        val done = fix.substringAfter("if (showToasts) {\n                        // azu27 第五輪").substringBefore("\n                    }")
        assertTrue(done.indexOf("writeStore -> toast(R.string.dates_fixed_successfully)") in 0 until done.indexOf("else -> toast(R.string.azu_dates_fixed_app_only"))
        val zh = File(root.parentFile!!.parentFile!!.parentFile!!.parentFile!!, "res/values-zh-rTW/azu_strings.xml").readText()
        assertTrue(zh.contains("其他 App 看到的不變"))
    }

    @Test
    fun manualFixDoesNotSendMediaStoreWritesOnAndroid11() {
        val act = code("extensions/Activity.kt")
        val fix = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("\n/** Azu 相簿：[onFailure]")
        assertTrue(fix.contains("val writeStore = org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken()"))
        // azu27 第十二輪（Codex 抽查 A4）：媒體庫改成一張一張寫（才知道哪一張真的改到），不再 50 筆一批送出。
        // 原本這裡釘的是「建立更新、送出批次都在 if (writeStore) 裡面」。換成更嚴的：整個函式只有一個地方寫媒體庫的拍攝時間
        // （store），它只從 writeStore 把關的那一個入口交出去（Android 11 以上交出去的是 null，AzuDateTaken.fixOne 就不會叫它；
        // 行為測試在 AzuRound12Test），批次的寫法整個不准再出現
        assertEquals(1, Regex("""Images\.Media\.DATE_TAKEN""").findAll(fix).count())
        assertEquals(1, Regex("""contentResolver\.update\(""").findAll(fix).count())
        assertTrue(fix.contains("val values = ContentValues().apply { put(Images.Media.DATE_TAKEN, taken) }"))
        assertEquals(2, Regex("""\bstore\b""").findAll(fix.replace(Regex("""//.*"""), "")).count())
        assertTrue(fix.contains("writeStore = store.takeIf { writeStore },"))
        assertFalse(fix.contains("applyBatch") || act.contains("ContentProviderOperation"))
        // App 自己的日期表照樣更新（相簿顯示、排序用）
        assertTrue(fix.contains("writeApp = { taken -> mediaDB.updateFavoriteDateTaken(path, taken) },"))
        assertTrue(fix.contains("dateTakensDB.insertAll(dateTakens)"))
    }

    // ---------------- Codex 第 7 項：Android 8～10 查不到就停手 ----------------

    @Test
    fun unknownOldDateStopsTheseFlowsOnAndroid8To10() {
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(rotate.contains("AzuTakenKeep.startOrNull(this, newPath"))
        assertFalse(rotate.contains("AzuTakenKeep.start(this"))
        assertTrue(rotate.indexOf("if (takenOp == null) {") in 0 until rotate.indexOf("AzuOriginals.backupOrWhy("))
        val exif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        assertTrue(exif.contains("AzuTakenKeep.startOrNull(this, path) ?: return false"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.contains("AzuTakenKeep.startOrNull(this, newPath"))
        assertTrue(resize.indexOf("if (takenOp == null) {") in 0 until resize.indexOf("AzuOriginals.backupOrWhy("))
        // 丟進回收桶：每一張先看，查不到的不丟（原檔不動），最後跳提示
        val trash = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\nfun ")
        val loop = trash.substringAfter("for (source in paths) {")
        assertTrue(loop.indexOf("AzuTakenKeep.mustStop(takenBefore.taken(source))") in 0 until loop.indexOf("AzuTrashLock.withLock"))
        assertTrue(loop.indexOf("unknownTaken++") in 0 until loop.indexOf("AzuTrashLock.withLock"))
        // azu27 第五輪：跟其他沒丟成的原因合成一句提示（數字見 AzuTrashBatchTest）
        val msg = act.substringAfter("private fun android.content.Context.azuTrashKeptMessage(").substringBefore("\n}\n")
        assertTrue(msg.contains("R.string.azu_bin_reason_taken, s.unknownTaken"))
        // 編輯器：先查、查不到就不存（也不先備份）
        val edit = code("activities/EditActivity.kt")
        val save = edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun ")
        assertTrue(save.indexOf("AzuTakenKeep.mustStop(snap.store)") in 0 until save.indexOf("AzuOriginals.backupOrWhy("))
        // 用網址查的也重試
        val keep = code("azu/AzuDateTakenKeep.kt")
        assertTrue(keep.substringAfter("private fun queryUri(").contains("AzuTakenKeep.retry(AzuTakenKeep.QUERY_TRIES)"))
    }

    // ---------------- Codex 第 15 項：旋轉、縮小另存 ----------------

    @Test
    fun rotateAndResizeSaveAsFollowTheSourceAppDate() {
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        // 寫檔前讀原圖的 App 日期紀錄，寫好（commit）之後換掉目的路徑以前那張的
        assertTrue(rotate.indexOf("AzuDateTakenKeep.appTakenOf(this, oldPath)") in 0 until rotate.indexOf("AzuSafeWrite.replace("))
        assertTrue(rotate.indexOf("AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp)") > rotate.indexOf("AzuTakenKeep.commit(newPath, takenOp)"))
        assertTrue(rotate.indexOf("AzuDateTakenKeep.afterSaveAs(") < rotate.indexOf("rescanPaths(arrayListOf(newPath))"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.indexOf("AzuDateTakenKeep.appTakenOf(this, oldPath)") in 0 until resize.indexOf("AzuSafeWrite.replace("))
        val done = resize.substringAfter("val done: (Boolean) -> Unit = { ok ->").substringBefore("\n    }\n")
        assertTrue(done.indexOf("AzuTakenKeep.commit(newPath, takenOp)") < done.indexOf("AzuDateTakenKeep.afterSaveAs(this, oldPath, newPath, sourceApp)"))
        // afterSaveAs 跟編輯器同一個規則：原地的不動，另存的來源有就抄、沒有就刪
        val keep = code("azu/AzuDateTakenKeep.kt")
        val fn = keep.substringAfter("fun afterSaveAs(").substringBefore("\n    }")
        assertTrue(fn.contains("if (same) return"))
        assertTrue(fn.contains("applyAppEntry(context, targetPath, appEntryFor(sourceApp, sameFile = false))"))
    }

    // ---------------- Codex 第 12 項：原檔沒刪掉的只算複製 ----------------

    @Test
    fun splitKept_keptSourcesCountAsCopies() {
        val results = listOf("/sdcard/Download/a.jpg" to "/sdcard/DCIM/a.jpg", "/sdcard/Download/b.jpg" to "/sdcard/DCIM/b(1).jpg", "/sdcard/Download/c.jpg" to "/sdcard/DCIM/c.jpg")
        val (moved, copied) = AzuDateTakenKeep.splitKept(results, setOf("/sdcard/Download/b.jpg"))
        assertEquals(listOf(results[0], results[2]), moved)
        assertEquals(listOf(results[1]), copied)
        // 全部按取消：沒有一張算搬走
        val (none, all) = AzuDateTakenKeep.splitKept(results, results.map { it.first }.toSet())
        assertTrue(none.isEmpty())
        assertEquals(results, all)
        // 沒有原檔還在的（含複製）：照舊
        assertEquals(results to emptyList<Pair<String, String>>(), AzuDateTakenKeep.splitKept(results, emptySet()))
    }

    // ---------------- Claude 第 1 項：搬移前先讀好來源的 App 日期 ----------------

    @Test
    fun pickAppDates_matchesPathsIgnoringCase() {
        fun row(path: String, taken: Long) = DateTaken(null, path, path.substringAfterLast('/'), path.substringBeforeLast('/'), taken, 0, 0L)
        val rows = mapOf(
            "/sdcard/DCIM" to listOf(row("/sdcard/DCIM/A.jpg", a2020), row("/sdcard/DCIM/Zero.jpg", 0L)),
            "/sdcard/Other" to emptyList(),
        )
        val got = AzuDateTakenKeep.pickAppDates(listOf("/sdcard/DCIM/a.JPG", "/sdcard/DCIM/B.jpg", "/sdcard/DCIM/Zero.jpg", "/sdcard/Other/C.jpg"), rows)
        assertEquals(a2020, got["/sdcard/DCIM/a.JPG"])
        // 沒有紀錄（或是 0）的也放進去（值是 null）：表示「動作前確定沒有」，做完要刪掉目的路徑的舊紀錄
        assertTrue(got.containsKey("/sdcard/DCIM/B.jpg"))
        assertNull(got["/sdcard/DCIM/B.jpg"])
        assertNull(got["/sdcard/DCIM/Zero.jpg"])
        assertTrue(got.containsKey("/sdcard/Other/C.jpg"))
        assertEquals(4, got.size)
        // 一個資料夾查一次（不是一張查一次）
        val keep = code("azu/AzuDateTakenKeep.kt")
        val read = keep.substringAfter("fun readAppDates(").substringBefore("\n    /**")
        assertTrue(read.contains(".distinct().forEach { folder -> rows[folder] = context.dateTakensDB.getDateTakensFromPath(folder) }"))
        assertFalse(read.contains("getDateTakenOf("))
    }
}
