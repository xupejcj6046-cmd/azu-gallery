package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 點子 12/25 A1：相似照片不能把漫畫頁當連拍整批預勾，也不能碰 Pictures/Mihon */
class AzuTidyRulesTest {
    private val noArchives: (String) -> Boolean = { false }

    @Test
    fun mihonFoldersAreNeverCompared() {
        assertTrue(AzuTidyRules.excluded("/storage/emulated/0/Pictures/Mihon/作品/第1話/001.jpg", emptySet(), noArchives))
        assertTrue(AzuTidyRules.excluded("/storage/emulated/0/Pictures/Mihon/001.png", emptySet(), noArchives))
        assertTrue(AzuTidyRules.excluded("/storage/emulated/0/Mihon/downloads/x/1.webp", emptySet(), noArchives))
        assertTrue(AzuTidyRules.excluded("/storage/emulated/0/Tachiyomi/a/1.jpg", emptySet(), noArchives))
        // 檔名叫 mihon 的照片不是資料夾，照樣比
        assertFalse(AzuTidyRules.excluded("/storage/emulated/0/DCIM/Camera/mihon.jpg", emptySet(), noArchives))
        assertFalse(AzuTidyRules.excluded("/storage/emulated/0/DCIM/Camera/IMG_1.jpg", emptySet(), noArchives))
    }

    @Test
    fun foldersReadInComicModeAreExcluded() {
        val read = AzuTidyRules.readFolders(listOf("page:/sdcard/Pictures/漫畫/第2話", "page:uri:book.cbz:123", "mode:/x", "pos:/y"))
        assertEquals(setOf("/storage/emulated/0/pictures/漫畫/第2話"), read)
        assertTrue(AzuTidyRules.excluded("/storage/emulated/0/Pictures/漫畫/第2話/003.jpg", read, noArchives))
        assertFalse(AzuTidyRules.excluded("/storage/emulated/0/Pictures/漫畫/第3話/003.jpg", read, noArchives))
    }

    @Test
    fun foldersWithComicArchivesAreExcluded() {
        val hasArchives: (String) -> Boolean = { it == "/storage/emulated/0/Download/漫畫" }
        assertTrue(AzuTidyRules.excluded("/storage/emulated/0/Download/漫畫/cover.jpg", emptySet(), hasArchives))
        assertFalse(AzuTidyRules.excluded("/storage/emulated/0/Download/a.jpg", emptySet(), hasArchives))
    }

    @Test
    fun undatedPhotosAreNotBurstsAndNotPreselected() {
        assertTrue(AzuTidyRules.canBurst(firstDated = true, photoDated = true))
        assertFalse(AzuTidyRules.canBurst(firstDated = true, photoDated = false))
        assertFalse(AzuTidyRules.canBurst(firstDated = false, photoDated = true))
        val fiveMinutes = 5 * 60 * 1000L
        assertTrue(AzuTidyRules.canPreselect(allDated = true, spanMs = 1000L, maxSpanMs = fiveMinutes))
        assertFalse(AzuTidyRules.canPreselect(allDated = false, spanMs = 1000L, maxSpanMs = fiveMinutes))
        assertFalse(AzuTidyRules.canPreselect(allDated = true, spanMs = fiveMinutes + 1, maxSpanMs = fiveMinutes))
    }

    @Test
    fun screenshotDaysOnlyAllowsTheChoices() {
        assertEquals(7, AzuTidyRules.screenshotDays(7))
        assertEquals(90, AzuTidyRules.screenshotDays(90))
        assertEquals(30, AzuTidyRules.screenshotDays(0))
        assertEquals(30, AzuTidyRules.screenshotDays(-5))
        assertEquals(30, AzuTidyRules.screenshotDays(365))
    }
}
