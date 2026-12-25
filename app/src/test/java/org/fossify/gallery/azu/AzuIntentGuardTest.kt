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
}
