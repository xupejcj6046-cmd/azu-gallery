package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 點子 12/25 A4：全形數字的檔名（第１話、第１０話）要照數字大小排 */
class AzuNaturalOrderTest {
    private fun sorted(vararg names: String) = names.sortedWith(NaturalOrder)

    @Test
    fun fullWidthDigitsSortByValue() {
        assertEquals(
            listOf("第１話", "第２話", "第１０話", "第１１話"),
            sorted("第１０話", "第１話", "第１１話", "第２話")
        )
    }

    @Test
    fun mixedHalfAndFullWidthCompareAsNumbers() {
        assertEquals(listOf("第2話", "第１０話", "第11話"), sorted("第11話", "第１０話", "第2話"))
        assertTrue(NaturalOrder.compare("p００９.jpg", "p10.jpg") < 0)
    }

    @Test
    fun halfWidthBehaviourUnchanged() {
        assertEquals(listOf("1", "2", "10", "010"), sorted("10", "010", "2", "1"))
        assertEquals(listOf("a1", "A2", "a10"), sorted("a10", "A2", "a1"))
    }
}
