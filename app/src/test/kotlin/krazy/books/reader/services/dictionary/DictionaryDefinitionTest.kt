package krazy.books.reader.services.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryDefinitionTest {

    @Test
    fun `raw definition is kept while rendering is deferred`() {
        val definition = DictionaryDefinition(
            headword = "hello",
            rawDefinition = "<b>Bold</b> &amp; text",
            sourceName = "Test",
            format = DictionaryFormat.STARDICT,
            sourceId = "id"
        )

        assertEquals("<b>Bold</b> &amp; text", definition.rawDefinition)
        assertEquals("Bold & text", definition.definition)
        assertEquals("<b>Bold</b> &amp; text", definition.rawDefinition)
        assertTrue(definition.definition.isNotBlank())
    }

    @Test
    fun `blank definitions render empty`() {
        val definition = DictionaryDefinition(
            headword = "x",
            rawDefinition = "   ",
            sourceName = "Test",
            format = DictionaryFormat.DICT
        )
        assertEquals("", definition.definition)
    }
}
