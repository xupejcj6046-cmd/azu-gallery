package org.fossify.gallery.azu

import org.fossify.commons.helpers.SORT_BY_DATE_TAKEN
import org.fossify.commons.helpers.SORT_BY_NAME
import org.fossify.commons.helpers.SORT_BY_RANDOM
import org.fossify.commons.helpers.SORT_DESCENDING
import org.fossify.gallery.models.Medium
import org.fossify.gallery.models.ThumbnailItem
import org.fossify.gallery.models.ThumbnailSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * 12/30 審查：搜尋頁要搜的那一份照片（AzuSearchPool）的實際行為。
 * 第 2 項（Codex 5）補完日期要重排；第 3 項（Codex 6）背景換了清單要重篩、重查拍攝日期；第 4 項（Opus 1）打字時不重讀檔案。
 */
class AzuSearchPoolTest {
    private val zone = TimeZone.getTimeZone("Asia/Taipei")
    private fun at(year: Int, day: Int = 6) = Calendar.getInstance(zone).apply { clear(); set(year, 4, day, 10, 0, 0) }.timeInMillis

    private fun medium(name: String, taken: Long, modified: Long = taken) =
        Medium(null, name, "/p/$name", "/p", modified, taken, 0L, 1, 0, false, 0L, 0L)

    /** 跟 MediaFetcher.sortMedia 照拍攝日期排的規則一樣（穩定排序，遞減就反過來比） */
    private val byTaken = { media: ArrayList<Medium>, sorting: Int ->
        val desc = sorting and SORT_DESCENDING != 0
        media.sortWith { a, b -> a.taken.compareTo(b.taken) * if (desc) -1 else 1 }
    }

    private class Counter { var n = 0 }

