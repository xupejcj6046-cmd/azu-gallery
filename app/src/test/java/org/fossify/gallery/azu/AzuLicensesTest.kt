package org.fossify.gallery.azu

import org.fossify.gallery.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** azu24：「第三方授權」頁要列出 Azu 相簿自己加的元件（使用者回饋：LiteRT 那幾個 App 裡看不到） */
class AzuLicensesTest {
    private fun titles(withAi: Boolean) = AzuLicenses.list(withAi).map { it.titleId }

    @Test
    fun withAiListsModelsAndRuntime() {
        val t = titles(true)
        listOf(
            R.string.azu_lic_litert_title, R.string.azu_lic_tinyclip_title, R.string.azu_lic_clip_title,
            R.string.azu_lic_paddleocr_title, R.string.azu_lic_opencc_title, R.string.azu_lic_libarchive_title,
        ).forEach { assertTrue(it in t) }
        assertEquals(11, t.size)
        assertEquals(t.size, t.toSet().size)
    }

    @Test
    fun withoutAiOnlyListsArchiveLibraries() {
        val t = titles(false)
        assertTrue(R.string.azu_lic_libarchive_title in t)
        listOf(R.string.azu_lic_bzip2_title, R.string.azu_lic_lz4_title, R.string.azu_lic_zstd_title, R.string.azu_lic_xz_title, R.string.azu_lic_mbedtls_title)
            .forEach { assertTrue(it in t) }
        assertFalse(R.string.azu_lic_litert_title in t)
        assertFalse(R.string.azu_lic_tinyclip_title in t)
        assertEquals(6, t.size)
    }

    @Test
    fun idsDoNotCollideWithFossifyMask() {
        // id 0 不會被 Fossify 的授權遮罩濾掉（額外清單直接接在後面）
        AzuLicenses.list(true).forEach { assertEquals(0L, it.id) }
    }
}
