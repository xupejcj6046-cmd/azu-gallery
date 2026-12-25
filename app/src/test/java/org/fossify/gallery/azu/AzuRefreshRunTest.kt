package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 審查第 12、13 項（讀原始碼確認）：
 * - 資料夾清單重新整理一開始就分配編號，所有非同步 callback 換畫面、寫／刪資料庫前再檢查，舊一輪的結果不能蓋掉新畫面。
 * - 多選的選取編號用完整路徑發（AzuPathKeys），不用 hashCode（"Aa"／"BB" 撞號會刪錯）。
 */
class AzuRefreshRunTest {
    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    @Test
    fun everyAsyncStepOfARefreshChecksItsRun() {
        val main = code("activities/MainActivity.kt")
        val got = main.substringAfter("private fun gotDirectories(newDirs: ArrayList<Directory>) {").substringBefore("\n    private fun ")
        // 一開始就分配（原本在第一次換畫面之後才分配，那次換畫面沒檢查）
        val run = got.indexOf("val run = mDirsRun.incrementAndGet()")
        assertTrue(run in 0 until got.indexOf("runOnUiThread {"))
        assertEquals(1, Regex("""mDirsRun\.incrementAndGet\(\)""").findAll(main).count())
        // 背景裡呼叫的 setupAdapter 一律帶這一輪的編號
        assertFalse(Regex("""setupAdapter\(dirs\)""").containsMatchIn(got))
        assertEquals(4, Regex("""setupAdapter\([^)]*run = run\)""").findAll(got).count())
        assertTrue(got.contains("checkInvalidDirectories(dirs, run)"))
        // 寫資料庫、刪資料庫的 callback 也檢查
        assertEquals(2, Regex("""if \(superseded\(\)\) return@Thread""").findAll(got).count())
        assertTrue(got.contains("if (superseded()) return@getCachedMedia"))
        assertEquals(2, Regex("""if \(run != mDirsRun\.get\(\)\) return@runOnUiThread""").findAll(got).count())
        // setupAdapter 到了畫面執行緒還要再檢查一次（排隊時可能已經有新的一輪）
        val setup = main.substringAfter("private fun setupAdapter(").substringBefore("val currAdapter")
        assertTrue(setup.contains("if (run != null && run != mDirsRun.get()) return"))
        // azu27 審查（Codex 第 20 項）：搜尋文字改成到了畫面執行緒才讀（見 AzuListLookupTest），換執行緒時帶的是呼叫的地方給的
        assertTrue(setup.contains("setupAdapter(copy, searchText, forceRecreate, run)"))
        val invalid = main.substringAfter("private fun checkInvalidDirectories(dirs: ArrayList<Directory>, run: Int) {").substringBefore("\n    private fun ")
        assertTrue(invalid.indexOf("if (run != mDirsRun.get()) return") in 0 until invalid.indexOf("setupAdapter(dirs, run = run)"))
    }

    @Test
    fun selectionKeysAreFullPaths() {
        listOf("adapters/DirectoryAdapter.kt", "adapters/MediaAdapter.kt").forEach { f ->
            val c = code(f)
            assertFalse(f, Regex("""path\??\.hashCode\(\)""").containsMatchIn(c))
            assertTrue(f, c.contains("pathKey("))
        }
    }
}
