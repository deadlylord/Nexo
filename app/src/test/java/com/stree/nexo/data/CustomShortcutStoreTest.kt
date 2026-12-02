package com.stree.nexo.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CustomShortcutStoreTest {

    @Test
    fun defaultsBareHostsToHttps() {
        assertEquals("https://example.com", CustomShortcutStore.normalizeTargetUrl("  example.com  "))
    }

    @Test
    fun allowsSafeExternalAndInternalSchemes() {
        assertEquals("https://openai.com", CustomShortcutStore.normalizeTargetUrl("https://openai.com"))
        assertEquals("mailto:test@example.com", CustomShortcutStore.normalizeTargetUrl("mailto:test@example.com"))
        assertEquals("nexo-pair://open?first=a&second=b", CustomShortcutStore.normalizeTargetUrl("nexo-pair://open?first=a&second=b"))
        assertEquals("nexo-contact://call?phone=123", CustomShortcutStore.normalizeTargetUrl("nexo-contact://call?phone=123"))
    }

    @Test
    fun rejectsUnsafeSchemes() {
        assertEquals("", CustomShortcutStore.normalizeTargetUrl("javascript:alert(1)"))
        assertEquals("", CustomShortcutStore.normalizeTargetUrl("file:///etc/passwd"))
        assertEquals("", CustomShortcutStore.normalizeTargetUrl("content://com.android.contacts/data/1"))
        assertEquals("", CustomShortcutStore.normalizeTargetUrl("intent:#Intent;end"))
        assertEquals("", CustomShortcutStore.normalizeTargetUrl("   "))
    }
}
