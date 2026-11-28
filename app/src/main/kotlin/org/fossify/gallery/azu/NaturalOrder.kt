package org.fossify.gallery.azu

/**
 * Azu 相簿：檔名「自然排序」。
 * - 數字照數值大小排：1, 2, 10（不會變成 1, 10, 2）；01 和 1 一樣大。
 * - 其他字元不分大小寫，照字元碼順序排（中文、日文也是照字元順序）。
 */
object NaturalOrder : Comparator<String> {
    private fun Char.isAsciiDigit() = this in '0'..'9'

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isAsciiDigit() && cb.isAsciiDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isAsciiDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isAsciiDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val byValue = na.compareTo(nb)
                if (byValue != 0) return byValue
                val byZeros = (ei - i) - (ej - j)
                if (byZeros != 0) return byZeros
                i = ei
                j = ej
            } else {
                val la = ca.lowercaseChar()
                val lb = cb.lowercaseChar()
                if (la != lb) return la.compareTo(lb)
                i++
                j++
            }
        }
        val byRest = (a.length - i) - (b.length - j)
        return if (byRest != 0) byRest else a.compareTo(b)
    }
}
