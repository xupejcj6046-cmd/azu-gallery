package org.fossify.gallery.azu

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 正式版不能帶測試用的本機網址：main 和 release 的程式碼裡不能出現本機測試主機，
 * 本機主機清單只放在 debug 版的 AzuImgbedEndpoint。
 * （模擬器實測後檢查正式版安裝檔，classes.dex 裡還找得到 10.0.2.2）
 */
class AzuImgbedReleaseGuardTest {
    private fun src(vararg parts: String): File {
        // 單元測試的工作資料夾是 app/
        val f = File(File("src"), parts.joinToString(File.separator))
        assertTrue("找不到 ${f.absolutePath}", f.exists())
        return f
    }

    @Test
    fun main和release的程式碼沒有本機測試主機() {
        val hosts = listOf("10.0.2.2", "\"localhost\"", "127.0.0.1")
        val bad = ArrayList<String>()
        for (root in listOf(src("main", "kotlin", "org", "fossify", "gallery", "azu"), src("release"))) {
            root.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java") || it.name.endsWith(".xml")) }.forEach { f ->
                val text = f.readText()
                hosts.filter { text.contains(it) }.forEach { bad += "${f.path}: $it" }
            }
        }
        assertTrue("正式版程式碼裡有本機測試主機：$bad", bad.isEmpty())
    }

    @Test
    fun debug版才有本機主機清單() {
        val debug = src("debug", "java", "org", "fossify", "gallery", "azu", "AzuImgbedEndpoint.kt").readText()
        assertTrue(debug.contains("10.0.2.2"))
        assertTrue(AzuImgbedEndpoint.DEBUG_HOSTS.contains("10.0.2.2"))
        val release = src("release", "java", "org", "fossify", "gallery", "azu", "AzuImgbedEndpoint.kt").readText()
        assertTrue(release.contains("DEBUG_HOSTS: Set<String> = emptySet()"))
    }
}
