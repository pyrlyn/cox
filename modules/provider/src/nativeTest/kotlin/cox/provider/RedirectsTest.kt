package cox.provider

import kotlin.test.Test
import kotlin.test.assertEquals

class RedirectsTest {
    @Test
    fun anAbsoluteLocationIsTakenAsWritten() {
        assertEquals("http://other.test/x", redirectTarget("https://h.test/a/b?q=1", "http://other.test/x"))
    }

    @Test
    fun aRelativeLocationResolvesAgainstTheUrlItCameFrom() {
        assertEquals("https://h.test/c", redirectTarget("https://h.test/a/b?q=1", "/c"))
        assertEquals("https://h.test/a/c?r=2", redirectTarget("https://h.test/a/b?q=1#f", "c?r=2"))
        assertEquals("https://cdn.test/d", redirectTarget("https://h.test/a/b", "//cdn.test/d"))
    }
}
