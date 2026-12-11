package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 資料夾被別的 App 整個刪掉：讀字、AI 看圖的舊紀錄要清；記憶卡沒掛上時不能當成刪掉 */
class AzuGoneTest {

    private class FakeFs(
        val files: Set<String>,
        val mounted: Set<String> = setOf("/storage/emulated/0"),
        val unreadable: Set<String> = emptySet(),
    ) : AzuGone.Fs {
        var listCalls = 0
        var existsCalls = 0
        private fun dirs() = files.flatMap { f ->
            generateSequence(f.substringBeforeLast('/', "")) { p -> p.substringBeforeLast('/', "").takeIf { it.isNotEmpty() } }.toList()
        }.toSet()

        override fun isDirectory(dir: String) = dir in dirs()
        override fun list(dir: String): Set<String>? {
            listCalls++
            if (dir in unreadable) return null
            return files.filter { it.substringBeforeLast('/') == dir }.map { it.substringAfterLast('/') }.toSet()
        }

        override fun exists(path: String): Boolean {
            existsCalls++
            return path in files
        }

        override fun volumeMounted(path: String) = mounted.any { path == it || path.startsWith("$it/") }
    }

    private val cam = "/storage/emulated/0/DCIM/Camera"
    private val test = "/storage/emulated/0/Pictures/Test"
    private val sd = "/storage/1234-5678/DCIM/Camera"

    @Test
    fun wholeFolderDeletedIsGone() {
        val fs = FakeFs(setOf("$cam/a.jpg"))
        val gone = AzuGone.find(listOf("$cam/a.jpg", "$test/1.jpg", "$test/2.jpg"), fs)
        assertEquals(setOf("$test/1.jpg", "$test/2.jpg"), gone)
    }

    @Test
    fun singleFileDeletedIsGone() {
        val fs = FakeFs(setOf("$cam/a.jpg"))
        assertEquals(setOf("$cam/b.jpg"), AzuGone.find(listOf("$cam/a.jpg", "$cam/b.jpg"), fs))
    }

    @Test
    fun unmountedCardIsNotGone() {
        // 記憶卡沒掛上：資料夾看不到，但不能當成被刪掉
        val fs = FakeFs(setOf("$cam/a.jpg"))
        assertTrue(AzuGone.find(listOf("$sd/x.jpg", "$sd/y.jpg"), fs).isEmpty())
    }

    @Test
    fun mountedCardFolderDeletedIsGone() {
        val fs = FakeFs(setOf("/storage/1234-5678/DCIM/other.jpg"), mounted = setOf("/storage/emulated/0", "/storage/1234-5678"))
        assertEquals(setOf("$sd/x.jpg"), AzuGone.find(listOf("$sd/x.jpg"), fs))
    }

    @Test
    fun unreadableFolderKeepsEverything() {
        val fs = FakeFs(setOf("$cam/a.jpg"), unreadable = setOf(cam))
        assertTrue(AzuGone.find(listOf("$cam/a.jpg", "$cam/b.jpg"), fs).isEmpty())
    }

    @Test
    fun nameCaseDifferenceDoubleChecksWithExists() {
        // 清單裡沒有（例如大小寫不同），再個別問一次「在不在」；在的話不算不見
        val fs = object : AzuGone.Fs {
            override fun isDirectory(dir: String) = true
            override fun list(dir: String) = setOf("A.JPG")
            override fun exists(path: String) = path.equals("$cam/a.jpg", ignoreCase = true)
            override fun volumeMounted(path: String) = true
        }
        assertTrue(AzuGone.find(listOf("$cam/a.jpg"), fs).isEmpty())
    }

    @Test
    fun listsEachFolderOnlyOnce() {
        // 幾千張照片不要每張都問一次檔案系統：每個資料夾列一次就好
        val files = (1..500).map { "$cam/$it.jpg" }.toSet()
        val fs = FakeFs(files)
        val gone = AzuGone.find(files + "$cam/gone.jpg", fs)
        assertEquals(setOf("$cam/gone.jpg"), gone)
        assertEquals(1, fs.listCalls)
        assertTrue("exists 只該問不在清單裡的：${fs.existsCalls}", fs.existsCalls <= 1)
    }

    @Test
    fun emptyInput() {
        assertTrue(AzuGone.find(emptyList(), FakeFs(emptySet())).isEmpty())
    }
}
