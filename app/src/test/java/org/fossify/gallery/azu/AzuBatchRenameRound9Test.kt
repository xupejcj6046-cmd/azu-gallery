package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第九輪（Codex 抽查第 7 項）：批次改名互換名字（1 → 暫時名、3 → 1、暫時名 → 3）搬到暫時名之前要先記改名紀錄；
 * 紀錄建不起來（例如手機儲存空間滿了）就不搬。原本照樣搬——搬到暫時名之後被砍掉，照片就停在暫時名上，沒有紀錄可以把名字補完。
 *
 * 那一步寫在對話框的程式裡（要 Activity 才跑得起來），這裡釘住原始碼的接法。
 * 「紀錄建不起來時 begin() 回 null」和另外三條改名的路怎麼停，行為測試在 commons 的 AzuRenameModeTest、AzuRenameCopyTest。
 */
class AzuBatchRenameRound9Test {
    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    /** 去掉註解行，剩下的程式一行一行比（縮排不管） */
    private fun statements(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }

    @Test
    fun swapStep_isNotTakenWhenItsRecordCannotBeWritten() {
        val all = code("azu/AzuBatchRename.kt")
        val step = all.substringAfter("        fun step(index: Int) {\n", "").substringBefore("\n        // 媒體庫變動的監聽先暫停")
        val move = "activity.renameFile(from, to, !isFolders) { success, _ ->"
        assertTrue(step.contains(move))
        // 要搬到暫時名的那一步：先建紀錄；沒建成就停在這一步（finish 會把已經停在暫時名的改回原名、跟使用者說停在哪一張），不往下搬
        val guard = step.substringAfter("if (to in tempNames) {\n", "").substringBefore(move)
        assertEquals(
            listOf(
                "val record = org.fossify.commons.helpers.AzuRenameJournal.begin(from, to, finalOfTemp[to] ?: from, swap = true)",
                "if (record == null) {",
                "finish(index)",
                "return",
                "}",
                "journals[to] = record",
                "}",
            ),
            statements(guard),
        )
        // 建紀錄的只有這一處，搬動檔案的只有它後面那一處
        assertEquals(1, Regex(Regex.escape("AzuRenameJournal.begin(")).findAll(all).count())
        assertEquals(1, Regex(Regex.escape("activity.renameFile(")).findAll(all).count())
    }
}
