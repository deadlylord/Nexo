package com.stree.nexo.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhatsAppLinksTest {

    @Test
    fun parsesValidInternationalNumbers() {
        assertEquals("573001234567", WhatsAppLinks.parseInternationalDigits("+57 300-123-4567"))
        assertEquals("5491155551234", WhatsAppLinks.parseInternationalDigits("0054 (9) 11 5555-1234"))
    }

    @Test
    fun rejectsMalformedOrInjectedInput() {
        assertNull(WhatsAppLinks.parseInternationalDigits("+0123456789"))
        assertNull(WhatsAppLinks.parseInternationalDigits("+12345"))
        assertNull(WhatsAppLinks.parseInternationalDigits("+573001234567&text=injected"))
        assertNull(WhatsAppLinks.parseInternationalDigits("3001234567"))
        assertNull(WhatsAppLinks.parseInternationalDigits("   "))
    }
}