    @Test
    fun item2_afterFixingTimes_resortsOnceByTheAllPhotosSorting() {
        // 資料庫裡 a 的拍攝時間是 0（名稱排序的資料夾），照拍攝日期遞減排時被排到最後面
        val b = medium("b.jpg", at(2024, 3))
        val c = medium("c.jpg", at(2024, 2))
        val a = medium("a.jpg", 0L, 0L)
        val list = arrayListOf<ThumbnailItem>(ThumbnailSection("x"), b, c, a)
        val sorts = Counter()
        val pool = AzuSearchPool(
            dateTakens = { mapOf("/p/a.jpg" to at(2024, 9)) },
            fileModified = { 0L },
            sorting = { SORT_BY_DATE_TAKEN or SORT_DESCENDING },
            sort = { m, s -> sorts.n++; byTaken(m, s) },
            zone = { zone },
        )
        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), pool.media(list, 0).map { it.name })
        // 打字（同一份清單再搜幾次）不會再重排、也不會改掉順序
        repeat(5) { assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), pool.media(list, 0).map { it.name }) }
        assertEquals(1, sorts.n)
        // 原本那份清單本身不動（沒搜尋時畫面直接用它）
        assertEquals(listOf<ThumbnailItem>(list[0], b, c, a), list)
    }

    @Test
    fun item2_sortsThatDoNotUseTimes_areLeftAlone() {
        assertTrue(AzuSearchPool.sortUsesTimes(SORT_BY_DATE_TAKEN or SORT_DESCENDING))
        assertFalse(AzuSearchPool.sortUsesTimes(SORT_BY_NAME))
        assertFalse(AzuSearchPool.sortUsesTimes(SORT_BY_RANDOM))
        val sorts = Counter()
        val list = arrayListOf<ThumbnailItem>(medium("z.jpg", 0L), medium("y.jpg", at(2020)))
        val pool = AzuSearchPool({ mapOf("/p/z.jpg" to at(2021)) }, { 0L }, { SORT_BY_NAME }, { _, _ -> sorts.n++ }, { zone })
        assertEquals(listOf("z.jpg", "y.jpg"), pool.media(list, 0).map { it.name })
        assertEquals(0, sorts.n)
    }

    @Test
    fun item3_backgroundFetch_refiltersWhenTheScreenIsFiltered() {
        assertTrue(AzuSearchPool.refilterAfterFetch(updateItems = false, year = 2020, text = ""))
        assertTrue(AzuSearchPool.refilterAfterFetch(updateItems = false, year = 0, text = "#貓"))
        assertTrue(AzuSearchPool.refilterAfterFetch(updateItems = true, year = 0, text = ""))
        // 沒篩、也不是使用者要求重新整理：照上游，不動畫面
        assertFalse(AzuSearchPool.refilterAfterFetch(updateItems = false, year = 0, text = ""))
    }

    @Test
    fun item3_newList_requeriesDateTakensAndRefiltersTheYear() {
        // 第一次（App 資料庫）：媒體庫說 x 是 2019 拍的；背景抓完前使用者用「修復拍攝日期」改成 2020
        var takens = mapOf("/p/x.jpg" to at(2019))
        val queries = Counter()
        val pool = AzuSearchPool({ queries.n++; takens }, { 0L }, { SORT_BY_DATE_TAKEN }, byTaken, { zone })
        val cached = arrayListOf<ThumbnailItem>(medium("x.jpg", 0L), medium("y.jpg", at(2020)))
        assertEquals(listOf("y.jpg"), pool.media(cached, 2020).map { it.name })
        // 背景抓完：換了一份清單（多一張 2020 的 z），對照表也要跟著換
        takens = mapOf("/p/x.jpg" to at(2020))
        val fetched = arrayListOf<ThumbnailItem>(medium("x.jpg", 0L), medium("y.jpg", at(2020)), medium("z.jpg", at(2020, 1)))
        assertEquals(listOf("x.jpg", "y.jpg", "z.jpg"), pool.media(fetched, 2020).map { it.name }.sorted())
        assertEquals(2, queries.n)
        // 同一份清單再搜不重查
        pool.media(fetched, 2020)
        assertEquals(2, queries.n)
    }

    @Test
    fun item4_typing_doesNotReadFilesAgain_andFileTimesAreReadOncePerPath() {
        // 2 萬張沒有拍攝日期的（PNG 截圖、下載圖），一半 2023、一半 2024
        val n = 20_000
        val list = ArrayList<ThumbnailItem>((0 until n).map { medium("s$it.png", 0L, 0L) })
        val reads = Counter()
        val pool = AzuSearchPool({ emptyMap() }, { reads.n++; at(if (it.removePrefix("/p/s").removeSuffix(".png").toInt() % 2 == 0) 2023 else 2024) },
            { SORT_BY_DATE_TAKEN or SORT_DESCENDING }, byTaken, { zone })
        assertEquals(n / 2, pool.media(list, 2024).size)
        assertEquals(n, reads.n)
        // 年份頁打 10 個字：一次都不讀檔案
        repeat(10) { assertEquals(n / 2, pool.media(list, 2024).size) }
        assertEquals(n, reads.n)
        // 背景抓完換了一份（同樣的照片）：檔案時間沿用
        val fetched = ArrayList<ThumbnailItem>((0 until n).map { medium("s$it.png", 0L, 0L) })
        assertEquals(n / 2, pool.media(fetched, 2023).size)
        assertEquals(n, reads.n)
        // 使用者重新整理（刪除、編輯之後）：重讀
        pool.forget()
        pool.media(fetched, 2023)
        assertEquals(2 * n, reads.n)
    }

    @Test
    fun item4_yearUsesTheFixedTakenTime() {
        // 有媒體庫拍攝日期的照片，年份看拍攝日期，不看檔案時間
        val pool = AzuSearchPool({ mapOf("/p/a.jpg" to at(2018)) }, { at(2025) }, { SORT_BY_DATE_TAKEN }, byTaken, { zone })
        val list = arrayListOf<ThumbnailItem>(medium("a.jpg", 0L), medium("b.png", 0L))
        assertEquals(listOf("a.jpg"), pool.media(list, 2018).map { it.name })
        assertEquals(listOf("b.png"), pool.media(list, 2025).map { it.name })
        assertEquals(at(2018), (list[0] as Medium).taken)
    }
}
