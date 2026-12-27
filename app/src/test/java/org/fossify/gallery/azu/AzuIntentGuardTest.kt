package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 紅隊 12/25 第 3 項：別的 App 不能指定寫到哪裡；相簿自己的分享網址要認得出指到哪個檔 */
class AzuIntentGuardTest {
    private val own = "com.azucat.gallery"

    @Test
    fun fileOutputFromOtherAppsIsRefused() {
        assertFalse(AzuIntentGuard.outputAllowed("file", null, own, grantedByCaller = true))
        assertFalse(AzuIntentGuard.outputAllowed(null, null, own, grantedByCaller = false))
    }

    @Test
    fun ownProviderOutputIsRefused() {
        assertFalse(AzuIntentGuard.outputAllowed("content", "com.azucat.gallery.provider", own, grantedByCaller = true))
        assertFalse(AzuIntentGuard.outputAllowed("content", "com.azucat.gallery.debug.provider", "com.azucat.gallery.debug", grantedByCaller = true))
    }

    @Test
    fun systemStorageNeedsCallersOwnGrant() {
        assertFalse(AzuIntentGuard.outputAllowed("content", "media", own, grantedByCaller = false))
        assertFalse(AzuIntentGuard.outputAllowed("content", "com.android.externalstorage.documents", own, grantedByCaller = false))
        assertTrue(AzuIntentGuard.outputAllowed("content", "media", own, grantedByCaller = true))
    }

    @Test
    fun callersOwnProviderIsTheNormalCropCase() {
        assertTrue(AzuIntentGuard.outputAllowed("content", "com.example.contacts.fileprovider", own, grantedByCaller = false))
        // 名字開頭剛好一樣、但不是相簿自己的
        assertTrue(AzuIntentGuard.outputAllowed("content", "com.azucat.galleryx.provider", own, grantedByCaller = false))
    }

    @Test
    fun ownProviderUriMapsToBothPossibleRoots() {
        val paths = AzuIntentGuard.ownProviderPaths(
            "com.azucat.gallery.provider",
            "/external_files/storage/emulated/0/Pictures/鎖測試/a.jpg",
            "com.azucat.gallery.provider"
        )
        assertEquals(
            listOf("/storage/emulated/0/Pictures/鎖測試/a.jpg", "/storage/emulated/0/storage/emulated/0/Pictures/鎖測試/a.jpg"),
            paths
        )
        assertTrue(
            AzuIntentGuard.ownProviderPaths("com.azucat.gallery.provider", "/external_files/Pictures/鎖測試/a.jpg", "com.azucat.gallery.provider")
                .contains("/storage/emulated/0/Pictures/鎖測試/a.jpg")
        )
    }

    @Test
    fun otherProvidersAreNotDecoded() {
        assertTrue(AzuIntentGuard.ownProviderPaths("com.example.provider", "/external_files/a.jpg", "com.azucat.gallery.provider").isEmpty())
        assertTrue(AzuIntentGuard.ownProviderPaths("com.azucat.gallery.provider", "/external_files", "com.azucat.gallery.provider").isEmpty())
        assertTrue(AzuIntentGuard.ownProviderPaths(null, "/x/a.jpg", "com.azucat.gallery.provider").isEmpty())
    }

    @Test
    fun cropWithoutOrWithUnsafeOutputIsRefused() {
        // Codex 審查 12/25 第 4 項：沒指定輸出位置的裁切不准退回去蓋掉來源圖
        assertEquals(AzuIntentGuard.CropOutcome.REFUSE_MISSING, AzuIntentGuard.cropOutcome(isCrop = true, hasOutput = false, outputUsable = false))
        assertEquals(AzuIntentGuard.CropOutcome.REFUSE_UNSAFE, AzuIntentGuard.cropOutcome(isCrop = true, hasOutput = true, outputUsable = false))
        assertEquals(AzuIntentGuard.CropOutcome.CONTINUE, AzuIntentGuard.cropOutcome(isCrop = true, hasOutput = true, outputUsable = true))
        assertEquals(AzuIntentGuard.CropOutcome.CONTINUE, AzuIntentGuard.cropOutcome(isCrop = false, hasOutput = false, outputUsable = false))
    }

