package org.fossify.gallery.azu

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * realme（ColorOS）檔案管理開 .cbr 時會讀檔頭，送出的類型帶參數：
 * 「application/x-rar-compressed; version=4」（RAR4）、「…; version=5」（RAR5）。
 * Android 比對類型是整串比，沒登記這兩串，「打開方式」就沒有阿梓相簿（12/11 realme 實測）。
 */
class AzuOpenBookManifestTest {
    private fun manifest(): String {
        val f = listOf(File("src/foss/AndroidManifest.xml"), File("app/src/foss/AndroidManifest.xml")).first { it.isFile }
        return f.readText()
    }

    private fun openBookTypes(): List<String> {
        val m = manifest()
        val alias = m.substring(m.indexOf("com.azucat.gallery.OpenBook"), m.indexOf("</activity-alias>"))
        return Regex("android:mimeType=\"([^\"]+)\"").findAll(alias).map { it.groupValues[1] }.toList()
    }

    @Test
    fun rarWithVersionParameterIsRegistered() {
        val types = openBookTypes()
        assertTrue(types.toString(), "application/x-rar-compressed; version=4" in types)
        assertTrue(types.toString(), "application/x-rar-compressed; version=5" in types)
    }

    @Test
    fun plainComicTypesStillRegistered() {
        val types = openBookTypes()
        listOf("application/zip", "application/x-cbr", "application/vnd.comicbook-rar", "application/x-7z-compressed", "application/x-cb7")
            .forEach { assertTrue(it, it in types) }
    }
}
