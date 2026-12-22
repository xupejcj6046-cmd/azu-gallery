package org.fossify.gallery.azu

import androidx.exifinterface.media.ExifInterface
import org.fossify.commons.extensions.getExifCameraModel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** 詳細資料的「相機」欄：只有廠牌時原本顯示「廠牌 null」（2026-12-22 realme 實測看到「AzuTest null」） */
class AzuCameraModelTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun jpeg(make: String?, model: String?): File {
        val f = tmp.newFile("p${System.nanoTime()}.jpg")
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", f)
        val exif = ExifInterface(f.path)
        if (make != null) exif.setAttribute(ExifInterface.TAG_MAKE, make)
        if (model != null) exif.setAttribute(ExifInterface.TAG_MODEL, model)
        exif.saveAttributes()
        return f
    }

    private fun camera(f: File) = ExifInterface(f.path).getExifCameraModel()

    @Test
    fun makeAndModel() = assertEquals("realme RMX3943", camera(jpeg("realme", "RMX3943")))

    @Test
    fun makeOnly_noNull() = assertEquals("AzuTest", camera(jpeg("AzuTest", null)))

    @Test
    fun modelOnly_stillShown() = assertEquals("RMX3943", camera(jpeg(null, "RMX3943")))

    @Test
    fun nothing_empty() = assertEquals("", camera(jpeg(null, null)))
}
