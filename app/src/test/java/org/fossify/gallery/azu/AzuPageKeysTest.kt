package org.fossify.gallery.azu

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 點子 12/25 B4：看本支援鍵盤和翻頁器 */
class AzuPageKeysTest {
    @Test
    fun pageKeysAndSpace() {
        assertEquals(true, AzuPageKeys.direction(KeyEvent.KEYCODE_PAGE_DOWN, shift = false, rightToLeft = true))
        assertEquals(false, AzuPageKeys.direction(KeyEvent.KEYCODE_PAGE_UP, shift = false, rightToLeft = true))
        assertEquals(true, AzuPageKeys.direction(KeyEvent.KEYCODE_SPACE, shift = false, rightToLeft = false))
        assertEquals(false, AzuPageKeys.direction(KeyEvent.KEYCODE_SPACE, shift = true, rightToLeft = false))
    }

    @Test
    fun arrowsFollowReadingDirection() {
        // 右翻左（日漫）：← 是下一頁
        assertEquals(true, AzuPageKeys.direction(KeyEvent.KEYCODE_DPAD_LEFT, shift = false, rightToLeft = true))
        assertEquals(false, AzuPageKeys.direction(KeyEvent.KEYCODE_DPAD_RIGHT, shift = false, rightToLeft = true))
        // 左翻右：→ 是下一頁
        assertEquals(true, AzuPageKeys.direction(KeyEvent.KEYCODE_DPAD_RIGHT, shift = false, rightToLeft = false))
        assertEquals(false, AzuPageKeys.direction(KeyEvent.KEYCODE_DPAD_LEFT, shift = false, rightToLeft = false))
    }

    @Test
    fun otherKeysAreLeftAlone() {
        assertNull(AzuPageKeys.direction(KeyEvent.KEYCODE_BACK, shift = false, rightToLeft = true))
        assertNull(AzuPageKeys.direction(KeyEvent.KEYCODE_VOLUME_DOWN, shift = false, rightToLeft = true))
        assertNull(AzuPageKeys.direction(KeyEvent.KEYCODE_A, shift = false, rightToLeft = true))
    }
}
