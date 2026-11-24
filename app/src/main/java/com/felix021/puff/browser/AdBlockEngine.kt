package com.felix021.puff.browser

/**
 * 广告拦截引擎：EasyList 子集匹配。
 *
 * 解析范围：
 * - `||domain^`（可带 $third-party 等选项）→ 整域拦截（含子域）
 * - `||domain/path`（可带 `*` 通配、`^` 分隔符）→ 路径级拦截，URL 从 host 后开始匹配
 * - `@@||domain^` / `@@||domain/path` → 例外放行
 * - `##selector` → 全站通用的元素隐藏
 * - `domain##selector`（支持多域、`~domain` 排除、`#@#` 例外）→ 按站点元素隐藏
 * 其余（纯关键词、正则、AdGuard `#?#`）不解析；`$domain=`/`$document`/`$popup` 等
 * 与请求上下文强相关的选项规则跳过，避免误伤。
 *
 * 数据是不可变快照，更新时整体原子替换，请求热路径无锁。
 */
class AdBlockEngine {

    data class Data(
        val blockedDomains: Set<String> = emptySet(),
        val allowedDomains: Set<String> = emptySet(),
        /** host 后缀 -> 路径匹配模式（从紧跟 host 的位置开始，如 "/ad/"、以 * 通配开头） */
        val blockedPaths: Map<String, List<String>> = emptyMap(),
        val allowedPaths: Map<String, List<String>> = emptyMap(),
        /** 域名 -> 元素隐藏选择器 */
        val cssByDomain: Map<String, List<String>> = emptyMap(),
        /** 域名 -> 该域名下不生效的选择器（`#@#` 例外，对通用规则也生效） */
        val cssExceptions: Map<String, List<String>> = emptyMap(),
        /** 域名 -> 该域名下不生效的选择器（`~` 排除，只对域名规则生效） */
        val cssDomainExceptions: Map<String, List<String>> = emptyMap(),
        /** 全站通用的元素隐藏选择器（无域名的 `##sel`） */
        val genericCss: List<String> = emptyList(),
        val ruleCount: Int = 0,
    )

    @Volatile
    var data: Data = Data()
        private set

    /** 通用选择器拼好的 CSS（无例外时直接复用，避免每页重拼） */
    @Volatile
    private var genericCssText: String = ""

