package org.fossify.gallery.azu

import org.fossify.gallery.azu.AzuRenamePlan.Options
import org.fossify.gallery.azu.AzuRenamePlan.Order
import org.fossify.gallery.azu.AzuRenamePlan.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 批次改名：加字、尋找取代、流水號、排序、撞名、批次內重名、互換、不合法的名字、副檔名不動 */
class AzuRenamePlanTest {

    private fun file(path: String, modified: Long = 0, taken: Long = 0) = AzuRenamePlan.Item(path, false, modified, taken)
    private fun dir(path: String, modified: Long = 0) = AzuRenamePlan.Item(path, true, modified, 0)

    private fun names(rows: List<AzuRenamePlan.Row>) = rows.map { it.newName }

    private fun plan(items: List<AzuRenamePlan.Item>, options: Options, existing: Set<String> = emptySet()): List<AzuRenamePlan.Row> {
        val lower = existing.mapTo(HashSet()) { it.lowercase() }
        return AzuRenamePlan.plan(items, options) { path -> path.lowercase() in lower }
    }

    @Test
    fun prefixAndSuffixKeepExtension() {
        val rows = plan(listOf(file("/d/a.jpg"), file("/d/b.PNG")), Options(prefix = "x_", suffix = "_y"))
        assertEquals(listOf("x_a_y.jpg", "x_b_y.PNG"), names(rows))
        assertTrue(rows.all { it.problem == null && it.changed })
    }

    @Test
    fun findReplaceAndDeleteTouchOnlyTheName() {
        val rows = plan(listOf(file("/d/IMG_jpg_1.jpg"), file("/d/IMG_2.jpg")), Options(find = "jpg", replace = "pic"))
        assertEquals(listOf("IMG_pic_1.jpg", "IMG_2.jpg"), names(rows))
        assertFalse(rows[1].changed)

        val deleted = plan(listOf(file("/d/[Group] Book 01.zip")), Options(find = "[Group] ", replace = ""))
        assertEquals("Book 01.zip", deleted.single().newName)
    }

    @Test
    fun findIgnoreCase() {
        val items = listOf(file("/d/Cat cat CAT.jpg"))
        assertEquals("Cat dog CAT.jpg", plan(items, Options(find = "cat", replace = "dog")).single().newName)
        assertEquals("dog dog dog.jpg", plan(items, Options(find = "cat", replace = "dog", ignoreCase = true)).single().newName)
    }

    @Test
    fun numberingPadsAndStartsWhereAsked() {
        val items = listOf(file("/d/b.jpg"), file("/d/a10.jpg"), file("/d/a2.jpg"))
        val rows = plan(items, Options(numbering = true, pattern = "漫畫_###", start = 7))
        // 照名稱自然排序：a2、a10、b
        assertEquals(mapOf("a2.jpg" to "漫畫_007.jpg", "a10.jpg" to "漫畫_008.jpg", "b.jpg" to "漫畫_009.jpg"), rows.associate { it.oldName to it.newName })
    }

    @Test
    fun numberingGrowsPastPadding() {
        val items = (1..3).map { file("/d/p$it.jpg") }
        val rows = plan(items, Options(numbering = true, pattern = "##", start = 99))
        assertEquals(listOf("99.jpg", "100.jpg", "101.jpg"), names(rows))
    }

    @Test
    fun numberingStarIsTheNameAfterEarlierSteps() {
        val rows = plan(listOf(file("/d/IMG_01.jpg")), Options(find = "IMG_", replace = "", prefix = "c", numbering = true, pattern = "*_#"))
        assertEquals("c01_1.jpg", rows.single().newName)
    }

