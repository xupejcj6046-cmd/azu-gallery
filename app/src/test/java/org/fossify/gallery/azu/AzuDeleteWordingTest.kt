package org.fossify.gallery.azu

import org.fossify.gallery.R
import org.fossify.gallery.azu.AzuDeleteWording.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 審查（Opus 3）第 5 項：不會放進回收桶的刪除，問句要講明永久刪除、救不回來。
 * 實際怎麼刪（AzuTrash／deleteFiles）不變：會放進回收桶＝有開回收桶、沒勾略過、不在回收桶裡。
 */
class AzuDeleteWordingTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private fun res(rel: String) = File(main, "res/$rel").readText().replace("\r\n", "\n")
    private fun str(xml: String, name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(xml)!!.groupValues[1]

    @Test
    fun item5_everyDeleteThatSkipsTheBin_asksAboutPermanentDelete() {
        for (useBin in listOf(true, false)) for (tempSkip in listOf(true, false)) for (inBin in listOf(true, false)) {
            val kind = AzuDeleteWording.kind(useBin, tempSkip, inBin)
            // 跟實際刪除的條件一樣：只有這種會進回收桶
            val goesToBin = useBin && !tempSkip && !inBin
            assertEquals("useBin=$useBin tempSkip=$tempSkip inBin=$inBin", goesToBin, kind == Kind.MOVE_TO_BIN)
            val res = AzuDeleteWording.questionRes(kind)
            if (!goesToBin) {
                assertTrue(res == R.string.azu_delete_permanently_confirmation || res == R.string.azu_delete_from_bin_confirmation)
            }
        }
        // 回收桶關掉
        assertEquals(R.string.azu_delete_permanently_confirmation, AzuDeleteWording.questionRes(AzuDeleteWording.kind(false, false, false)))
        // 在回收桶裡刪（不能說「不會放進回收桶」）
        assertEquals(R.string.azu_delete_from_bin_confirmation, AzuDeleteWording.questionRes(AzuDeleteWording.kind(true, false, true)))
        assertEquals(org.fossify.commons.R.string.move_to_recycle_bin_confirmation, AzuDeleteWording.questionRes(AzuDeleteWording.kind(true, false, false)))
    }

    @Test
    fun item5_permanentQuestions_sayItCannotBeRecovered() {
        val zh = res("values-zh-rTW/azu_strings.xml")
        val en = res("values/azu_strings.xml")
        assertTrue(str(zh, "azu_delete_permanently_confirmation").contains("永久刪除"))
        assertTrue(str(zh, "azu_delete_permanently_confirmation").contains("救不回來"))
        val fromBin = str(zh, "azu_delete_from_bin_confirmation")
        assertTrue(fromBin.contains("永久刪除") && fromBin.contains("救不回來"))
        assertFalse(fromBin.contains("不會放進回收桶"))
        assertEquals(1, Regex("%s").findAll(fromBin).count())
        assertTrue(str(en, "azu_delete_from_bin_confirmation").contains("can\\'t be recovered"))
    }
}
