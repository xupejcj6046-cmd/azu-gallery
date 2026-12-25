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
}
