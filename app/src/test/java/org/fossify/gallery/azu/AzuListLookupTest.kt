package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 審查（12/25 第四輪）清單、主畫面、漫畫封面（讀原始碼確認；演算法本身的測試在 commons 的 AzuPositionIndexTest、AzuPathKeysTest）：
 * - Claude 第 3 項：單張瀏覽頁確認清單裡有沒有這張，先用字串比。
 * - Claude 第 4 項、Codex 第 24 項：多選編號 → 位置用對照表；清單換過之後收回用不到的編號。
 * - Codex 第 19 項：舊的一輪重新整理不能叫停新一輪的 fetcher。
 * - Codex 第 20 項：搜尋文字在畫面執行緒才讀。
 * - Codex 第 22、23 項：掃完漫畫一律清快取；真的顯示的封面才更新「最近用過」。
 */
class AzuListLookupTest {
    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    @Test
    fun selectionLookupsUseTheIndex() {
        val media = code("adapters/MediaAdapter.kt")
        assertTrue(media.contains("override fun getItemKeyPosition(key: Int) = pathOfKey(key)?.let { azuPositions.positionOf(media, it) } ?: -1"))
        assertTrue(media.contains("private fun getItemWithKey(key: Int): Medium? = media.getOrNull(getItemKeyPosition(key)) as? Medium"))
        assertFalse(media.contains("media.indexOfFirst {"))
        assertFalse(media.contains("media.firstOrNull { (it as? Medium)?.path?.let { p -> pathKey(p) } == key }"))
        val update = media.substringAfter("fun updateMedia(").substringBefore("\n    }\n")
        assertTrue(update.indexOf("media = thumbnailItems") in 0 until update.indexOf("retainPathKeys("))
        // azu27 第五輪（Codex 第 26 項）：結束多選之後才收回選取編號（原本先收，被選著、已經不在清單裡的會多留一輪）
        assertTrue(update.indexOf("finishActMode()") in 0 until update.indexOf("retainPathKeys("))

        val dirs = code("adapters/DirectoryAdapter.kt")
        val keyPos = dirs.substringAfter("override fun getItemKeyPosition(key: Int): Int {").substringBefore("\n    }\n")
        assertTrue(keyPos.contains("val path = pathOfKey(key) ?: return -1"))
        assertTrue(keyPos.contains("azuDirPositions.positionOf(dirs, path)"))
        assertTrue(keyPos.contains("azuRowPositions.positionOf(rows, path)"))
        assertFalse(keyPos.contains("indexOfFirst"))
        assertTrue(dirs.contains("private fun getItemWithKey(key: Int): Directory? = pathOfKey(key)?.let { dirs.getOrNull(azuDirPositions.positionOf(dirs, it)) }"))
        val updateDirs = dirs.substringAfter("fun updateDirs(newDirs: ArrayList<Directory>) {").substringBefore("\n    }\n")
        assertTrue(updateDirs.indexOf("dirs = directories") in 0 until updateDirs.indexOf("retainPathKeys("))
        // 保留選取（keepSelectionAfterDataChange）之前就收回，選著的不會被收回（retain 帶 selectedKeys）
        assertTrue(updateDirs.indexOf("retainPathKeys(") < updateDirs.indexOf("keepSelectionAfterDataChange()"))
    }

    @Test
    fun pagerChecksTheListWithPlainStringsFirst() {
        val pager = code("activities/ViewPagerActivity.kt")
        assertTrue(pager.contains("!org.fossify.commons.helpers.AzuInternalPass.containsSamePath(mMediaFiles.map { it.path }, mPath)"))
        assertFalse(pager.contains("mMediaFiles.none { org.fossify.commons.helpers.AzuInternalPass.samePath("))
    }