    @Test
    fun numberingOrderByTakenModifiedAndReverse() {
        val items = listOf(file("/d/a.jpg", modified = 3, taken = 20), file("/d/b.jpg", modified = 1, taken = 30), file("/d/c.jpg", modified = 2, taken = 10))
        fun order(o: Order, desc: Boolean = false) =
            plan(items, Options(numbering = true, pattern = "#", order = o, descending = desc)).sortedBy { it.newName }.map { it.oldName }
        assertEquals(listOf("c.jpg", "a.jpg", "b.jpg"), order(Order.TAKEN))
        assertEquals(listOf("b.jpg", "c.jpg", "a.jpg"), order(Order.MODIFIED))
        assertEquals(listOf("c.jpg", "b.jpg", "a.jpg"), order(Order.NAME, desc = true))
        // 沒有拍攝日期的用修改時間
        val noTaken = listOf(file("/d/x.jpg", modified = 5), file("/d/y.jpg", modified = 4, taken = 6))
        assertEquals(listOf("x.jpg", "y.jpg"), plan(noTaken, Options(numbering = true, pattern = "#", order = Order.TAKEN)).sortedBy { it.newName }.map { it.oldName })
    }

    @Test
    fun takenByExistingFileIsBlocked() {
        val rows = plan(listOf(file("/d/a.jpg")), Options(suffix = "1"), existing = setOf("/d/a1.jpg", "/d/a.jpg"))
        assertEquals(Problem.TAKEN, rows.single().problem)
        assertFalse(AzuRenamePlan.canRun(rows))
    }

    @Test
    fun takenCheckIgnoresCase() {
        val rows = plan(listOf(file("/d/a.jpg")), Options(prefix = "B"), existing = setOf("/d/a.jpg", "/d/bA.JPG"))
        assertEquals(Problem.TAKEN, rows.single().problem)
    }

    @Test
    fun caseOnlyRenameOfItselfIsFine() {
        val rows = plan(listOf(file("/d/abc.jpg")), Options(find = "abc", replace = "ABC"), existing = setOf("/d/abc.jpg"))
        assertNull(rows.single().problem)
        assertTrue(rows.single().changed)
    }

    @Test
    fun duplicateInsideBatchIsBlocked() {
        val rows = plan(listOf(file("/d/a1.jpg"), file("/d/a2.jpg")), Options(find = "1", replace = "2"), existing = setOf("/d/a1.jpg", "/d/a2.jpg"))
        // a1 → a2，但 a2 自己不改名，名字還佔著
        assertEquals(Problem.TAKEN, rows[0].problem)

        val dup = plan(listOf(file("/d/x1.jpg"), file("/d/y1.jpg")), Options(find = "x", replace = "y"))
        // x1 → y1，y1 沒變（不是改名的），一樣算佔著
        assertEquals(Problem.TAKEN, dup.first { it.oldName == "x1.jpg" }.problem)

        val same = plan(listOf(file("/d/a.jpg"), file("/e/b.jpg"), file("/d/b.jpg")), Options(numbering = true, pattern = "n"))
        // 同一個資料夾的兩個都變 n.jpg；另一個資料夾的不算撞
        assertEquals(Problem.DUPLICATE, same.first { it.item.path == "/d/a.jpg" }.problem)
        assertEquals(Problem.DUPLICATE, same.first { it.item.path == "/d/b.jpg" }.problem)
        assertNull(same.first { it.item.path == "/e/b.jpg" }.problem)
    }

    @Test
    fun swapUsesTemporaryNames() {
        val items = listOf(file("/d/a.jpg"), file("/d/b.jpg"))
        val rows = plan(items, Options(numbering = true, pattern = "#", order = Order.NAME, descending = false), existing = setOf("/d/a.jpg", "/d/b.jpg"))
        assertEquals(listOf("1.jpg", "2.jpg"), names(rows))
        assertTrue(AzuRenamePlan.canRun(rows))

        // a → b、b → a：兩個都合法，執行時先搬到暫時的名字
        val swap = listOf(
            AzuRenamePlan.Row(file("/d/a.jpg"), "a.jpg", "b.jpg", null),
            AzuRenamePlan.Row(file("/d/b.jpg"), "b.jpg", "a.jpg", null),
        )
        val steps = AzuRenamePlan.steps(swap) { "tmp$it" }
        // 照著做一遍，最後要變成正確的結果
        val disk = linkedMapOf("/d/a.jpg" to "A", "/d/b.jpg" to "B")
        steps.forEach { (from, to) ->
            assertFalse("不能蓋掉現有的 $to", disk.containsKey(to))
            disk[to] = disk.remove(from)!!
        }
        assertEquals(mapOf("/d/b.jpg" to "A", "/d/a.jpg" to "B"), disk)
    }

