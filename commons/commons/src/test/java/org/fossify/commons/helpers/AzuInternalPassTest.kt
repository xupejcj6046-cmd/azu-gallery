package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 紅隊 12/25 第 1、3、4 項：外面帶進來的旗標不能跳過上鎖；路徑換寫法、放子資料夾也要認得出上鎖 */
class AzuInternalPassTest {
    @Before
    fun reset() = AzuInternalPass.clearForTest()

    @Test
    fun tokenWorksOnlyForTheBoundFile() {
        val token = AzuInternalPass.issue("/storage/emulated/0/Pictures/鎖測試/a.jpg")
        assertTrue(AzuInternalPass.allows(token, "/storage/emulated/0/Pictures/鎖測試/a.jpg"))
        assertTrue(AzuInternalPass.allows(token, "/sdcard/Pictures/鎖測試/a.jpg"))
        assertFalse(AzuInternalPass.allows(token, "/storage/emulated/0/Pictures/鎖測試/b.jpg"))
    }

    @Test
    fun madeUpOrMissingTokenIsRejected() {
        AzuInternalPass.issue("/storage/emulated/0/Pictures/a.jpg")
        assertFalse(AzuInternalPass.allows(null, "/storage/emulated/0/Pictures/a.jpg"))
        assertFalse(AzuInternalPass.allows("", "/storage/emulated/0/Pictures/a.jpg"))
        assertFalse(AzuInternalPass.allows("true", "/storage/emulated/0/Pictures/a.jpg"))
        assertFalse(AzuInternalPass.allows("00000000000000000000000000000000", "/storage/emulated/0/Pictures/a.jpg"))
    }

    @Test
    fun tokensAreRandomAndOldOnesExpire() {
        val first = AzuInternalPass.issue("/storage/emulated/0/a.jpg")
        val second = AzuInternalPass.issue("/storage/emulated/0/a.jpg")
        assertNotEquals(first, second)
        assertEquals(32, first.length)
        repeat(300) { AzuInternalPass.issue("/storage/emulated/0/x$it.jpg") }
        assertFalse(AzuInternalPass.allows(first, "/storage/emulated/0/a.jpg"))
    }

    @Test
    fun pathKeyTreatsAliasesAsTheSamePlace() {
        val expected = "/storage/emulated/0/pictures/鎖測試/a.jpg"
        assertEquals(expected, AzuPathKey.of("/storage/emulated/0/Pictures/鎖測試/a.jpg"))
        assertEquals(expected, AzuPathKey.of("/sdcard/Pictures/鎖測試/a.jpg"))
        assertEquals(expected, AzuPathKey.of("/storage/self/primary/Pictures/鎖測試/a.jpg"))
        assertEquals(expected, AzuPathKey.of("/mnt/user/0/primary/Pictures/鎖測試/a.jpg"))
        assertEquals(expected, AzuPathKey.of("/data/media/0/Pictures/鎖測試/a.jpg"))
        assertEquals(expected, AzuPathKey.of("/storage/emulated/0/Pictures/./鎖測試/a.jpg"))
        assertEquals(expected, AzuPathKey.of("/storage/emulated/0//Pictures/x/../鎖測試/a.jpg"))
        assertEquals(expected, AzuPathKey.of("file:///storage/emulated/0/PICTURES/鎖測試/a.jpg"))
        assertEquals("/storage/1234-abcd/dcim", AzuPathKey.of("/mnt/media_rw/1234-ABCD/DCIM/"))
        // 不是 /sdcard 開頭的不要誤換
        assertEquals("/sdcard2/a.jpg", AzuPathKey.of("/sdcard2/a.jpg"))
        assertEquals("", AzuPathKey.of("relative/a.jpg"))
    }

    @Test
    fun insideRecycleBinThroughAliases() {
        val bin = "/data/user/0/com.azucat.gallery/files/.trash"
        assertTrue(AzuPathKey.isInside("/data/data/com.azucat.gallery/files/.trash/a.jpg", bin))
        assertTrue(AzuPathKey.isInside("/data/user/0/com.azucat.gallery/files/./.trash/x/a.jpg", bin))
        assertFalse(AzuPathKey.isInside("/data/user/0/com.azucat.gallery/files/.trash2/a.jpg", bin))
        assertFalse(AzuPathKey.isInside("/storage/emulated/0/a.jpg", "/"))
    }

    @Test
    fun lockedFolderFoundThroughAliasesAndSubfolders() {
        val locked = listOf("/storage/emulated/0/Pictures/鎖測試")
        assertEquals(locked[0], AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/鎖測試/a.jpg", locked))
        assertEquals(locked[0], AzuLockedPath.lockedFolderFor("/sdcard/Pictures/鎖測試/a.jpg", locked))
        assertEquals(locked[0], AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/./鎖測試/a.jpg", locked))
        assertEquals(locked[0], AzuLockedPath.lockedFolderFor("/storage/emulated/0/pictures/鎖測試/a.jpg", locked))
        assertEquals(locked[0], AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/鎖測試/子資料夾/深一層/a.jpg", locked))
        assertEquals(locked[0], AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/別的/../鎖測試/a.jpg", locked))
    }

    @Test
    fun unlockedPathsStayUnlocked() {
        val locked = listOf("/storage/emulated/0/Pictures/鎖測試")
        assertNull(AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/a.jpg", locked))
        assertNull(AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/鎖測試2/a.jpg", locked))
        assertNull(AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/鎖測試", locked)) // 資料夾本身不是「裡面的檔」
        assertNull(AzuLockedPath.lockedFolderFor("/storage/emulated/0/Pictures/a.jpg", emptyList()))
        assertNull(AzuLockedPath.lockedFolderFor("", locked))
    }

    @Test
    fun nearestLockedFolderWins() {
        val locked = listOf("/storage/emulated/0/Pictures", "/storage/emulated/0/Pictures/鎖測試")
        assertEquals("/storage/emulated/0/Pictures/鎖測試", AzuLockedPath.lockedFolderFor("/sdcard/Pictures/鎖測試/a.jpg", locked))
        assertEquals("/storage/emulated/0/Pictures", AzuLockedPath.lockedFolderFor("/sdcard/Pictures/b.jpg", locked))
    }
}
