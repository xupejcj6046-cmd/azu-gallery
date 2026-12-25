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
        assertTrue(AzuInternalPass.consume(token, "/sdcard/Pictures/鎖測試/a.jpg"))
        val other = AzuInternalPass.issue("/storage/emulated/0/Pictures/鎖測試/a.jpg")
        assertFalse(AzuInternalPass.consume(other, "/storage/emulated/0/Pictures/鎖測試/b.jpg"))
    }

    @Test
    fun tokenCanBeUsedOnlyOnce() {
        // Codex 審查 12/25 第 1 項：拿到代號的 App 不能重複用
        val token = AzuInternalPass.issue("/storage/emulated/0/Pictures/a.jpg")
        assertTrue(AzuInternalPass.consume(token, "/storage/emulated/0/Pictures/a.jpg"))
        assertFalse(AzuInternalPass.consume(token, "/storage/emulated/0/Pictures/a.jpg"))
        // 拿錯的檔來試，代號也跟著作廢
        val second = AzuInternalPass.issue("/storage/emulated/0/Pictures/a.jpg")
        assertFalse(AzuInternalPass.consume(second, "/storage/emulated/0/Pictures/b.jpg"))
        assertFalse(AzuInternalPass.consume(second, "/storage/emulated/0/Pictures/a.jpg"))
    }

    @Test
    fun tokenExpiresAfterAMinute() {
        var now = 1_000_000L
        AzuInternalPass.clock = { now }
        val token = AzuInternalPass.issue("/storage/emulated/0/Pictures/a.jpg")
        now += AzuInternalPass.LIFETIME_MS + 1
        assertFalse(AzuInternalPass.consume(token, "/storage/emulated/0/Pictures/a.jpg"))
        val fresh = AzuInternalPass.issue("/storage/emulated/0/Pictures/a.jpg")
        now += 5_000
        assertTrue(AzuInternalPass.consume(fresh, "/storage/emulated/0/Pictures/a.jpg"))
    }

    @Test
    fun procLinksAreSeenThroughOrRefused() {
        // 審查 12/25 G2：/proc/self/root 這類連結指到同一個檔，要查得到上鎖；看不出指到哪的 /proc 路徑不收
        val locked = listOf("/storage/emulated/0/Pictures/鎖測試")
        assertEquals("/storage/emulated/0/Pictures/鎖測試", AzuLockedPath.lockedFolderFor("/proc/self/root/storage/emulated/0/Pictures/鎖測試/a.jpg", locked))
        assertEquals("/storage/emulated/0/Pictures/鎖測試", AzuLockedPath.lockedFolderFor("/proc/1234/root/sdcard/Pictures/鎖測試/a.jpg", locked))
        assertEquals("/storage/emulated/0/Pictures/鎖測試", AzuLockedPath.lockedFolderFor("/proc/self/cwd/storage/emulated/0/Pictures/鎖測試/a.jpg", locked))
        assertEquals("/storage/emulated/0/pictures/a.jpg", AzuPathKey.of("/proc/thread-self/root/storage/emulated/0/Pictures/a.jpg"))
        assertTrue(AzuLockedPath.refused("/proc/self/fd/3"))
        assertTrue(AzuLockedPath.refused("/proc/self/root/proc/self/fd/3"))
        assertFalse(AzuLockedPath.refused("/proc/self/root/storage/emulated/0/a.jpg"))
        assertFalse(AzuLockedPath.refused("/storage/emulated/0/proc/a.jpg"))
    }

    @Test
    fun samePathIgnoresSpelling() {
        assertTrue(AzuInternalPass.samePath("/sdcard/DCIM/./a.jpg", "/storage/emulated/0/DCIM/a.jpg"))
        assertFalse(AzuInternalPass.samePath("/sdcard/DCIM/a.jpg", "/sdcard/DCIM/b.jpg"))
        assertFalse(AzuInternalPass.samePath(null, "/sdcard/DCIM/a.jpg"))
        assertFalse(AzuInternalPass.samePath("relative/a.jpg", "relative/a.jpg"))
    }

    @Test
    fun madeUpOrMissingTokenIsRejected() {
        AzuInternalPass.issue("/storage/emulated/0/Pictures/a.jpg")
        assertFalse(AzuInternalPass.consume(null, "/storage/emulated/0/Pictures/a.jpg"))
        assertFalse(AzuInternalPass.consume("", "/storage/emulated/0/Pictures/a.jpg"))
        assertFalse(AzuInternalPass.consume("true", "/storage/emulated/0/Pictures/a.jpg"))
        assertFalse(AzuInternalPass.consume("00000000000000000000000000000000", "/storage/emulated/0/Pictures/a.jpg"))
    }

    @Test
    fun tokensAreRandomAndOldOnesExpire() {
        val first = AzuInternalPass.issue("/storage/emulated/0/a.jpg")
        val second = AzuInternalPass.issue("/storage/emulated/0/a.jpg")
        assertNotEquals(first, second)
        assertEquals(32, first.length)
        repeat(300) { AzuInternalPass.issue("/storage/emulated/0/x$it.jpg") }
        assertFalse(AzuInternalPass.consume(first, "/storage/emulated/0/a.jpg"))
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

    @Test
    fun containsSamePath_sameAsCheckingOneByOne() {
        // azu27 審查（Claude 第 3 項）
        val list = listOf("/storage/emulated/0/DCIM/a.jpg", "/sdcard/DCIM/B.jpg", "relative/c.jpg", "", null)
        val targets = listOf(
            "/storage/emulated/0/DCIM/a.jpg", "/sdcard/DCIM/a.jpg", "/proc/self/root/sdcard/DCIM/a.jpg",
            "/storage/emulated/0/dcim/b.JPG", "relative/c.jpg", "/x.jpg", "", null,
        )
        targets.forEach { t -> assertEquals(t.toString(), list.any { AzuInternalPass.samePath(it, t) }, AzuInternalPass.containsSamePath(list, t)) }
        assertFalse(AzuInternalPass.containsSamePath(emptyList(), "/a.jpg"))
    }

    @Test
    fun containsSamePath_largeListIsFast() {
        val list = (1..20_000).map { "/storage/emulated/0/DCIM/Camera/IMG_$it.jpg" }
        val t = System.nanoTime()
        repeat(20) { assertTrue(AzuInternalPass.containsSamePath(list, "/storage/emulated/0/DCIM/Camera/IMG_20000.jpg")) }
        val ms = (System.nanoTime() - t) / 1_000_000
        println("2 萬張找同一個檔 20 次：$ms ms")
        assertTrue("太慢：$ms ms", ms < 1_000)
    }
}
