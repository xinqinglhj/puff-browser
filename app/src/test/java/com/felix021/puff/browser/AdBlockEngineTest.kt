package com.felix021.puff.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockEngineTest {

    private val sample = """
        ! comment
        ||ads.example.com^
        ||tracker.example.net^${'$'}third-party
        ||example.org/path/ad.js
        @@||good.example.com^
        example.com##.ad-banner
        example.com##.ad-slot, .promo-box
        bad.com##div#ad
        ||UPPER.CASE.COM^
    """.trimIndent()

    @Test
    fun parsesDomainBlockRules() {
        val d = AdBlockEngine.parse(listOf(sample))
        assertTrue(d.blockedDomains.contains("ads.example.com"))
        assertTrue(d.blockedDomains.contains("tracker.example.net"))
        assertTrue(d.blockedDomains.contains("upper.case.com"))
        // 路径级规则不解析
        assertFalse(d.blockedDomains.contains("example.org"))
    }

    @Test
    fun allowedRulesWinOverBlocked() {
        val d = AdBlockEngine.parse(
            listOf(
                "||double.example.com^",
                "@@||double.example.com^",
            ),
        )
        assertFalse(d.blockedDomains.contains("double.example.com"))
        assertTrue(d.allowedDomains.contains("double.example.com"))
    }

    @Test
    fun parsesElementHidingSelectors() {
        val d = AdBlockEngine.parse(listOf(sample))
        assertEquals(listOf(".ad-banner", ".ad-slot", ".promo-box"), d.cssByDomain["example.com"])
        // 复杂选择器（:has）跳过
        assertFalse(d.cssByDomain.containsKey("bad.com"))
    }

    @Test
    fun emptyInputYieldsEmptyData() {
        val d = AdBlockEngine.parse(emptyList())
        assertEquals(0, d.ruleCount)
        assertTrue(d.blockedDomains.isEmpty())
        assertTrue(d.cssByDomain.isEmpty())
    }
}
