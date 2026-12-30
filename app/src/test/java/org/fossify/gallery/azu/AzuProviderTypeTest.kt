package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/31 回測：平板（Android 9）HEIC 按編輯跳到 WPS。
 * 實測（平板 logcat）：沒進媒體庫的 HEIC，編輯的 Intent 類型是 application/octet-stream（FileProvider 認不得 heic），
 * 自家編輯器只接 image/ 開頭的類型，系統交給 WPS；在媒體庫裡的同一張是 image/heif，會進自己的編輯器。
 */
class AzuProviderTypeTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val manifest = File(main, "AndroidManifest.xml").readText().replace("\r\n", "\n")

    /** 自家編輯器（EditActivity）「編輯」接的類型 */
    private fun editorAccepts(type: String?): Boolean {
        val editor = manifest.substringAfter("android:name=\"org.fossify.gallery.activities.EditActivity\"").substringBefore("</activity>")
        val editFilter = editor.substringAfter("<action android:name=\"android.intent.action.EDIT\" />").substringBefore("</intent-filter>")
        val accepted = Regex("android:mimeType=\"([^\"]+)\"").findAll(editFilter).map { it.groupValues[1] }.toList()
        assertEquals(listOf("image/*"), accepted)
        return type != null && accepted.any { it == type || (it.endsWith("/*") && type.startsWith(it.removeSuffix("*"))) }
    }

    @Test
    fun heicThatAndroid9DoesNotKnow_goesToOurOwnEditor() {
        // Android 9 的 FileProvider 給的類型（實測 typ=application/octet-stream）
        val heic = AzuProviderType.typeFor("/external_files/emulated/0/Pictures/azu修正1231/fx31_noscan.heic", "application/octet-stream")
        assertEquals("image/heic", heic)
        assertTrue(editorAccepts(heic))
        assertEquals("image/heif", AzuProviderType.typeFor("/root/sdcard/DCIM/IMG_0001.HEIF", null))
        assertEquals("image/heic", AzuProviderType.typeFor("/x/my.photo.v2.HeIc", "application/octet-stream"))
    }

    @Test
    fun everythingElse_keepsWhatTheSystemSaid() {
        // Android 10 以上系統自己認得：照舊
        assertEquals("image/heic", AzuProviderType.typeFor("/x/a.heic", "image/heic"))
        assertEquals("image/jpeg", AzuProviderType.typeFor("/x/a.jpg", "image/jpeg"))
        // 別的不認得的檔，還是 octet-stream（不會被說成圖片、搶著用自家編輯器開）
        assertEquals("application/octet-stream", AzuProviderType.typeFor("/x/a.bin", "application/octet-stream"))
        assertTrue(!editorAccepts(AzuProviderType.typeFor("/x/a.bin", "application/octet-stream")))
        assertEquals("application/octet-stream", AzuProviderType.typeFor("/x/folder.heic/readme", "application/octet-stream"))
        assertEquals("text/plain", AzuProviderType.typeFor("/x/a.heic.txt", "text/plain"))
        assertNull(AzuProviderType.typeFor(null, null))
        assertNull(AzuProviderType.typeFor("/x/noext", null))
    }

    @Test
    fun theAppSharesFilesThroughThisProvider() {
        // 相簿自己的分享網址（${applicationId}.provider）要用這個 provider，上面的補法才會生效
        val provider = manifest.substringAfter("<provider\n").substringBefore("</provider>")
        assertTrue(provider, provider.contains("android:name=\"org.fossify.gallery.azu.AzuFileProvider\""))
        assertTrue(provider.contains("android:authorities=\"\${applicationId}.provider\""))
        assertTrue(provider.contains("android:resource=\"@xml/provider_paths\""))
    }
}
