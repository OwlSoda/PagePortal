package com.owlsoda.pageportal.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HtmlDescriptionTextTest {

    @Test
    fun `formats Storyteller HTML descriptions without raw tags and preserves styled spans`() {
        val html = "<p><b>Dune</b> is an <i>epic</i> sci-fi novel.</p><p>Set on Arrakis.</p>"
        val formatted = formatDescriptionHtml(html)

        assertFalse("Raw <b> tag must not remain", formatted.text.contains("<b>"))
        assertFalse("Raw <p> tag must not remain", formatted.text.contains("<p>"))
        assertTrue(formatted.text.contains("Dune"))
        assertTrue(formatted.text.contains("Set on Arrakis."))
        assertTrue("Expected bold/italic span styles", formatted.spanStyles.isNotEmpty())
    }

    @Test
    fun `leaves plain text descriptions intact`() {
        val plain = "A plain description with no markup."
        val formatted = formatDescriptionHtml(plain)
        assertTrue(formatted.text == plain)
    }
}
