package org.fossify.gallery.azu

import org.fossify.commons.models.License
import org.fossify.gallery.R

/**
 * azu24：「第三方授權」頁補上 Azu 相簿自己加的元件（原本只寫在 assets 的 NOTICE.txt，App 裡看不到）。
 * - 一直都有：看 RAR／7z 漫畫檔的 libarchive，和它打包進去的壓縮、加解密程式庫。
 * - 有帶 AI 功能才列（用 -PAZU_AI=false 編的版本沒有這些檔案）：LiteRT、TinyCLIP、OpenAI CLIP 詞彙、PaddleOCR、OpenCC。
 * 文字在 res/values/azu_licenses.xml，授權全文照各專案原文。
 */
object AzuLicenses {
    private fun license(title: Int, text: Int, url: Int) = License(0L, title, text, url)

    private val ALWAYS = listOf(
        license(R.string.azu_lic_libarchive_title, R.string.azu_lic_libarchive_text, R.string.azu_lic_libarchive_url),
        license(R.string.azu_lic_bzip2_title, R.string.azu_lic_bzip2_text, R.string.azu_lic_bzip2_url),
        license(R.string.azu_lic_lz4_title, R.string.azu_lic_lz4_text, R.string.azu_lic_lz4_url),
        license(R.string.azu_lic_zstd_title, R.string.azu_lic_zstd_text, R.string.azu_lic_zstd_url),
        license(R.string.azu_lic_xz_title, R.string.azu_lic_xz_text, R.string.azu_lic_xz_url),
        license(R.string.azu_lic_mbedtls_title, R.string.azu_lic_mbedtls_text, R.string.azu_lic_mbedtls_url),
    )

    private val AI_ONLY = listOf(
        license(R.string.azu_lic_litert_title, R.string.azu_lic_litert_text, R.string.azu_lic_litert_url),
        license(R.string.azu_lic_tinyclip_title, R.string.azu_lic_tinyclip_text, R.string.azu_lic_tinyclip_url),
        license(R.string.azu_lic_clip_title, R.string.azu_lic_clip_text, R.string.azu_lic_clip_url),
        license(R.string.azu_lic_paddleocr_title, R.string.azu_lic_paddleocr_text, R.string.azu_lic_paddleocr_url),
        license(R.string.azu_lic_opencc_title, R.string.azu_lic_opencc_text, R.string.azu_lic_opencc_url),
    )

    /** @param withAi 這個安裝檔有沒有帶 AI 模型（AzuAi.isAvailable） */
    fun list(withAi: Boolean): List<License> = if (withAi) AI_ONLY + ALWAYS else ALWAYS
}
