package com.stree.nexo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class PrefsCacheTest {

    @Test
    fun returnsCachedValueWhenRawStringIsUnchanged() {
        val parseCount = AtomicInteger(0)
        val cache = RawStringCache { raw ->
            parseCount.incrementAndGet()
            Collections.unmodifiableList(raw.split(",").filter { it.isNotEmpty() })
        }

        val first = cache.get("a,b")
        val second = cache.get("a,b")

        assertEquals(1, parseCount.get())
        assertSame(first, second)
        assertEquals(listOf("a", "b"), first)
    }

    @Test
    fun reparsesWhenRawStringChangesExternally() {
        val parseCount = AtomicInteger(0)
        val cache = RawStringCache { raw ->
            parseCount.incrementAndGet()
            Collections.unmodifiableList(raw.split(",").filter { it.isNotEmpty() })
        }

        val first = cache.get("a,b")
        val updated = cache.get("a,b,c")

        assertEquals(2, parseCount.get())
        assertEquals(listOf("a", "b"), first)
        assertEquals(listOf("a", "b", "c"), updated)
    }

    @Test
    fun reparsesAfterExplicitInvalidate() {
        val parseCount = AtomicInteger(0)
        val cache = RawStringCache { raw ->
            parseCount.incrementAndGet()
            listOf(raw)
        }

        cache.get("same")
        cache.invalidate()
        cache.get("same")

        assertEquals(2, parseCount.get())
    }
}
