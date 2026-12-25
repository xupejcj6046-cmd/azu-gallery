package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Test

/** 點子 12/25 B2、B7：批次改名、拼圖記住上次的選項；存壞的值不能讓畫面打不開 */
class AzuRememberedOptionsTest {
    @Test
    fun renameOptionsRoundTrip() {
        val options = AzuRenamePlan.Options(
            prefix = "hc_", suffix = "_完", find = "IMG", replace = "相片", ignoreCase = true,
            numbering = true, pattern = "第##話", start = 7, order = AzuRenamePlan.Order.TAKEN, descending = true,
        )
        assertEquals(options, AzuRememberedOptions.renameFromMap(AzuRememberedOptions.renameToMap(options), isFolders = false))
    }

    @Test
    fun nothingSavedGivesDefaults() {
        assertEquals(AzuRenamePlan.Options(), AzuRememberedOptions.renameFromMap(emptyMap(), isFolders = false))
    }

    @Test
    fun brokenValuesFallBackToDefaults() {
        val broken = mapOf(
            "start" to "-3", "order" to "SIZE", "numbering" to "yes", "pattern" to "", "ignore_case" to null,
        )
        val o = AzuRememberedOptions.renameFromMap(broken, isFolders = false)
        assertEquals(1, o.start)
        assertEquals(AzuRenamePlan.Order.NAME, o.order)
        assertEquals(false, o.numbering)
        assertEquals("*_###", o.pattern)
        assertEquals(false, o.ignoreCase)
    }

    @Test
    fun foldersCannotSortByTakenDate() {
        val saved = AzuRememberedOptions.renameToMap(AzuRenamePlan.Options(order = AzuRenamePlan.Order.TAKEN))
        assertEquals(AzuRenamePlan.Order.NAME, AzuRememberedOptions.renameFromMap(saved, isFolders = true).order)
        assertEquals(AzuRenamePlan.Order.TAKEN, AzuRememberedOptions.renameFromMap(saved, isFolders = false).order)
    }

    @Test
    fun collageChoicesAreChecked() {
        assertEquals(AzuRememberedOptions.Collage(2, 1, true), AzuRememberedOptions.collage(2, 1, true))
        assertEquals(AzuRememberedOptions.Collage(0, 0, false), AzuRememberedOptions.collage(9, -1, false))
    }
}

/** 點子 12/25 B5：搜尋框記住最近 5 次 */
class AzuRecentSearchesTest {
    @Test
    fun newestFirstNoDuplicatesAtMostFive() {
        var list = emptyList<String>()
        listOf("貓", "2019-05", "#旅行", "貓", "截圖", "影片", "最愛").forEach { list = AzuRecentSearches.add(list, it) }
        assertEquals(listOf("最愛", "影片", "截圖", "貓", "#旅行"), list)
        assertEquals(listOf("abc", "最愛"), AzuRecentSearches.add(listOf("最愛", "ABC"), "abc").take(2))
    }

    @Test
    fun blankIsIgnoredAndRemoveWorks() {
        assertEquals(listOf("a"), AzuRecentSearches.add(listOf("a"), "   "))
        assertEquals(listOf("b"), AzuRecentSearches.remove(listOf("a", "b"), "a"))
    }

    @Test
    fun savedTextRoundTrips() {
        val list = listOf("貓 咪", "#tag")
        assertEquals(list, AzuRecentSearches.decode(AzuRecentSearches.encode(list)))
        assertEquals(emptyList<String>(), AzuRecentSearches.decode(null))
        assertEquals(listOf("x"), AzuRecentSearches.decode("x\n\nx\n"))
    }
}