    @Test
    fun chainRenameOrdersSteps() {
        // a → b、b → c（c 不存在）：要先改 b，才能改 a
        val rows = listOf(
            AzuRenamePlan.Row(file("/d/a.jpg"), "a.jpg", "b.jpg", null),
            AzuRenamePlan.Row(file("/d/b.jpg"), "b.jpg", "c.jpg", null),
        )
        val disk = linkedMapOf("/d/a.jpg" to "A", "/d/b.jpg" to "B")
        AzuRenamePlan.steps(rows) { "tmp$it" }.forEach { (from, to) ->
            assertFalse(disk.containsKey(to))
            disk[to] = disk.remove(from)!!
        }
        assertEquals(mapOf("/d/b.jpg" to "A", "/d/c.jpg" to "B"), disk)
    }

    @Test
    fun badNamesAreBlocked() {
        val items = listOf(file("/d/a.jpg"))
        assertEquals(Problem.BAD_CHARS, plan(items, Options(suffix = "a/b")).single().problem)
        assertEquals(Problem.BAD_CHARS, plan(items, Options(suffix = "?")).single().problem)
        assertEquals(Problem.EMPTY, plan(items, Options(find = "a", replace = "")).single().problem)
        assertEquals(Problem.EMPTY, plan(listOf(dir("/d/abc")), Options(find = "abc", replace = "..")).single().problem)
        assertEquals(Problem.TOO_LONG, plan(items, Options(suffix = "漫".repeat(90))).single().problem)
        assertEquals(Problem.HIDDEN, plan(items, Options(prefix = ".")).single().problem)
        assertFalse(AzuRenamePlan.canRun(plan(items, Options(suffix = "?"))))
    }

    @Test
    fun foldersHaveNoExtension() {
        val rows = plan(listOf(dir("/d/Vol.1"), dir("/d/Vol.2")), Options(suffix = "_完"))
        assertEquals(listOf("Vol.1_完", "Vol.2_完"), names(rows))
        val numbered = plan(listOf(dir("/d/Vol.1")), Options(numbering = true, pattern = "*-#"))
        assertEquals("Vol.1-1", numbered.single().newName)
    }

    @Test
    fun nothingChangedCannotRun() {
        val rows = plan(listOf(file("/d/a.jpg")), Options())
        assertFalse(rows.single().changed)
        assertFalse(AzuRenamePlan.canRun(rows))
    }

    @Test
    fun fiveThousandItemsPlanQuickly() {
        val items = (1..5000).map { file("/d/IMG_%05d.jpg".format(it), modified = it.toLong()) }
        val existing = items.map { it.path }.toSet()
        val start = System.nanoTime()
        val rows = plan(items, Options(find = "IMG_", replace = "", numbering = true, pattern = "照片_####", order = Order.MODIFIED), existing)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(AzuRenamePlan.canRun(rows))
        assertEquals("照片_0001.jpg", rows.first { it.oldName == "IMG_00001.jpg" }.newName)
        assertTrue("5000 筆算了 $ms ms", ms < 2000)
    }

    /** azu23 實測抓到：互換名字時，最愛、標籤等紀錄要照檔案實際搬的每一步（舊名→暫時名→新名）依序搬，不能各自直接從舊名搬到新名 */
    @Test
    fun recordsFollowEveryStepInSwap() {
        val rows = plan(listOf(file("/d/1.jpg"), file("/d/2.jpg"), file("/d/3.jpg")), Options(numbering = true, pattern = "#", descending = true))
        val steps = AzuRenamePlan.steps(rows) { "tmp$it.jpg" }
        val tracker = AzuRenamePlan.Tracker(rows, steps)
        val favorites = hashSetOf("/d/1.jpg")
        steps.indices.forEach { i ->
            val (from, to) = tracker.stepDone(i)
            if (favorites.remove(from)) favorites.add(to)
        }
        assertEquals(setOf("/d/3.jpg"), favorites)
        assertEquals(setOf("/d/1.jpg" to "/d/3.jpg", "/d/3.jpg" to "/d/1.jpg"), tracker.finished.toSet())
        assertTrue(tracker.stuck().isEmpty())
    }

