package org.fossify.gallery.azu

import android.graphics.BitmapFactory
import java.io.InputStream

/**
 * Azu 相簿 12/30 審查：編輯頁讀原圖失敗時要不要關掉。
 * 原本第一次 Glide 載入失敗就關，暫時讀不到的（例如剛插拔記憶卡、系統一時忙）也會被關掉。
 * 改成：第一次失敗先重試一次；再失敗才用 BitmapFactory 只讀尺寸，確定真的解不開才關；
 * 讀得到尺寸（圖是好的）或根本打不開檔案（可能只是暫時的）都不關，提示返回後再試。
 */
object AzuEditLoad {
    enum class Probe { DECODABLE, UNDECODABLE, UNREADABLE }
    enum class Action { RETRY, CLOSE, KEEP_OPEN }

    /** 原圖第 [failures] 次載入失敗後怎麼辦；[probe] 是只讀尺寸的結果（第一次失敗還不用看） */
    fun afterFailure(failures: Int, probe: Probe?): Action = when {
        failures <= 1 -> Action.RETRY
        probe == Probe.UNDECODABLE -> Action.CLOSE
        else -> Action.KEEP_OPEN
    }

    /** 只讀尺寸（不解整張圖）：開不了檔＝UNREADABLE；開得了但讀不出寬高＝UNDECODABLE */
    fun probe(open: () -> InputStream?, bounds: (InputStream) -> Pair<Int, Int> = ::decodeBounds): Probe {
        val stream = try {
            open()
        } catch (e: Exception) {
            null
        } ?: return Probe.UNREADABLE
        return try {
            stream.use {
                val (w, h) = bounds(it)
                if (w > 0 && h > 0) Probe.DECODABLE else Probe.UNDECODABLE
            }
        } catch (e: java.io.IOException) {
            Probe.UNREADABLE
        } catch (e: Exception) {
            Probe.UNDECODABLE
        }
    }

    private fun decodeBounds(stream: InputStream): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(stream, null, options)
        return options.outWidth to options.outHeight
    }
}
