package com.felix021.puff.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ProxyRulesTest {

    @Test
    fun parsesAutoProxyRules() {
        val raw = """
            ! comment
            [AutoProxy 0.2.9]
            ||google.com^
            @@||baidu.com^
            ||example.org^${'$'}third-party
            plain.example.net
            not a rule
        """.trimIndent()
        val r = ProxyRepository.parseRules(raw)
        assertEquals(
            listOf("google.com" to "proxy", "baidu.com" to "direct", "example.org" to "proxy", "plain.example.net" to "proxy"),
            r.rules.map { it.pattern to it.action },
        )
        assertEquals(1, r.skipped)
    }

    @Test
    fun deduplicatesPatterns() {
        val r = ProxyRepository.parseRules("||a.com^\n||A.com^\n@@||a.com^")
        assertEquals(1, r.rules.size)
        assertEquals("proxy", r.rules[0].action)
    }

    @Test
    fun invalidLinesAreSkipped() {
        val r = ProxyRepository.parseRules("||bad domain^\n||ok.com^")
        assertEquals(1, r.rules.size)
        assertEquals("ok.com", r.rules[0].pattern)
        assertEquals(1, r.skipped)
    }
}
