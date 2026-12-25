package org.fossify.gallery.azu

import android.view.KeyEvent

/**
 * 看本用鍵盤、藍牙翻頁器翻頁（點子 12/25 B4）。翻頁器大多送 ← →、PageUp／PageDown、空白鍵。
 * 左右鍵跟點畫面兩側一樣照「右翻左」決定方向：右翻左時按 ← 是下一頁。
 * 純邏輯，見 test/AzuPageKeysTest。
 */
object AzuPageKeys {
    /** true＝下一頁、false＝上一頁、null＝不是翻頁鍵 */
    fun direction(keyCode: Int, shift: Boolean, rightToLeft: Boolean): Boolean? = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> true
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> false
        KeyEvent.KEYCODE_SPACE -> !shift
        KeyEvent.KEYCODE_DPAD_LEFT -> rightToLeft
        KeyEvent.KEYCODE_DPAD_RIGHT -> !rightToLeft
        else -> null
    }
}
