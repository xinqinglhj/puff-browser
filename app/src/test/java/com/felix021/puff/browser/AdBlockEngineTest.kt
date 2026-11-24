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
        ||UPPER.CASE.COM^
        @@||good.example.com^
    """.trimIndent()

    @Test
    fun parsesDomainBlockRules() {
        val d = AdBlockEngine.parse(listOf(sample))
        assertTrue(d.blockedDomains.contains("ads.example.com"))
        assertTrue(d.blockedDomains.contains("tracker.example.net"))
        assertTrue(d.blockedDomains.contains("upper.case.com"))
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
    fun parsesPathRules() {
        val e = AdBlockEngine()
        e.replace(
            AdBlockEngine.parse(
                listOf(
                    "||example.org/path/ad.js",
                    "||cdn.example.com^*/ad",
                    "@@||example.org/path/ok.js",
                ),
            ),
        )
        assertTrue(e.shouldBlock("https://example.org/path/ad.js?v=1"))
        assertTrue(e.shouldBlock("https://example.org/path/ad.js"))
        assertFalse(e.shouldBlock("https://example.org/other/path/ad.js"))
        assertTrue(e.shouldBlock("https://cdn.example.com/x/ad.js"))
        assertFalse(e.shouldBlock("https://cdn.example.com/x/bad.js"))
        // 路径例外优先
        assertFalse(e.shouldBlock("https://example.org/path/ok.js"))
    }

    @Test
    fun skipsRulesWithContextOptions() {
        val d = AdBlockEngine.parse(
            listOf(
                "||a.example.com^${'$'}domain=site.com",
                "||b.example.com^${'$'}document",
                "||c.example.com^${'$'}popup",
                "||ok.example.com^${'$'}third-party",
            ),
        )
        assertFalse(d.blockedDomains.contains("a.example.com"))
        assertFalse(d.blockedDomains.contains("b.example.com"))
        assertFalse(d.blockedDomains.contains("c.example.com"))
        assertTrue(d.blockedDomains.contains("ok.example.com"))
    }

    @Test
    fun parsesGenericCosmeticRules() {
        val e = AdBlockEngine()
        e.replace(
            AdBlockEngine.parse(
                listOf(
                    "##.adsbox",
                    "##div[id^=\"ad_\"]",
                    "example.com#@#.adsbox",
                ),
            ),
        )
        assertTrue(e.hideSelectors("other.com").contains(".adsbox"))
        assertTrue(e.hideSelectors("other.com").contains("div[id^=\"ad_\"]"))
        // #@# 例外对该域及其子域生效
        assertFalse(e.hideSelectors("example.com").contains(".adsbox"))
        assertFalse(e.hideSelectors("sub.example.com").contains(".adsbox"))
        assertTrue(e.hideCss("other.com").contains("display:none!important"))
    }

    @Test
    fun parsesMultiDomainCosmeticRulesWithExclusions() {
        val e = AdBlockEngine()
        e.replace(
            AdBlockEngine.parse(
                listOf(
                    "a.com,b.org##.ad-banner",
                    "sub.a.com##.ad-slot",
                    "~sub.a.com##.promo",
                ),
            ),
        )
        assertTrue(e.hideSelectors("a.com").contains(".ad-banner"))
        assertTrue(e.hideSelectors("b.org").contains(".ad-banner"))
        assertTrue(e.hideSelectors("sub.a.com").contains(".ad-banner"))
        assertTrue(e.hideSelectors("sub.a.com").contains(".ad-slot"))
        // ~ 只排除本条规则，不影响通用 .promo
        assertTrue(e.hideSelectors("a.com").contains(".promo"))
        assertFalse(e.hideSelectors("sub.a.com").contains(".promo"))
        assertTrue(e.hideSelectors("c.org").contains(".promo"))
    }

    @Test
    fun splitsSelectorsInsidePseudoClasses() {
        val e = AdBlockEngine()
        e.replace(
            AdBlockEngine.parse(
                listOf("example.com##.ad-box:not(#ad-banner):not(:empty), .ad-slot"),
            ),
        )
        val sels = e.hideSelectors("example.com")
        assertEquals(
            listOf(".ad-box:not(#ad-banner):not(:empty)", ".ad-slot"),
            sels,
        )
    }

    @Test
    fun skipsUnsupportedSelectors() {
        val d = AdBlockEngine.parse(
            listOf(
                "##div:has(.ad)",
                "##.ok:is(.x)",
                "##+js(set-constant, foo, bar)",
                "##.fine",
            ),
        )
        assertEquals(listOf(".fine"), d.genericCss)
    }

    @Test
    fun parsesBundledRules() {
        val f1 = java.io.File("src/main/assets/adblock/easylist.txt")
        val f2 = java.io.File("src/main/assets/adblock/easylistchina.txt")
        org.junit.Assume.assumeTrue(f1.exists() && f2.exists())
        val started = System.currentTimeMillis()
        val e = AdBlockEngine()
        val d = AdBlockEngine.parse(listOf(f1.readText(), f2.readText()))
        e.replace(d)
        val css = e.hideCss("example.com")
        val ms = System.currentTimeMillis() - started
        println(
            "PuffAD: rules=${d.ruleCount} generic=${d.genericCss.size} " +
                "pathDomains=${d.blockedPaths.size} css=${css.length}B parse=${ms}ms",
        )
        assertTrue(d.ruleCount > 50_000)
        assertTrue(d.genericCss.size > 5_000)
        assertTrue(d.blockedPaths.size > 1_000)
        assertTrue(css.length > 100_000)
        assertTrue(css.contains("display:none!important"))
    }

    @Test
    fun extraRulesBlockInjectedAdNetwork() {
        val f = java.io.File("src/main/assets/adblock/puff_extra.txt")
        org.junit.Assume.assumeTrue(f.exists())
        val e = AdBlockEngine()
        e.replace(AdBlockEngine.parse(listOf(f.readText())))
        // 真实抓包 URL：日期前缀子域 + 非标准端口，按父域命中
        assertTrue(e.shouldBlock("https://24gc.qiq15od.com:8005/d/6707?c=1&n=nxeiwqis"))
        assertTrue(e.shouldBlock("https://24gc.qiq15od.com:8005/cc/6707?abc=def&is_not=1&target=1"))
        assertTrue(e.shouldBlock("https://24g.82gd88v.com:8005/sc/6707?n=nxeiwqis"))
        assertTrue(e.shouldBlock("https://2415gc.nwbu4hw.com:8005/d/6707?t=0.123"))
        assertTrue(e.shouldBlock("https://imgg.coief5g.com/a/1.png"))
        assertTrue(e.shouldBlock("https://241609ahtstyi.grmxqjo.com:9179/y4or5k43cs/1609?x=abc12"))
        assertTrue(e.shouldBlock("https://241609ltlmbeicq.owiuhlr.com:9179/cc/1609?is_not=1&target=1&ty=2"))
        assertTrue(e.shouldBlock("wss://241609mbyhtb.mapjwym.net:29179/1609?e=y4or5k43cs"))
        // 站点自身与正常子资源不受影响
        assertFalse(e.shouldBlock("https://www.xiyilou.com/"))
        assertFalse(e.shouldBlock("https://www.guobayu.com/seo/6191.html"))
        assertFalse(e.shouldBlock("https://mh-ys.cc/"))
        assertFalse(e.shouldBlock("https://mh-ys.cc/static/js/home.js?v=20221110"))
    }

    @Test
    fun extraRulesBlockSiteInjectorPath() {
        val f = java.io.File("src/main/assets/adblock/puff_extra.txt")
        org.junit.Assume.assumeTrue(f.exists())
        val e = AdBlockEngine()
        e.replace(AdBlockEngine.parse(listOf(f.readText())))
        assertTrue(e.shouldBlock("https://mh-ys.cc/models/uummhip_11931_1.js"))
        assertTrue(e.shouldBlock("https://mh-ys.cc/models/uummhip_10505_2.js?v=1"))
        assertFalse(e.shouldBlock("https://mh-ys.cc/static/js/home.js"))
    }

    @Test
    fun extraRulesHideHijackLayerOnlyOnTargetSites() {
        val f = java.io.File("src/main/assets/adblock/puff_extra.txt")
        org.junit.Assume.assumeTrue(f.exists())
        val e = AdBlockEngine()
        e.replace(AdBlockEngine.parse(listOf(f.readText())))
        val sel = "*[style*=\"opacity:0.01\"]"
        val selSpaced = "*[style*=\"opacity: 0.01\"]"
        assertTrue(e.hideSelectors("www.xiyilou.com").contains(sel))
        assertTrue(e.hideSelectors("www.guobayu.com").contains(selSpaced))
        assertFalse(e.hideSelectors("example.com").contains(sel))
        assertTrue(e.hideCss("www.guobayu.com").contains(selSpaced))
    }

    @Test
    fun emptyInputYieldsEmptyData() {
        val d = AdBlockEngine.parse(emptyList())
        assertEquals(0, d.ruleCount)
        assertTrue(d.blockedDomains.isEmpty())
        assertTrue(d.cssByDomain.isEmpty())
        assertTrue(d.genericCss.isEmpty())
    }
}
