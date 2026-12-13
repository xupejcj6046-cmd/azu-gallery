package org.fossify.gallery.azu

/**
 * Azu 相簿：編輯器「調整」那排選項（亮度、對比…）的顏色。只用位元運算，不用 android.graphics.Color，方便寫單元測試。
 * - 沒選中：細邊框（文字顏色、約 45% 不透明），文字用原本的文字顏色，不調暗。
 * - 選中：用主題主色填底、文字加粗，文字顏色挑跟填底對比最大的黑或白（主色可以被使用者改成任何顏色）。
 * 文字顏色跟著主題（深色主題是淺灰、淺色主題是深灰），所以邊框在兩種主題都看得到。
 */
object AzuChipColors {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val BLACK = 0xFF000000.toInt()

    /** 邊框的不透明度（0～255） */
    const val BORDER_ALPHA = 0x73

    /** 分隔線的不透明度（0～255） */
    const val DIVIDER_ALPHA = 0x59

    /** 按下去時的水波紋不透明度（0～255） */
    const val RIPPLE_ALPHA = 0x33

    fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    fun border(textColor: Int): Int = withAlpha(textColor, BORDER_ALPHA)

    fun divider(textColor: Int): Int = withAlpha(textColor, DIVIDER_ALPHA)

    fun ripple(textColor: Int): Int = withAlpha(textColor, RIPPLE_ALPHA)

    /** 選中的填底：主色，強制不透明（主色有透明度的話，疊在照片上會看不清楚） */
    fun selectedFill(primary: Int): Int = withAlpha(primary, 0xFF)

    /** 選中時的文字顏色：黑白之中跟填底對比比較大的那個（任何顏色至少 4.5:1） */
    fun onFill(fill: Int): Int {
        val solid = withAlpha(fill, 0xFF)
        return if (contrast(solid, WHITE) >= contrast(solid, BLACK)) WHITE else BLACK
    }

    /** WCAG 相對亮度（不看透明度） */
    fun luminance(color: Int): Double {
        fun ch(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)
    }

    /** WCAG 對比值（1～21） */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