    @Test
    fun overwriteNeedsDatesKept() {
        // Codex 審查 12/25 第 5 項：EXIF 讀失敗或日期抄不過去，不准寫
        assertFalse(AzuIntentGuard.mayWrite(mustKeepDates = true, exifReadFailed = true, datesVerified = true))
        assertFalse(AzuIntentGuard.mayWrite(mustKeepDates = true, exifReadFailed = false, datesVerified = false))
        assertTrue(AzuIntentGuard.mayWrite(mustKeepDates = true, exifReadFailed = false, datesVerified = true))
        // 只有裁切給別的 App（不是照片本身）不管日期
        assertTrue(AzuIntentGuard.mayWrite(mustKeepDates = false, exifReadFailed = true, datesVerified = false))
    }

    @Test
    fun saveAsCopyAlsoNeedsDatesKept() {
        // azu27 審查（Codex 第 6 項）：另存新檔也要保住拍攝日期：判斷看「是不是裁切給別的 App」，不再看「目標檔在不在」
        val root = listOf(java.io.File("src/main/kotlin/org/fossify/gallery"), java.io.File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
        val edit = java.io.File(root, "activities/EditActivity.kt").readText().replace("\r\n", "\n")
        val save = edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun ")
        assertTrue(save.contains("AzuIntentGuard.mayWrite(!isCropIntent, azuExifReadFailed, datesVerified = true)"))
        assertTrue(save.contains("azuEncodeWithExif(mustKeepDates = !isCropIntent, overwritingSource = overwritingSource)"))
        assertFalse(save.contains("mayWrite(file.exists()"))
        assertFalse(save.contains("mustKeepDates = file.exists()"))
        // 主要的寫法（暫存檔再換上）抄 EXIF 失敗就整個不寫（prepare 回傳 false）
        assertTrue(save.contains("AzuSafeWrite.replace(file, prepare = { tmp -> AzuKeepDates.writeExif(this, oldExif, tmp.path) }, newFileTime = job.newFileTime, stamp = job.stamp)"))
    }

    @Test
    fun reportedPathsTrustedOnlyFromSystemProviders() {
        // Codex 審查 12/25 第 3 項：別人的提供者報的實際路徑不直接拿來開檔
        assertTrue(AzuIntentGuard.trustsReportedPath("file", null))
        assertTrue(AzuIntentGuard.trustsReportedPath("content", "media"))
        assertTrue(AzuIntentGuard.trustsReportedPath("content", "com.android.externalstorage.documents"))
        assertFalse(AzuIntentGuard.trustsReportedPath("content", "com.evil.provider"))
        assertFalse(AzuIntentGuard.trustsReportedPath("content", null))
        assertTrue(AzuIntentGuard.inSharedStorage("/sdcard/Download/a.cbz"))
        assertTrue(AzuIntentGuard.inSharedStorage("/storage/1234-ABCD/a.cbz"))
        assertFalse(AzuIntentGuard.inSharedStorage("/data/user/0/com.azucat.gallery/files/x.zip"))
        assertFalse(AzuIntentGuard.inSharedStorage("/proc/self/fd/3"))
        assertFalse(AzuIntentGuard.inSharedStorage("/storage/emulated"))
        assertFalse(AzuIntentGuard.inSharedStorage(null))
    }

    @Test
    fun userPrefixedOutputsAreRefused() {
        // Codex 複審 12/25 第 3 項：10@media、0@相簿自己的提供者比對不到名單，原本會直接放行
        assertFalse(AzuIntentGuard.outputAllowed("content", "10@media", own, grantedByCaller = false))
        assertFalse(AzuIntentGuard.outputAllowed("content", "0@media", own, grantedByCaller = true))
        assertFalse(AzuIntentGuard.outputAllowed("content", "0@com.azucat.gallery.provider", own, grantedByCaller = true))
        assertFalse(AzuIntentGuard.outputAllowed("content", "0@com.other.app.fileprovider", own, grantedByCaller = true))
        assertTrue(AzuIntentGuard.outputAllowed("content", "com.other.app.fileprovider", own, grantedByCaller = false))
        // 來源網址帶使用者編號也認得出是相簿自己的（才會查上鎖、拒絕私人資料夾）
        assertEquals(
            listOf("/Pictures/a.jpg", "/storage/emulated/0/Pictures/a.jpg"),
            AzuIntentGuard.ownProviderPaths("0@com.azucat.gallery.provider", "/root/Pictures/a.jpg", "com.azucat.gallery.provider")
        )
        assertEquals("media", AzuIntentGuard.bareAuthority("10@media"))
        assertFalse(AzuIntentGuard.trustsReportedPath("content", "0@media"))
    }

    @Test
    fun cropIsRecognisedByActionOrEitherExtraType() {
        // Codex 複審 12/25 第 2 項
        assertTrue(AzuIntentGuard.isCropRequest("com.android.camera.action.CROP", null))
        assertTrue(AzuIntentGuard.isCropRequest("com.android.camera.action.CROP", "false"))
        assertTrue(AzuIntentGuard.isCropRequest("android.intent.action.EDIT", true))
        assertTrue(AzuIntentGuard.isCropRequest("android.intent.action.EDIT", "true"))
        assertTrue(AzuIntentGuard.isCropRequest(null, "TRUE"))
        assertFalse(AzuIntentGuard.isCropRequest("android.intent.action.EDIT", null))
        assertFalse(AzuIntentGuard.isCropRequest("android.intent.action.EDIT", false))
        assertFalse(AzuIntentGuard.isCropRequest("android.intent.action.EDIT", "false"))
    }

    @Test
    fun outputThatIsTheSourceIsRefused() {
        // Codex 複審 12/25 第 1 項：同一個網址同時當來源和輸出，原本會用 wt 蓋掉原圖
        val src = AzuIntentGuard.uriKey("content", "media", "/external/images/media/42")
        val reg = AzuIntentGuard.FileIdentity(66L, 1234L, true)
        val other = AzuIntentGuard.FileIdentity(66L, 9999L, true)
        // 網址一樣（含大小寫、使用者編號不同寫法）
        assertTrue(AzuIntentGuard.mayBeSameFile(src, AzuIntentGuard.uriKey("CONTENT", "0@Media", "/external/images/media/42"), null, null, reg, other))
        // 實際路徑一樣（換寫法）
        assertTrue(AzuIntentGuard.mayBeSameFile(src, "content://x/1", "/storage/emulated/0/DCIM/a.jpg", "/sdcard/DCIM/a.jpg", reg, other))
        // 網址不同但背後是同一個檔
        assertTrue(AzuIntentGuard.mayBeSameFile(src, "content://com.other.app.fileprovider/out.jpg", null, null, reg, AzuIntentGuard.FileIdentity(66L, 1234L, true)))
        // 判斷不出來：輸出打不開、或不是一般檔案
        assertTrue(AzuIntentGuard.mayBeSameFile(src, "content://com.other.app.fileprovider/out.jpg", null, null, reg, null))
        assertTrue(AzuIntentGuard.mayBeSameFile(src, "content://com.other.app.fileprovider/out.jpg", null, null, reg, AzuIntentGuard.FileIdentity(12L, 5L, false)))
        // 確定是不同的檔才寫
        assertFalse(AzuIntentGuard.mayBeSameFile(src, "content://com.other.app.fileprovider/out.jpg", "/storage/emulated/0/DCIM/a.jpg", null, reg, other))
        assertFalse(AzuIntentGuard.mayBeSameFile(src, "content://com.other.app.fileprovider/out.jpg", null, null, reg, AzuIntentGuard.FileIdentity(67L, 1234L, true)))
    }

    // ---------------- azu27 第七輪（Codex 第 15 項）：別的 App 指定的輸出位置，已經有內容的不能再排除在規則外 ----------------

    @Test
    fun outputThatCannotBeSeen_isNotTreatedAsEmpty() {
        // 讀的時候說「檔案不存在」之後查資料列：只有查得到這一筆、大小確定是 0 才算沒有內容（可以當新檔寫）
        val none = AzuSafeWrite.Presence.NONE
        val unknown = AzuSafeWrite.Presence.UNKNOWN
        assertEquals(none, AzuIntentGuard.presenceWhenMissing(rowFound = true, size = 0L))
        // 查不到資料列（原本當成沒有內容）、查詢失敗、沒有大小欄位、大小不是 0：都看不出來——不寫
        assertEquals(unknown, AzuIntentGuard.presenceWhenMissing(rowFound = false, size = null))
        assertEquals(unknown, AzuIntentGuard.presenceWhenMissing(rowFound = false, size = 0L))
        assertEquals(unknown, AzuIntentGuard.presenceWhenMissing(rowFound = null, size = null))
        assertEquals(unknown, AzuIntentGuard.presenceWhenMissing(rowFound = null, size = 0L))
        assertEquals(unknown, AzuIntentGuard.presenceWhenMissing(rowFound = true, size = null))
        assertEquals(unknown, AzuIntentGuard.presenceWhenMissing(rowFound = true, size = 1L))
        assertEquals(unknown, AzuIntentGuard.presenceWhenMissing(rowFound = true, size = -1L))
        // 編輯頁真的照這個用（原本查不到資料列回傳「沒有內容」）
        val root = listOf(java.io.File("src/main/kotlin/org/fossify/gallery"), java.io.File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
        val edit = java.io.File(root, "activities/EditActivity.kt").readText().replace("\r\n", "\n")
        val presenceFn = edit.substringAfter("private fun azuUriPresence(uri: Uri)").substringBefore("\n    /**")
        assertTrue(presenceFn.contains("AzuIntentGuard.presenceWhenMissing(found, if (found && i >= 0 && !c.isNull(i)) c.getLong(i) else null)"))
        assertTrue(presenceFn.contains("?: org.fossify.gallery.azu.AzuIntentGuard.presenceWhenMissing(null, null)"))
        assertFalse(presenceFn.contains("!c.moveToFirst() -> AzuSafeWrite.Presence.NONE"))
        assertFalse(presenceFn.contains("else -> AzuSafeWrite.Presence.NONE"))
    }

    @Test
    fun outputThatGotContentAfterTheFirstLook_isUnknownInsideTheWriteLock() {
        val has = AzuSafeWrite.Presence.HAS
        val none = AzuSafeWrite.Presence.NONE
        val unknown = AzuSafeWrite.Presence.UNKNOWN
        assertEquals(has, AzuIntentGuard.presenceInLock(has, has))
        assertEquals(none, AzuIntentGuard.presenceInLock(none, none))
        // 當初照「新檔」準備的（沒核對 EXIF 日期、沒有時間規則），進了寫入鎖卻已經有內容：不寫
        assertEquals(unknown, AzuIntentGuard.presenceInLock(none, has))
        assertEquals(unknown, AzuIntentGuard.presenceInLock(unknown, has))
        // 當初有內容、現在沒了：規則是照比較嚴的那邊準備的，照現在看到的寫；看不出來的照樣看不出來
        assertEquals(none, AzuIntentGuard.presenceInLock(has, none))
        assertEquals(unknown, AzuIntentGuard.presenceInLock(has, unknown))
        assertEquals(unknown, AzuIntentGuard.presenceInLock(none, unknown))
    }

    @Test
    fun outputRules_existingContentIsNeverExempt() {
        fun rules(isCropCommit: Boolean, toSource: Boolean, hasContent: Boolean) = AzuIntentGuard.outputRules(isCropCommit, toSource, hasContent)
        // 裁切給別的 App、對方給的是空白的新文件：照舊（不要求 EXIF 日期、沒有時間規則）
        assertEquals(AzuIntentGuard.OutputRules(mustKeepDates = false, timeRule = false, mustKnowTime = false), rules(true, false, false))
        // 裁切給別的 App、輸出位置已經有內容（原本一律不管）：EXIF 日期抄不進去不寫、時間照規則、讀不到寫入前的時間不寫
        assertEquals(AzuIntentGuard.OutputRules(mustKeepDates = true, timeRule = true, mustKnowTime = true), rules(true, false, true))
        // 存回正在編輯的那一張：日期要守、時間照規則；讀不到修改時間照舊寫（已知限制，見決策紀錄）
        assertEquals(AzuIntentGuard.OutputRules(mustKeepDates = true, timeRule = true, mustKnowTime = false), rules(false, true, true))
        // 不是裁切、存到別的網址
        assertEquals(AzuIntentGuard.OutputRules(mustKeepDates = true, timeRule = false, mustKnowTime = false), rules(false, false, false))
        assertEquals(AzuIntentGuard.OutputRules(mustKeepDates = true, timeRule = true, mustKnowTime = true), rules(false, false, true))
        // 編輯頁存回網址的順序：先看有沒有內容（看不出來就不寫）→ 照有沒有內容決定規則 → 壓圖、抄 EXIF 照規則 → 進寫入鎖再看一次
        val root = listOf(java.io.File("src/main/kotlin/org/fossify/gallery"), java.io.File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
        val edit = java.io.File(root, "activities/EditActivity.kt").readText().replace("\r\n", "\n")
        val toUri = edit.substringAfter("private fun saveBitmapToContentUri(").substringBefore("\n    private fun ")
        val look = toUri.indexOf("val presence = if (uri == azuSourceUri) AzuSafeWrite.Presence.HAS else azuUriPresence(uri)")
        val stop = toUri.indexOf(
            "if (presence == AzuSafeWrite.Presence.UNKNOWN) {\n                    toast(R.string.azu_direct_unknown_target, android.widget.Toast.LENGTH_LONG)\n" +
                "                    return@ensureBackgroundThread"
        )
        val decide = toUri.indexOf("val rules = org.fossify.gallery.azu.AzuIntentGuard.outputRules(isCropCommit, toSource, presence == AzuSafeWrite.Presence.HAS)")
        val encode = toUri.indexOf("azuEncodeWithExif(mustKeepDates = rules.mustKeepDates, overwritingSource = uri == azuSourceUri)")
        val write = toUri.indexOf("AzuSafeWrite.direct(target,")
        assertTrue("$look $stop $decide $encode $write", look in 0 until stop && stop < decide && decide < encode && encode < write)
        assertTrue(toUri.contains("else org.fossify.gallery.azu.AzuIntentGuard.presenceInLock(presence, azuUriPresence(uri))"))
        assertTrue(toUri.contains("timeRule = rules.timeRule,\n                    mustKnowTime = rules.mustKnowTime,"))
        assertFalse("別的 App 指定的輸出不再一律不管日期", toUri.contains("mustKeepDates = !isCropCommit"))
        assertFalse("時間規則不再只看是不是存回原圖", toUri.contains("timeRule = toSource,"))
    }

    // ================================================================ azu27 第十一輪（Codex 抽查 A-3）：存回網址時，內容的拍攝時間照來源那張

    private val taken = org.fossify.commons.helpers.AzuTakenKeep.Taken.Value(1684030830000L)
    private val a = "/sdcard/DCIM/a.jpg"
    private val b = "/sdcard/DCIM/b.jpg"

    @Test
    fun sourcePathFor_theEditedPhotoWithARealPath_isThatPath() {
        assertEquals(a, AzuIntentGuard.sourcePathFor("file", a, null, outputIsSource = false, outputPath = b))
        assertEquals(a, AzuIntentGuard.sourcePathFor("file", a, null, outputIsSource = true, outputPath = null))
    }

    @Test
    fun sourcePathFor_aLibraryAddressThatResolves_isTheResolvedPath_notTheOutput() {
        // 別的 App 給媒體庫的網址（對得回甲的實際路徑）要相簿裁切，輸出指到乙：來源是甲
        assertEquals(a, AzuIntentGuard.sourcePathFor("content", "/external/images/media/7", a, outputIsSource = false, outputPath = b))
    }

    @Test
    fun sourcePathFor_savingBackToTheEditedPhoto_usesThePathOfThatAddress() {
        assertEquals(a, AzuIntentGuard.sourcePathFor("content", "/external/images/media/7", null, outputIsSource = true, outputPath = a))
    }

    @Test
    fun sourcePathFor_anotherOutput_isNeverThePathOfThePhotoBeingOverwritten() {
        // 別的 App 給的來源（網址，對不回路徑）裁切後寫到已經有別張照片的輸出位置：來源不知道，不能拿輸出位置那一張當來源
        assertEquals(null, AzuIntentGuard.sourcePathFor("content", "/external/images/media/7", null, outputIsSource = false, outputPath = b))
        assertEquals(null, AzuIntentGuard.sourcePathFor(null, null, null, outputIsSource = false, outputPath = b))
    }

    @Test
    fun sourcePathFor_aNonFileAddress_isNotTakenAsAPath() {
        // 網址的 path 那一段（/external/images/media/7）不是檔案路徑
        assertEquals(null, AzuIntentGuard.sourcePathFor("content", "/external/images/media/7", null, outputIsSource = true, outputPath = null))
        assertEquals(null, AzuIntentGuard.sourcePathFor("file", "", null, outputIsSource = false, outputPath = b))
        // 對回來是空的也不算
        assertEquals(null, AzuIntentGuard.sourcePathFor("content", "/external/images/media/7", "", outputIsSource = false, outputPath = b))
    }

    @Test
    fun sourcePathFor_aResolvedPathCountsOnlyForContentAddresses() {
        assertEquals(null, AzuIntentGuard.sourcePathFor(null, null, "/sdcard/DCIM/c.jpg", outputIsSource = false, outputPath = b))
    }

    @Test
    fun editedTakenCode_isTheDateOfTheSource() {
        val asked = ArrayList<String>()
        assertEquals("v:1684030830000", AzuIntentGuard.editedTakenCode("/sdcard/DCIM/a.jpg") { asked.add(it); taken })
        assertEquals(listOf("/sdcard/DCIM/a.jpg"), asked)
    }

    @Test
    fun editedTakenCode_whatTheLibrarySaysIsRecordedAsIs() {
        assertEquals("absent", AzuIntentGuard.editedTakenCode(a) { org.fossify.commons.helpers.AzuTakenKeep.Taken.Absent })
        assertEquals("failed", AzuIntentGuard.editedTakenCode(a) { org.fossify.commons.helpers.AzuTakenKeep.Taken.Failed })
        assertEquals("null", AzuIntentGuard.editedTakenCode(a) { org.fossify.commons.helpers.AzuTakenKeep.Taken.Null })
    }

    @Test
    fun editedTakenCode_anUnknownSource_isRecordedAsUnknown() {
        assertEquals("failed", AzuIntentGuard.editedTakenCode(null) { taken })
    }

    @Test
    fun editedTakenCode_anUnknownSource_neverAsksTheLibrary() {
        var asked = 0
        AzuIntentGuard.editedTakenCode(null) { asked++; taken }
        assertEquals("不知道路徑就不該查", 0, asked)
    }

    @Test
    fun editedTakenCode_aLookupThatFails_isRecordedAsUnknown() {
        assertEquals("failed", AzuIntentGuard.editedTakenCode("/sdcard/DCIM/a.jpg") { throw IllegalStateException("媒體庫查不了") })
    }

    @Test
    fun editedTakenCode_unknownIsNeitherTheOverwrittenPhotosDate_norAnEmptyDate() {
        // 寫進紀錄之後：不是「沒另外記」（那會退回用被蓋掉那一張的），也不是「知道是空的」（那會被寫進媒體庫）
        val code = AzuIntentGuard.editedTakenCode(null) { taken }
        val e = AzuDirectJournal.Entry(
            "op", "/sdcard/DCIM/b.jpg", false, "b.jpg", "", 0L, "", 1L, "", false, 1L, "x", 2L, "t", 3L,
            taken = "v:1500000000000", editedTaken = code,
        )
        assertEquals("failed", e.takenForEdited)
        val unknown = AzuDirectJournal.takenOf(e.takenForEdited)
        assertTrue(unknown is org.fossify.commons.helpers.AzuTakenKeep.Taken.Failed)
        // 救回時（Android 8～10，留著的是這次寫進去的內容）：重新掃描，不寫任何值，也不讓掃描前那一筆（被蓋掉那張的）被放回去
        val plan = AzuDirectRecover.planFor(AzuDirectRecover.Settled(e, e.takenForEdited, fresh = true), mayWrite = true)
        assertEquals(org.fossify.commons.helpers.AzuTakenKeep.Taken.Absent, plan.keep)
        assertTrue(plan.scan)
        assertEquals(null, plan.check)
    }

    @Test
    fun editor_recordsTheDateOfTheSource_whenSavingToAnAddress() {
        val root = listOf(java.io.File("src/main/kotlin/org/fossify/gallery"), java.io.File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
        val edit = java.io.File(root, "activities/EditActivity.kt").readText().replace("\r\n", "\n")
        val toUri = edit.substringAfter("private fun saveBitmapToContentUri(").substringBefore("\n    private fun ")
        val made = toUri.substringAfter("val target = AzuSafeWrite.DirectTarget(").substringBefore("val staged: File = encoded")
        assertTrue(
            "組網址目標的地方要另外記這次寫進去的內容的拍攝時間",
            made.contains(
                "                    editedTakenOf = {\n" +
                    "                        val source = azuSourceUri\n" +
                    "                        val resolved = try {\n" +
                    "                            source?.takeIf { it.scheme == \"content\" }?.let { getRealPathFromURI(it) }\n" +
                    "                        } catch (_: Exception) {\n" +
                    "                            null\n" +
                    "                        }\n" +
                    "                        org.fossify.gallery.azu.AzuIntentGuard.editedTakenCode(\n" +
                    "                            org.fossify.gallery.azu.AzuIntentGuard.sourcePathFor(source?.scheme, source?.path, resolved, uri == source, lockPath),\n" +
                    "                        ) { path -> org.fossify.commons.helpers.AzuTakenKeep.before(this, path) }\n" +
                    "                    },\n",
            ),
        )
    }
}
