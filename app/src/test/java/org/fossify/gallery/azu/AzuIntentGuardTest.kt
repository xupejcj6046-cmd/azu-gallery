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
        // Codex 審查 12/25 第 5 項：EXIF 讀失敗或日期抄不過去，不准蓋掉原檔；另存新檔照常
        assertFalse(AzuIntentGuard.mayWrite(overwriting = true, exifReadFailed = true, datesVerified = true))
        assertFalse(AzuIntentGuard.mayWrite(overwriting = true, exifReadFailed = false, datesVerified = false))
        assertTrue(AzuIntentGuard.mayWrite(overwriting = true, exifReadFailed = false, datesVerified = true))
        assertTrue(AzuIntentGuard.mayWrite(overwriting = false, exifReadFailed = true, datesVerified = false))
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
}
