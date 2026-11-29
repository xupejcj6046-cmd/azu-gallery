package org.fossify.gallery.azu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import java.io.File
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Azu 相簿：給編輯器用的「原尺寸」圖片。
 * 太大的圖（超過約 4000 萬像素）才縮小，避免記憶體不夠；一般手機照片都是原尺寸。
 * 要在背景執行緒呼叫。
 */
private const val AZU_MAX_EDIT_PIXELS = 40_000_000L

fun Context.azuLoadEditableBitmap(uri: Uri): Bitmap {
    val options = RequestOptions()
        .format(DecodeFormat.PREFER_ARGB_8888)
        .skipMemoryCache(true)
        .diskCacheStrategy(DiskCacheStrategy.NONE)

    val (w, h) = azuImageSize(uri)
    val request = Glide.with(applicationContext).asBitmap().load(uri).apply(options)
    return if (w > 0 && h > 0 && w.toLong() * h > AZU_MAX_EDIT_PIXELS) {
        val f = sqrt(AZU_MAX_EDIT_PIXELS.toDouble() / (w.toLong() * h))
        val side = (max(w, h) * f).toInt()
        request.downsample(DownsampleStrategy.CENTER_INSIDE).submit(side, side).get()
    } else if (w > 0 && h > 0) {
        request.submit(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL).get()
    } else {
        // 讀不到尺寸（少見的格式）：保守一點，最長邊 6000
        request.downsample(DownsampleStrategy.CENTER_INSIDE).submit(6000, 6000).get()
    }
}

/** 這張圖是不是大到「原尺寸載入」時會被縮小（超過約 4000 萬像素） */
fun Context.azuIsShrunkForEdit(uri: Uri): Boolean {
    val (w, h) = azuImageSize(uri)
    return w > 0 && h > 0 && w.toLong() * h > AZU_MAX_EDIT_PIXELS
}

private fun Context.azuImageSize(uri: Uri): Pair<Int, Int> {
    return try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (uri.scheme == "file") {
            BitmapFactory.decodeFile(File(uri.path!!).absolutePath, opts)
        } else {
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
        opts.outWidth to opts.outHeight
    } catch (e: Exception) {
        0 to 0
    }
}