    /** 互換名字的兩個檔大小、修改時間都一樣：縮圖鍵（路徑-時間-大小）不會變，格子會一直顯示舊的圖 → 這兩個新路徑要換縮圖鍵 */
    @Test
    fun swapOfLookalikeFilesNeedsNewThumbnailKeys() {
        val rows = plan(listOf(file("/d/1.jpg"), file("/d/2.jpg"), file("/d/3.jpg")), Options(numbering = true, pattern = "#", descending = true))
        val same = mapOf("/d/1.jpg" to (2530L to 100L), "/d/2.jpg" to (2529L to 100L), "/d/3.jpg" to (2530L to 100L))
        assertEquals(setOf("/d/1.jpg", "/d/3.jpg"), AzuRenamePlan.staleThumbs(rows) { same[it] })
        val differentSize = mapOf("/d/1.jpg" to (2530L to 100L), "/d/2.jpg" to (2529L to 100L), "/d/3.jpg" to (2531L to 100L))
        assertTrue(AzuRenamePlan.staleThumbs(rows) { differentSize[it] }.isEmpty())
        // 一般改名（新名字原本沒有檔）不用換
        val plain = plan(listOf(file("/d/a.jpg"), file("/d/b.jpg")), Options(numbering = true, pattern = "#"))
        assertTrue(AzuRenamePlan.staleThumbs(plain) { 1L to 1L }.isEmpty())
        // 大小寫不同也算同一個名字
        val swapCase = plan(listOf(file("/d/1.JPG"), file("/d/3.jpg")), Options(numbering = true, pattern = "#", descending = true))
        assertEquals(2, AzuRenamePlan.staleThumbs(swapCase) { 5L to 5L }.size)
    }

    @Test
    fun stoppedHalfwayListsTempNames() {
        val rows = plan(listOf(file("/d/1.jpg"), file("/d/3.jpg")), Options(numbering = true, pattern = "#", descending = true))
        val steps = AzuRenamePlan.steps(rows) { "tmp$it.jpg" }
        val tracker = AzuRenamePlan.Tracker(rows, steps)
        tracker.stepDone(0) // 只做完第一步（搬到暫時名字）就停了
        assertTrue(tracker.finished.isEmpty())
        assertEquals(mapOf(steps[0].second to steps[0].first), tracker.stuck())
        assertEquals(steps[0].first, tracker.originalOf(steps[0].second))
    }

    /** 5000 個檔案：預覽要算得快（每改一個字都會重算），也不能變成 O(n²) */
    @Test
    fun fiveThousandFilesPlanQuickly() {
        val items = (1..5000).map { file("/d/IMG_%05d.jpg".format(it), modified = it.toLong()) }
        val existing = items.mapTo(HashSet()) { it.path }
        val options = Options(find = "IMG", replace = "P", numbering = true, pattern = "*_####", order = Order.MODIFIED, descending = true)
        plan(items, options, existing) // 先暖機
        val start = System.nanoTime()
        val rows = plan(items, options, existing)
        val steps = AzuRenamePlan.steps(rows) { "tmp$it.jpg" }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(AzuRenamePlan.canRun(rows))
        assertEquals(5000, steps.size)
        assertTrue("5000 個算了 $ms ms", ms < 1000)
    }

    @Test
    fun sameSourceCannotBeNumberedTwice() {
        val rows = plan(listOf(file("/x/a.jpg"), file("/x/A.jpg"), file("/x/b.jpg")), Options(numbering = true))
        assertEquals(Problem.DUPLICATE, rows[0].problem)
        assertEquals(Problem.DUPLICATE, rows[1].problem)
        assertFalse(AzuRenamePlan.canRun(rows))
    }

    @Test
    fun sameNameInSeparateFoldersIsAllowed() {
        val rows = plan(listOf(file("/x/a.jpg"), file("/y/a.jpg")), Options(prefix = "new-"))
        assertTrue(AzuRenamePlan.canRun(rows))
    }
}
