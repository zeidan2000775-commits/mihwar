package com.mihwar.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlResolverTest {

    @Test
    fun resolvesLocalhostAndDomainsAndSearchesDecimalOrFilenames() {
        assertEquals("http://localhost:3000", UrlResolver.resolveInput("localhost:3000"))
        assertEquals("https://example.com", UrlResolver.resolveInput("example.com"))
        assertTrue(UrlResolver.resolveInput("3.5").startsWith("https://www.google.com/search?q="))
        assertTrue(UrlResolver.resolveInput("file.txt").startsWith("https://www.google.com/search?q="))
    }

    @Test
    fun respectsSelectedSearchEngine() {
        val url = UrlResolver.resolveInput("mihwar browser", SearchEngine.DUCKDUCKGO)
        assertTrue(url.startsWith("https://duckduckgo.com/?q="))
    }
}
