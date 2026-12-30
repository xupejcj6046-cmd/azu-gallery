package org.fossify.gallery.azu

import org.fossify.gallery.azu.AzuEditLoad.Action
import org.fossify.gallery.azu.AzuEditLoad.Probe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * 12/30 審查 第 7 項：編輯頁第一次 Glide 載入失敗就關掉，暫時讀不到的檔也被關。
 * 改成先重試一次，再失敗只讀尺寸，確定真的解不開才關。
 */
class AzuEditLoadTest {
    private fun stream(): InputStream = ByteArrayInputStream(ByteArray(8))

    @Test
    fun item7_firstFailure_retriesInsteadOfClosing() {
        assertEquals(Action.RETRY, AzuEditLoad.afterFailure(1, null))
        // 第一次失敗就算尺寸讀不出來也先重試（可能只是剛好讀到一半）
        assertEquals(Action.RETRY, AzuEditLoad.afterFailure(1, Probe.UNDECODABLE))
    }

    @Test
    fun item7_closesOnlyWhenTheFileReallyCannotBeDecoded() {
        assertEquals(Action.CLOSE, AzuEditLoad.afterFailure(2, Probe.UNDECODABLE))
        // 尺寸讀得出來（HEIC、GIF、超大圖都算）：圖是好的，不關
        assertEquals(Action.KEEP_OPEN, AzuEditLoad.afterFailure(2, Probe.DECODABLE))
        // 檔案打不開（記憶卡暫時讀不到、權限一時沒好）：不確定是壞檔，不關
        assertEquals(Action.KEEP_OPEN, AzuEditLoad.afterFailure(2, Probe.UNREADABLE))
        assertEquals(Action.KEEP_OPEN, AzuEditLoad.afterFailure(3, null))
    }

    @Test
    fun item7_probe_readsOnlyTheBounds() {
        // 超大圖：只讀尺寸，寬高大也算解得開
        assertEquals(Probe.DECODABLE, AzuEditLoad.probe({ stream() }) { 12000 to 9000 })
        // 解不出寬高（BitmapFactory 回 -1）＝真的解不開
        assertEquals(Probe.UNDECODABLE, AzuEditLoad.probe({ stream() }) { -1 to -1 })
        assertEquals(Probe.UNDECODABLE, AzuEditLoad.probe({ stream() }) { 0 to 0 })
        assertEquals(Probe.UNDECODABLE, AzuEditLoad.probe({ stream() }) { throw IllegalArgumentException("bad") })
        // 開不了檔、讀到一半出錯：不算解不開
        assertEquals(Probe.UNREADABLE, AzuEditLoad.probe({ null }) { 1 to 1 })
        assertEquals(Probe.UNREADABLE, AzuEditLoad.probe({ throw FileNotFoundException() }) { 1 to 1 })
        assertEquals(Probe.UNREADABLE, AzuEditLoad.probe({ stream() }) { throw IOException("eio") })
    }

    @Test
    fun item7_probe_closesTheStream() {
        var closed = false
        val s = object : ByteArrayInputStream(ByteArray(4)) {
            override fun close() { closed = true; super.close() }
        }
        AzuEditLoad.probe({ s }) { 10 to 10 }
        assertTrue(closed)
    }
}
