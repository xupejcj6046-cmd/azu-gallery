package org.fossify.gallery.azu

import org.fossify.gallery.dialogs.DeleteWithRememberDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 兩台實機走查 第 5 項：勾「略過回收桶」後的問句
 * 畫面上的東西這裡跑不起來（沒有 Android 畫面），能抽成純規則的測規則，其他釘住接法；實機結果寫在決策紀錄。
 */
class AzuDeleteSkipBinTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")
    private fun res(rel: String) = File(main, "res/$rel").readText().replace("\r\n", "\n")

    @Test
    fun item5_skipRecycleBin_switchesToPermanentDeleteQuestion() {
        val normal = "你確定要把 a.jpg 移到回收桶嗎？"
        val skip = "你確定要永久刪除 a.jpg 嗎？"
        assertEquals(normal, DeleteWithRememberDialog.messageFor(normal, skip, skipChecked = false))
        assertEquals(skip, DeleteWithRememberDialog.messageFor(normal, skip, skipChecked = true))
        // 沒給永久刪除的說法（舊的呼叫法）：照舊
        assertEquals(normal, DeleteWithRememberDialog.messageFor(normal, null, skipChecked = true))

        val dialog = code("dialogs/DeleteWithRememberDialog.kt")
        assertTrue(dialog.contains("binding.skipTheRecycleBinCheckbox.setOnCheckedChangeListener { _, checked ->"))
        assertTrue(dialog.contains("binding.deleteRememberTitle.text = messageFor(message, skipMessage, checked)"))
        // 兩個會顯示「略過回收桶」的地方都要給永久刪除的說法
        assertTrue(code("adapters/MediaAdapter.kt").contains("DeleteWithRememberDialog(activity, question, showSkipRecycleBinOption, skipQuestion)"))
        assertTrue(code("activities/ViewPagerActivity.kt").contains("DeleteWithRememberDialog(this, message, showSkipRecycleBinOption, skipMessage)"))
        val zh = res("values-zh-rTW/azu_strings.xml")
        assertTrue(zh.contains("<string name=\"azu_delete_permanently_confirmation\">你確定要永久刪除 %s 嗎？\\n\\n不會放進回收桶，刪了就救不回來。</string>"))
    }
}
