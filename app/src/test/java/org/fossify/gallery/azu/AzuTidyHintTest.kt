package org.fossify.gallery.azu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 實機 12/25 A：截圖整理改成 7／90 天後，最上面那行說明要跟著選的天數，不能寫死 30 天 */
class AzuTidyHintTest {
    private fun hint(values: String): String {
        val f = listOf(File("src/main/res/$values/azu_strings.xml"), File("app/src/main/res/$values/azu_strings.xml")).first { it.isFile }
        val line = f.readLines().first { it.contains("name=\"azu_tidy_screenshots_hint\"") }
        return line.substringAfter('>').substringBeforeLast("</string>")
    }

    @Test
    fun hintTakesTheChosenDays() {
        for (values in listOf("values", "values-zh-rTW")) {
            val text = hint(values)
            assertTrue("$values 要有天數參數：$text", text.contains("%1\$d"))
            assertFalse("$values 不能寫死 30：$text", text.contains("30"))
        }
    }

    @Test
    fun activityPassesTheDaysToTheHint() {
        val f = listOf(
            File("src/main/kotlin/org/fossify/gallery/azu/AzuTidyActivity.kt"),
            File("app/src/main/kotlin/org/fossify/gallery/azu/AzuTidyActivity.kt"),
        ).first { it.isFile }
        val uses = Regex("""R\.string\.azu_tidy_screenshots_hint([^)]*)\)""").findAll(f.readText()).map { it.groupValues[1] }.toList()
        assertTrue(uses.isNotEmpty())
        uses.forEach { assertTrue("每個用到說明的地方都要帶天數：$it", it.contains("screenshotDays")) }
    }
}
