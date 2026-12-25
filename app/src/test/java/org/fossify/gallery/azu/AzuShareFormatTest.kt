package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Test

/** Codex 審查 12/25 第 6 項：分享去位置照檔頭判斷格式，副檔名騙不了 */
class AzuShareFormatTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun ascii(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun jpegIsRecognisedWhateverItIsCalled() {
        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE1, 0x00, 0x10, 0x45, 0x78, 0x69, 0x66, 0, 0, 0, 0, 0, 0)
        assertEquals(AzuShareFormat.Kind.JPG, AzuShareFormat.kindOf(jpeg))
        val file = kotlin.io.path.createTempFile("photo", ".bin").toFile()
        try {
            file.writeBytes(jpeg + ByteArray(64))
            assertEquals(AzuShareFormat.Kind.JPG, AzuShareFormat.sniff(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun otherHeaders() {
        assertEquals(AzuShareFormat.Kind.PNG, AzuShareFormat.kindOf(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)))
        assertEquals(AzuShareFormat.Kind.WEBP, AzuShareFormat.kindOf(ascii("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ")))
        assertEquals(AzuShareFormat.Kind.NO_LOCATION, AzuShareFormat.kindOf(ascii("GIF89a\u0000\u0000\u0000\u0000")))
        // MP4、HEIC 叫別的名字：只能照副檔名處理，對不上就算去不掉
        assertEquals(AzuShareFormat.Kind.UNSUPPORTED_WITH_LOCATION, AzuShareFormat.kindOf(bytes(0, 0, 0, 24) + ascii("ftypisom\u0000\u0000\u0000\u0000isommp42")))
        assertEquals(AzuShareFormat.Kind.UNSUPPORTED_WITH_LOCATION, AzuShareFormat.kindOf(bytes(0, 0, 0, 24) + ascii("ftypheic\u0000\u0000\u0000\u0000mif1heic")))
        assertEquals(AzuShareFormat.Kind.UNKNOWN, AzuShareFormat.kindOf(ascii("hello world, not media")))
    }

    @Test
    fun unknownExtensionsAreNotWavedThrough() {
        val readable = setOf("jpg", "cr2")
        val pass = setOf("gif", "mkv")
        assertEquals(AzuShareFormat.ExtensionVerdict.READ, AzuShareFormat.byExtension("JPG", readable, pass))
        assertEquals(AzuShareFormat.ExtensionVerdict.PASS, AzuShareFormat.byExtension("mkv", readable, pass))
        assertEquals(AzuShareFormat.ExtensionVerdict.UNKNOWN, AzuShareFormat.byExtension("bin", readable, pass))
        assertEquals(AzuShareFormat.ExtensionVerdict.UNKNOWN, AzuShareFormat.byExtension("", readable, pass))
    }
}