    @Test
    fun olderRefreshCannotStopTheNewerFetcher() {
        val main = code("activities/MainActivity.kt")
        val got = main.substringAfter("private fun gotDirectories(newDirs: ArrayList<Directory>) {").substringBefore("\n    private fun ")
        val sync = got.substringAfter("synchronized(mDirsRun) {").substringBefore("\n        }")
        val check = sync.indexOf("if (run != mDirsRun.get()) return")
        val stop = sync.indexOf("mLastMediaFetcher?.shouldStop = true")
        val set = sync.indexOf("mLastMediaFetcher = fetcher")
        assertTrue(check in 0 until stop)
        assertTrue(stop < set)
        // 登記 fetcher 只在這個同步區段裡
        assertEquals(1, Regex("""mLastMediaFetcher = """).findAll(main).count())
        assertEquals(1, Regex("""synchronized\(mDirsRun\)""").findAll(got).count())
        assertTrue(got.indexOf("val fetcher = MediaFetcher(applicationContext)") < got.indexOf("synchronized(mDirsRun) {"))
    }

    @Test
    fun searchTextIsReadOnTheMainThread() {
        val main = code("activities/MainActivity.kt")
        val setup = main.substringAfter("private fun setupAdapter(").substringBefore("val currAdapter")
        assertTrue(setup.contains("searchText: String? = null,"))
        assertFalse(main.contains("textToSearch: String = binding.mainMenu.getCurrentQuery()"))
        val hop = setup.indexOf("runOnUiThread { if (!isDestroyed) setupAdapter(copy, searchText, forceRecreate, run) }")
        val read = setup.indexOf("val textToSearch = searchText ?: binding.mainMenu.getCurrentQuery()")
        assertTrue(hop in 0 until read)
        assertTrue(setup.indexOf("if (Looper.myLooper() != Looper.getMainLooper()) {") in 0 until read)
        // azu27 第五輪（Codex 第 23 項）：重建清單（第一次、換顯示方式）和更新清單都先照搜尋文字過濾
        val body = main.substringAfter("private fun setupAdapter(").substringBefore("private fun setupScrollDirection()")
        val filter = body.indexOf(".filter { it.name.contains(textToSearch, true) }")
        assertEquals(1, Regex("""\.filter \{ it\.name\.contains\(textToSearch, true\) \}""").findAll(body).count())
        assertTrue(filter in body.indexOf("val textToSearch = searchText ?: binding.mainMenu.getCurrentQuery()") until body.indexOf("if (currAdapter == null || forceRecreate) {"))
    }

    @Test
    fun comicCoverCacheIsTrimmedAndTouchedOnlyWhenShown() {
        val comics = code("azu/AzuComics.kt")
        val refresh = comics.substringAfter("fun refreshInBackground(").substringBefore("\n    }\n")
        assertFalse(refresh.contains("if (pending.isNotEmpty()) AzuBookCovers.trimNow(app)"))
        assertTrue(refresh.indexOf("AzuBookCovers.trimNow(app)") > refresh.indexOf("for (book in pending) {"))
        // 掃描整支手機的書（books）不更新修改時間
        val books = comics.substringAfter("fun books(context: Context, files: List<File>): List<Book>").substringBefore("\n    /**")
        assertFalse(books.contains("touch(") || books.contains("setLastModified("))
        val covers = code("azu/AzuBookCovers.kt")
        assertFalse(covers.contains("cached.file.setLastModified(System.currentTimeMillis())"))
        val coverFor = covers.substringAfter("fun coverFor(").substringBefore("\n    /**")
        assertEquals(2, Regex("""touch\(it""").findAll(coverFor).count())
        val cachedOnly = covers.substringAfter("fun cachedForStamp(").substringBefore("\n    }\n")
        assertFalse(cachedOnly.contains("touch(") || cachedOnly.contains("setLastModified("))
        // 這次開 App 還沒更新過才寫（還沒掃過漫畫檔時「這次用過的」要留著），時間跑到未來的也重寫
        val start = 1_000_000L
        assertTrue(AzuBookCovers.shouldTouch(start - 1, start + 10, start))
        assertFalse(AzuBookCovers.shouldTouch(start, start + 10, start))
        assertFalse(AzuBookCovers.shouldTouch(start + 5, start + 10, start))
        assertTrue(AzuBookCovers.shouldTouch(start + 99, start + 10, start))
    }
}