    /** host -> 该 host 的域名级 CSS；只缓存小串，通用部分共享 */
    private val cssCache = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 64
    }

    fun replace(d: Data) {
        genericCssText = buildCss(d.genericCss)
        synchronized(cssCache) { cssCache.clear() }
        data = d
    }

    /** 请求拦截判定：例外优先（域级、路径级），再看黑名单 */
    fun shouldBlock(url: String): Boolean {
        val (host, target) = hostAndTarget(url) ?: return false
        val d = data
        if (matchesDomain(d.allowedDomains, host)) return false
        if (matchesPath(d.allowedPaths, host, target)) return false
        if (matchesDomain(d.blockedDomains, host)) return true
        return matchesPath(d.blockedPaths, host, target)
    }

    /** 当前站点（含子域）命中的元素隐藏 CSS；无命中返回空串 */
    fun hideCss(host: String): String {
        if (host.isEmpty()) return ""
        val key = host.lowercase()
        synchronized(cssCache) { cssCache[key]?.let { return it } }
        val d = data
        val globalExc = HashSet<String>()
        walkParents(key) { h -> d.cssExceptions[h]?.let { globalExc.addAll(it) } }
        val domainExc = HashSet<String>()
        walkParents(key) { h -> d.cssDomainExceptions[h]?.let { domainExc.addAll(it) } }
        val domainSels = LinkedHashSet<String>()
        walkParents(key) { h -> d.cssByDomain[h]?.let { domainSels.addAll(it) } }
        domainSels.removeAll(globalExc)
        domainSels.removeAll(domainExc)
        val generic = if (globalExc.isEmpty()) genericCssText else buildCss(d.genericCss, globalExc)
        val css = generic + buildCss(domainSels)
        synchronized(cssCache) { cssCache[key] = css }
        return css
    }

    /** 当前站点命中的选择器列表（调试/测试用） */
    fun hideSelectors(host: String): List<String> {
        if (host.isEmpty()) return emptyList()
        val d = data
        val globalExc = HashSet<String>()
        walkParents(host.lowercase()) { h -> d.cssExceptions[h]?.let { globalExc.addAll(it) } }
        val domainExc = HashSet<String>()
        walkParents(host.lowercase()) { h -> d.cssDomainExceptions[h]?.let { domainExc.addAll(it) } }
        val out = LinkedHashSet<String>()
        out.addAll(d.genericCss)
        walkParents(host.lowercase()) { h -> d.cssByDomain[h]?.let { out.addAll(it) } }
        out.removeAll(globalExc)
        out.removeAll(domainExc)
        return out.toList()
    }

    private fun buildCss(sels: Collection<String>, excluded: Set<String> = emptySet()): String {
        if (sels.isEmpty()) return ""
        val filtered = ArrayList<String>(sels.size)
        for (s in sels) if (s.isNotEmpty() && s !in excluded) filtered.add(s)
        if (filtered.isEmpty()) return ""
        // 每 50 条一条规则：坏选择器只影响所在块
        return filtered.chunked(50).joinToString("") { chunk ->
            chunk.joinToString(",") + "{display:none!important;visibility:hidden!important;}"
        }
    }

    private inline fun walkParents(host: String, action: (String) -> Unit) {
        var h = host
        while (true) {
            action(h)
            val i = h.indexOf('.')
            if (i < 0) return
            h = h.substring(i + 1)
        }
    }

    fun matchesDomain(set: Set<String>, host: String): Boolean {
        var h = host
        while (true) {
            if (h in set) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }

    private fun matchesPath(map: Map<String, List<String>>, host: String, target: String): Boolean {
        var h = host
        while (true) {
            val patterns = map[h]
            if (patterns != null) {
                for (p in patterns) if (globMatch(target, p)) return true
            }
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }

    /**
     * 提取 host 与「host 之后、fragment 之前」的部分（`/a/b?x=1` 或 `?x=1`）。
     * 不用 android.net.Uri，保证纯 JVM 单测可跑。
     */
    private fun hostAndTarget(url: String): Pair<String, String>? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val after = url.substring(schemeEnd + 3)
        var end = after.length
        for (i in after.indices) {
            val c = after[i]
            if (c == '/' || c == '?' || c == '#') {
                end = i
                break
            }
        }
        var authority = after.substring(0, end)
        val at = authority.lastIndexOf('@')
        if (at >= 0) authority = authority.substring(at + 1)
        val colon = authority.lastIndexOf(':')
        if (colon >= 0 && authority.substring(colon + 1).all { it.isDigit() }) {
            authority = authority.substring(0, colon)
        }
        if (authority.isEmpty()) return null
        val target = after.substring(end).substringBefore('#')
        return authority.lowercase() to target
    }

    /**
     * ABP 模式匹配：`*` 任意串，`^` 分隔符（非字母数字、`-_.%` 或串尾）。
     * 模式不要求匹配到 URL 末尾（未加 `|` 的规则即子串语义）。
     */
    private fun globMatch(s: String, p: String): Boolean {
        if (p.indexOf('*') < 0 && p.indexOf('^') < 0) return s.startsWith(p)
        val pl = p.length
        val memo = HashMap<Int, Boolean>()
        fun m(si: Int, pi: Int): Boolean {
            if (pi == pl) return true
            val key = si * (pl + 1) + pi
            memo[key]?.let { return it }
            val r = when (p[pi]) {
                '*' -> {
                    var k = si
                    var ok = false
                    while (true) {
                        if (m(k, pi + 1)) { ok = true; break }
                        if (k >= s.length) break
                        k++
                    }
                    ok
                }
                '^' -> (si == s.length && m(si, pi + 1)) ||
                    (si < s.length && isSeparator(s[si]) && m(si + 1, pi + 1))
                else -> si < s.length && s[si] == p[pi] && m(si + 1, pi + 1)
            }
            memo[key] = r
            return r
        }
        return m(0, 0)
    }

    private fun isSeparator(c: Char): Boolean =
        !(c.isLetterOrDigit() || c == '-' || c == '_' || c == '.' || c == '%')

    companion object {

        /** 与请求上下文强相关的选项：跳过整条规则（无法在当前实现里精确判定） */
        private val SKIP_OPTIONS = listOf(
            "domain=", "document", "popup", "csp=", "redirect=", "removeparam",
            "rewrite", "elemhide", "generichide", "jsinject",
        )

        /** 旧 WebView 不支持或会整块失效的选择器语法 */
        private val BAD_SELECTOR = listOf(
            ":has(", ":is(", ":where(", ":contains(", ":-abp-", ":style(", ":remove(",
            ":upward(", ":watch-attr(", ":xpath(", ":matches-", ":min-text-length(",
            ":others(", ":if(", ":nth-ancestor(", ":shadow(", ":matches-path(", "+js(",
            "{", "}", ";", "@",
        )

        /** 解析 EasyList 文本（可多份合并传入） */
        fun parse(texts: List<String>): Data {
            val blocked = HashSet<String>(65536)
            val allowed = HashSet<String>(2048)
            val blockedPaths = HashMap<String, MutableList<String>>(4096)
            val allowedPaths = HashMap<String, MutableList<String>>(512)
            val css = HashMap<String, MutableList<String>>(8192)
            val cssExc = HashMap<String, MutableList<String>>(1024)
            val cssDomainExc = HashMap<String, MutableList<String>>(1024)
            val generic = LinkedHashSet<String>(16384)
            var count = 0

            for (text in texts) {
                for (raw in text.lineSequence()) {
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("!")) continue
                    when {
                        line.startsWith("@@||") -> {
                            val rule = parseNetworkRule(line.substring(4)) ?: continue
                            if (rule.path == null) {
                                allowed.add(rule.domain)
                            } else {
                                allowedPaths.getOrPut(rule.domain) { ArrayList() }.add(rule.path)
                            }
                            count++
                        }
                        line.startsWith("||") -> {
                            val rule = parseNetworkRule(line.substring(2)) ?: continue
                            if (rule.path == null) {
                                blocked.add(rule.domain)
                            } else {
                                blockedPaths.getOrPut(rule.domain) { ArrayList() }.add(rule.path)
                            }
                            count++
                        }
                        // #@# 元素隐藏例外（必须先于 ## 判断，且 #?# 等跳过）
                        line.contains("#@#") -> {
                            val idx = line.indexOf("#@#")
                            val domains = parseDomains(line.substring(0, idx)).first
                            if (domains.isEmpty()) continue
                            val sels = splitSelectors(line.substring(idx + 3))
                                .filter { isUsableSelector(it) }
                            for (d in domains) for (sel in sels) {
                                cssExc.getOrPut(d) { ArrayList() }.add(sel)
                                count++
                            }
                        }
                        line.contains("##") -> {
                            if (line.contains("#?#") || line.contains("#$#")) continue
                            val idx = line.indexOf("##")
                            val (pos, neg) = parseDomains(line.substring(0, idx))
                            val sels = splitSelectors(line.substring(idx + 2))
                                .filter { isUsableSelector(it) }
                            if (sels.isEmpty()) continue
                            if (pos.isEmpty()) {
                                // 纯通用规则；带 ~ 时既通用又对例外域关闭
                                generic.addAll(sels)
                                for (n in neg) for (sel in sels) {
                                    cssExc.getOrPut(n) { ArrayList() }.add(sel)
                                }
                            } else {
                                for (d in pos) for (sel in sels) {
                                    css.getOrPut(d) { ArrayList() }.add(sel)
                                }
                                // ~ 只排除本条域名规则，不影响同选择器的通用规则
                                for (n in neg) for (sel in sels) {
                                    cssDomainExc.getOrPut(n) { ArrayList() }.add(sel)
                                }
                            }
                            count += sels.size
                        }
                    }
                }
            }
            // 例外与黑名单重叠时以例外为准
            blocked.removeAll(allowed)
            return Data(
                blocked, allowed, blockedPaths, allowedPaths,
                css, cssExc, cssDomainExc, generic.toList(), count,
            )
        }

        private data class NetRule(val domain: String, val path: String?)

        /** `domain^` / `domain/path`（已去掉前导 ||，$选项 在此剥离） */
        private fun parseNetworkRule(body: String): NetRule? {
            val dollar = body.indexOf('$')
            val core = if (dollar >= 0) body.substring(0, dollar) else body
            val options = if (dollar >= 0) body.substring(dollar + 1) else ""
            if (options.isNotEmpty() && SKIP_OPTIONS.any { options.contains(it) }) return null
            var end = 0
            while (end < core.length &&
                (core[end].isLetterOrDigit() || core[end] == '.' || core[end] == '-')
            ) end++
            if (end == 0) return null
            val domain = core.substring(0, end).lowercase()
            if (!domain.isValidDomain()) return null
            var rest = core.substring(end)
            if (rest.startsWith("^")) rest = rest.substring(1)
            if (rest.isEmpty()) return NetRule(domain, null)
            // 路径模式必须以 / ? * 开始（"?x=" 是紧跟 host 的查询串）
            if (!(rest.startsWith("/") || rest.startsWith("?") || rest.startsWith("*"))) return null
            if (rest.contains('|')) return null
            return NetRule(domain, rest)
        }

        /** 逗号分隔的域名列表，支持 ~ 排除前缀；无效域名（含通配）跳过 */
        private fun parseDomains(text: String): Pair<List<String>, List<String>> {
            val pos = ArrayList<String>(2)
            val neg = ArrayList<String>(2)
            for (part in text.split(',')) {
                var p = part.trim().lowercase()
                if (p.isEmpty()) continue
                val negative = p.startsWith("~")
                if (negative) p = p.substring(1)
                if (!p.isValidDomain()) continue
                if (negative) neg.add(p) else pos.add(p)
            }
            return pos to neg
        }

        /** 顶层逗号分割选择器列表（括号/引号内的逗号不拆） */
        private fun splitSelectors(text: String): List<String> {
            val out = ArrayList<String>(4)
            val sb = StringBuilder()
            var depth = 0
            var quote = ' '
            for (c in text) {
                when {
                    quote != ' ' -> {
                        sb.append(c)
                        if (c == quote) quote = ' '
                    }
                    c == '"' || c == '\'' -> {
                        quote = c
                        sb.append(c)
                    }
                    c == '(' || c == '[' -> {
                        depth++
                        sb.append(c)
                    }
                    c == ')' || c == ']' -> {
                        if (depth > 0) depth--
                        sb.append(c)
                    }
                    c == ',' && depth == 0 -> {
                        out.add(sb.toString().trim())
                        sb.setLength(0)
                    }
                    else -> sb.append(c)
                }
            }
            out.add(sb.toString().trim())
            return out.filter { it.isNotEmpty() }
        }

        private fun isUsableSelector(sel: String): Boolean {
            if (sel.isEmpty() || sel.length > 400) return false
            if (sel.startsWith("^")) return false
            if (BAD_SELECTOR.any { sel.contains(it) }) return false
            if (sel.count { it == '"' } % 2 != 0) return false
            if (sel.count { it == '[' } != sel.count { it == ']' }) return false
            return true
        }

        private fun String.isValidDomain(): Boolean =
            isNotEmpty() && length <= 253 &&
                first().isLetterOrDigit() && last().isLetterOrDigit() &&
                all { it.isLetterOrDigit() || it == '.' || it == '-' }
    }
}
