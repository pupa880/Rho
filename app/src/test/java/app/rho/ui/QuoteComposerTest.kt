package app.rho.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.MessageRole
import app.rho.ui.components.QUOTE_PLACEHOLDER_CHAR
import app.rho.ui.components.QuoteComposer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteComposerTest {

    @Test
    fun insertMultipleQuotes_withTextBeforeBetweenAndAfter_roundTripsBlocks() {
        var state = QuoteComposer.insertQuote(
            currentValue = TextFieldValue("关于", selection = TextRange(2)),
            currentQuotes = emptyList(),
            quotedText = "第一段引用的内容有点长超过十个字",
        )
        state = QuoteComposer.applyChange(
            oldValue = state.value,
            newValue = TextFieldValue(state.value.text + "和", selection = TextRange(state.value.text.length + 1)),
            oldQuotes = state.quotes,
        )
        state = QuoteComposer.insertQuote(
            currentValue = state.value,
            currentQuotes = state.quotes,
            quotedText = "第二段引用",
        )
        state = QuoteComposer.applyChange(
            oldValue = state.value,
            newValue = TextFieldValue(state.value.text + "你怎么看？", selection = TextRange(state.value.text.length + 5)),
            oldQuotes = state.quotes,
        )

        val blocks = QuoteComposer.toContentBlocks(state.value.text, state.quotes)
        assertEquals(5, blocks.size)
        assertEquals("关于", (blocks[0] as ContentBlock.TextBlock).text)
        assertEquals("第一段引用的内容有点长超过十个字", (blocks[1] as ContentBlock.QuoteBlock).text)
        assertEquals("和", (blocks[2] as ContentBlock.TextBlock).text)
        assertEquals("第二段引用", (blocks[3] as ContentBlock.QuoteBlock).text)
        assertEquals("你怎么看？", (blocks[4] as ContentBlock.TextBlock).text)

        val msg = ChatMessage(role = MessageRole.USER, blocks = blocks)
        assertTrue(msg.plainText.contains("\"第一段引用的内容有点长超过十个字\""))
        assertTrue(msg.plainText.contains("\"第二段引用\""))

        val restored = QuoteComposer.fromContentBlocks(blocks)
        assertEquals(2, restored.quotes.size)
        assertEquals(state.value.text, restored.value.text)
    }

    @Test
    fun insertQuote_trimsLeadingAndTrailingWhitespaceAndNewlines() {
        val state = QuoteComposer.insertQuote(
            currentValue = TextFieldValue(""),
            currentQuotes = emptyList(),
            quotedText = "\n  \u3000\t第一行\n第二行\u00A0  \n",
        )
        assertEquals(1, state.quotes.size)
        assertEquals("第一行\n第二行", state.quotes.single().text)
        assertEquals("\u00A0\u00A0❝\u00A0第一行\u00A0第二行\u00A0❞\u00A0\u00A0", QuoteComposer.formatChipText(state.quotes.single().text))
        assertEquals("第一行 第二行", QuoteComposer.formatPreviewLine("\n\n  第一行\n第二行  \n"))
    }

    @Test
    fun applyChange_deletesEntireQuoteAtomically_andStripsPastedPlaceholders() {
        var state = QuoteComposer.insertQuote(TextFieldValue(""), emptyList(), "Quote A")
        state = QuoteComposer.insertQuote(state.value, state.quotes, "Quote B")
        assertEquals(2, state.quotes.size)

        // Backspace removes the second quote placeholder completely
        val afterBackspace = QuoteComposer.applyChange(
            oldValue = state.value,
            newValue = TextFieldValue(state.value.text.dropLast(1), selection = TextRange(1)),
            oldQuotes = state.quotes,
        )
        assertEquals(1, afterBackspace.quotes.size)
        assertEquals("Quote A", afterBackspace.quotes.single().text)

        // Pasting literal placeholder chars is stripped so invariants never break
        val pasted = afterBackspace.value.text + "hi" + QUOTE_PLACEHOLDER_CHAR + "!"
        val afterPaste = QuoteComposer.applyChange(
            oldValue = afterBackspace.value,
            newValue = TextFieldValue(pasted, selection = TextRange(pasted.length)),
            oldQuotes = afterBackspace.quotes,
        )
        assertEquals(1, afterPaste.quotes.size)
        assertEquals(1, afterPaste.value.text.count { it == QUOTE_PLACEHOLDER_CHAR })
        assertTrue(afterPaste.value.text.endsWith("hi!"))
    }

    @Test
    fun buildTransformed_satisfiesStrictOffsetMappingInvariants() {
        val q1 = "早上好呀！这是第一条比较长的回复内容"
        val q2 = "登录界面"
        var state = QuoteComposer.insertQuote(TextFieldValue("前", TextRange(1)), emptyList(), q1)
        state = QuoteComposer.applyChange(
            oldValue = state.value,
            newValue = TextFieldValue(state.value.text + "中", TextRange(state.value.text.length + 1)),
            oldQuotes = state.quotes,
        )
        state = QuoteComposer.insertQuote(state.value, state.quotes, q2)
        state = QuoteComposer.applyChange(
            oldValue = state.value,
            newValue = TextFieldValue(state.value.text + "后", TextRange(state.value.text.length + 1)),
            oldQuotes = state.quotes,
        )

        val raw = AnnotatedString(state.value.text)
        val transformed = QuoteComposer.buildTransformed(raw, state.quotes, Color.Black, Color.Gray)
        val spans = transformed.spans
        val mapping = transformed.offsetMapping

        assertEquals(2, spans.size)
        assertEquals(0, mapping.originalToTransformed(0))
        assertEquals(0, mapping.transformedToOriginal(0))
        assertEquals(transformed.text.length, mapping.originalToTransformed(raw.length))
        assertEquals(raw.length, mapping.transformedToOriginal(transformed.text.length))

        var prevT = 0
        for (i in 0..raw.length) {
            val t = mapping.originalToTransformed(i)
            assertTrue("orig->trans out of bounds at $i: $t", t in 0..transformed.text.length)
            assertTrue("orig->trans not monotonic at $i", t >= prevT)
            prevT = t
        }
        var prevO = 0
        for (j in 0..transformed.text.length) {
            val o = mapping.transformedToOriginal(j)
            assertTrue("trans->orig out of bounds at $j: $o", o in 0..raw.length)
            assertTrue("trans->orig not monotonic at $j", o >= prevO)
            prevO = o
        }
    }
}
