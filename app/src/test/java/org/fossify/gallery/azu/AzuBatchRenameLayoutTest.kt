package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 走查：realme（360x802dp、字型 1.0）多選 2 張以上 →⋮→ 重新命名，「取消」被切到框外、「用格式改名」看不到，
 * 往下捲時欄位貼著標題被切一半。
 *
 * 原因：對話框有三顆按鈕（用格式改名、改名、取消），窄螢幕一排放不下，按鈕列改成上下疊；
 * 按鈕列在對話框裡的高度有限，疊起來的第二、三顆就被切掉。捲動區又跟標題之間沒有留空。
 *
 * 版面要在真的對話框裡才量得出來（這裡沒有 Android 畫面），這裡釘住改法：按鈕列只留兩顆、
 * 「用格式改名」變成內容裡的連結、捲動區上方留空並把超出的內容切在留空下面。實機結果寫在決策紀錄。
 */
class AzuBatchRenameLayoutTest {
    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private val code = File(root, "kotlin/org/fossify/gallery/azu/AzuBatchRenameDialog.kt").readText().replace("\r\n", "\n")

    /** 去掉註解行 */
    private val program = code.lines().filter { !it.trim().startsWith("//") && !it.trim().startsWith("*") }.joinToString("\n")

    @Test
    fun buttonBar_hasOnlyRunAndCancel() {
        assertFalse("按鈕列不能有第三顆（窄螢幕會疊起來被切掉）", program.contains("setNeutralButton("))
        assertFalse(program.contains("BUTTON_NEUTRAL"))
        assertEquals(1, Regex(Regex.escape(".setPositiveButton(")).findAll(program).count())
        assertEquals(1, Regex(Regex.escape(".setNegativeButton(")).findAll(program).count())
    }

    @Test
    fun usePattern_isALinkInsideTheContent_onlyWhenAvailable() {
        val init = program.substringAfter("    init {\n").substringBefore("\n    private fun prefsKey(")
        // 只有照片（有 onPattern）才有；點了先關掉這個對話框，再開原本的格式改名
        assertTrue(init.contains("val usePattern = onPattern?.let { open ->"))
        assertTrue(init.contains("text = ctx.getString(R.string.azu_brn_use_pattern)"))
        val click = init.substringAfter("val usePattern = onPattern?.let { open ->").substringBefore("val column")
        assertTrue(click.contains("dialog?.dismiss()\n                    open()"))
        // 放在內容最上面、「全部清空」下面
        val column = init.substringAfter("val column = LinearLayout(ctx).apply {").substringBefore("\n        }\n")
        val lines = column.lines().map { it.trim() }.filter { it.startsWith("addView(") || it.startsWith("if (usePattern") }
        assertEquals("addView(clear)", lines[0])
        assertEquals("if (usePattern != null) addView(usePattern)", lines[1])
    }

    @Test
    fun scrollArea_keepsAGapUnderTheTitle() {
        val scroll = program.substringAfter("val scroll = ScrollView(ctx).apply {").substringBefore("\n        }\n")
        assertTrue(scroll.contains("setPadding(0, dp(8), 0, dp(4))"))
        assertTrue(scroll.contains("clipToPadding = true"))
        assertTrue(scroll.contains("scrollIndicators = View.SCROLL_INDICATOR_TOP or View.SCROLL_INDICATOR_BOTTOM"))
        assertTrue(program.contains("ctx.setupDialogStuff(scroll, this,"))
    }
}
