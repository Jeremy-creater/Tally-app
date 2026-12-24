package app.tally.core.ocr

import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class CtcDecoderTest {
    private val digits = CtcDecoder(listOf("1", "0", "."))

    // 类别 0 是空白符，1..3 是字典里的字。
    @Test
    fun repeatsMergeAndBlankSeparatesEqualCharacters() {
        val frames = intArrayOf(1, 1, 0, 2, 2, 0, 2, 3, 3, 2, 0, 2)
        assertEquals("100.00", digits.decode(frames))
    }

    @Test
    fun emptyAndAllBlankDecodeToEmptyText() {
        assertEquals("", digits.decode(intArrayOf()))
        assertEquals("", digits.decode(intArrayOf(0, 0, 0)))
    }

    @Test
    fun classAfterTheLastDictionaryEntryIsASpace() {
        val letters = CtcDecoder(listOf("a", "b"))
        assertEquals("a b", letters.decode(intArrayOf(1, 3, 2)))
    }

    @Test
    fun anyStringSurvivesEncodingWithRepeatsAndBlanks() {
        val dictionary = listOf("0", "1", "2", ".", "元", "买")
        val decoder = CtcDecoder(dictionary)
        val alphabet = dictionary + " "
        val cases = arbitrary {
            val length = Arb.int(0..40).bind()
            val text = mutableListOf<Int>()
            repeat(length) {
                // 一半概率重复上一个字，造出 "0000" 这样的连续相同字符。
                val same = text.isNotEmpty() && Arb.boolean().bind()
                text += if (same) text.last() else Arb.int(1..alphabet.size).bind()
            }
            val frames = mutableListOf<Int>()
            text.forEachIndexed { i, index ->
                if ((i > 0 && text[i - 1] == index) || Arb.boolean().bind()) frames += 0
                repeat(Arb.int(1..4).bind()) { frames += index }
            }
            text.joinToString("") { alphabet[it - 1] } to frames.toIntArray()
        }
        runBlocking { checkAll(500, cases) { (text, frames) -> assertEquals(text, decoder.decode(frames)) } }
    }
}
