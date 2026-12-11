package org.fossify.gallery.azu

import org.fossify.gallery.models.Medium
import org.junit.Assert.assertEquals
import org.junit.Test

/** 搜尋結果要標「圖上的字」「AI 看圖」：哪一種找到的 */
class AzuSearchSourcesTest {

    private fun medium(name: String, path: String = "/sdcard/Pictures/$name") =
        Medium(null, name, path, path.substringBeforeLast('/'), 0L, 0L, 0L, 1, 0, false, 0L, 0L)

    private val catMeme = medium("a.jpg")
    private val dogPhoto = medium("b.jpg")
    private val named = medium("driver_license.jpg")

    // 「driver」：圖上有這個字的是 a.jpg；AI 看圖認得出開車的是 a.jpg、b.jpg
    private val ocr: (Medium) -> Boolean = { it === catMeme }
    private val ai: (Medium) -> Boolean = { it === catMeme || it === dogPhoto }

    private fun query(phrase: ((Medium) -> Boolean)? = null, ocrRule: ((Medium) -> Boolean)? = ocr, aiRule: ((Medium) -> Boolean)? = ai) =
        AzuSearch.Query("driver", listOf(AzuSearch.Token("driver", special = null, ocr = ocrRule, ai = aiRule)), phrase)

    @Test
    fun bothSources() {
        assertEquals(AzuSearch.SOURCE_TEXT or AzuSearch.SOURCE_AI, AzuSearch.sources(query(), catMeme, includeFolder = true))
    }

    @Test
    fun aiOnly() {
        assertEquals(AzuSearch.SOURCE_AI, AzuSearch.sources(query(), dogPhoto, includeFolder = true))
    }

    @Test
    fun fileNameOnlyHasNoLabel() {
        // 檔名就有這個詞：照舊找得到，但不標來源
        assertEquals(0, AzuSearch.sources(query(), named, includeFolder = true))
        assertEquals(true, AzuSearch.matches(query(), named, includeFolder = true))
    }

    @Test
    fun notMatchedIsZero() {
        val other = medium("c.jpg")
        assertEquals(false, AzuSearch.matches(query(), other, includeFolder = true))
        assertEquals(0, AzuSearch.sources(query(), other, includeFolder = true))
    }

    @Test
    fun phraseCountsAsAi() {
        // 整句描述（「a red bus」）是 AI 看圖找到的
        val bus = medium("d.jpg")
        val q = query(phrase = { it === bus }, ocrRule = null, aiRule = null)
        assertEquals(true, AzuSearch.matches(q, bus, includeFolder = true))
        assertEquals(AzuSearch.SOURCE_AI, AzuSearch.sources(q, bus, includeFolder = true))
    }

    @Test
    fun hardFilterIsNotASource() {
        // 「影片 driver」：影片是篩選條件，不算來源；driver 由圖上的字找到
        val q = AzuSearch.Query(
            "影片 driver",
            listOf(
                AzuSearch.Token("影片", special = { true }, hard = true),
                AzuSearch.Token("driver", special = null, ocr = ocr),
            ),
        )
        assertEquals(AzuSearch.SOURCE_TEXT, AzuSearch.sources(q, catMeme, includeFolder = true))
    }
}
