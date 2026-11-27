package com.felix021.puff.browser

import org.json.JSONObject

/** 注入页面的 JS 脚本（注意：脚本内避免反引号和 $ 符号） */
object JsScripts {

    /**
     * 登录表单捕获：submit 事件 + 回车兜底；单密码框且非 new-password 才上报。
     * [nonce] 每份主文档一份（TabManager 维护），跨域 iframe 拿不到它，无法伪造上报。
     */
    fun captureHook(nonce: String): String {
        val n = JSONObject.quote(nonce)
        return """
        (function () {
          var NONCE = $n;
          function install(doc) {
            var w = doc.defaultView;
            if (!w || w.__nvHooked) return;
            w.__nvHooked = true;
            function collect(scope) {
              try {
                var pws = scope.querySelectorAll('input[type=password]');
                if (pws.length !== 1) return null;
                var pw = pws[0];
                if (!pw.value || pw.autocomplete === 'new-password') return null;
                var u = scope.querySelector('input[autocomplete=username i], input[type=email], ' +
                  'input[name*=user i], input[name*=mail i], input[name*=login i], input[name*=account i], ' +
                  'input[type=tel], input[type=text]');
                return { username: u ? u.value : '', password: pw.value };
              } catch (e) { return null; }
            }
            function report(scope) {
              try {
                var d = collect(scope);
                if (d && d.password.length >= 1) PuffBridge.onCredentials(NONCE, JSON.stringify(d));
              } catch (e) {}
            }
            doc.addEventListener('submit', function (e) { report(e.target || doc); }, true);
            doc.addEventListener('keydown', function (e) {
              if (e.key === 'Enter') setTimeout(function () {
                var f = (e.target && e.target.form) ? e.target.form : doc;
                report(f);
              }, 300);
            }, true);
            // fetch/XHR 登录兜底：点击按钮/提交类元素后延时读一次密码框（无 form 的页面也覆盖）
            doc.addEventListener('click', function (e) {
              var t = e.target;
              var b = t && t.closest ? t.closest('button, input[type=submit], input[type=button], [role=button]') : null;
              if (b) setTimeout(function () {
                var f = b.closest ? (b.closest('form') || doc) : doc;
                report(f);
              }, 500);
            }, true);
          }
          function hookFrames(doc) {
            try {
              var list = doc.querySelectorAll('iframe');
              for (var i = 0; i < list.length; i++) {
                try { install(list[i].contentDocument); } catch (e) {}
              }
            } catch (e) {}
          }
          install(document);
          hookFrames(document);
          // iframe 后加载：延时再挂一次（幂等）
          setTimeout(function () { hookFrames(document); }, 1200);
        })();
    """.trimIndent()
    }

    /**
     * 下载链接拦截：新版 WebView（15x）不再回调 onDownloadStart，
     * 页面层直接捕获常见下载链接交原生处理；扩展名或 download 属性判定。
     */
    fun downloadIntercept(nonce: String): String {
        val n = JSONObject.quote(nonce)
        return """
        (function () {
          if (window.__nvDlHooked) return;
          window.__nvDlHooked = true;
          var NONCE = $n;
          var EXT = /\.(zip|rar|7z|apk|exe|dmg|msi|pdf|tar|gz|tgz|bz2|xz|iso|mp3|flac|wav|mp4|avi|mkv|mov|epub|mobi|torrent|doc|docx|xls|xlsx|ppt|pptx|csv)$/i;
          document.addEventListener('click', function (e) {
            try {
              var t = e.target;
              var a = t && t.closest ? t.closest('a[href]') : null;
              if (!a) return;
              var url = a.href || '';
              if (url.indexOf('http://') !== 0 && url.indexOf('https://') !== 0) return;
              if (!a.hasAttribute('download') && !EXT.test(a.pathname || '')) return;
              e.preventDefault();
              e.stopPropagation();
              PuffBridge.download(NONCE, url);
            } catch (err) {}
          }, true);
        })();
    """.trimIndent()
    }

    /**
     * 独立播放器意图识别：点击播放/剧集时把目标交给原生（开关在原生侧二次校验，可实时切换）。
     * - 文本/类名启发式覆盖「播放、观看、第N集、全集、正片、EP12」等常见形态；
     * - 页面里已有 http(s) 视频源（video/source）直接给媒体地址；
     * - 剧集列表随意图一起上报，供播放器切换集数；
     * - 无 href 的页内播放按钮不拦截，页面自行加载，原生嗅探媒体请求。
     */
    fun videoIntent(nonce: String): String {
        val n = JSONObject.quote(nonce)
        return """
        (function () {
          // 幂等标记由 install() 设；外层不能再先设，否则主文档的 install 直接被跳过
          var NONCE = $n;
          // LOOK 用于「这是不是播放/剧集类可点元素」；EPRE 只用于收集剧集列表，收紧到编号形态
          // 「更新至N集」是目录卡片角标而非播放入口，不能当成播放意图
          var LOOK = /播放|观看|在線看|在线看|立即看|第\s*[0-9一二三四五六七八九十百千零两]+\s*[集话話期季篇]|全\s*[集部]|正片|预告|預告|HD|高清|EP?\s*[0-9]+/i;
          var EPRE = /第\s*([0-9]+|[一二三四五六七八九十百千零两]+)\s*[集话話期季篇回]|^\s*EP?\s*[._-]?\s*([0-9]{1,4})\s*$|^\s*([0-9]{1,4})\s*$/i;
          var CLS = /(^|[\s_-])(play|player|video|episode|bofang|juji)([\s_-]|$)/i;
          var EP = /(^|[\s_-])ep\s*-?\d/i;
          function textOf(el) {
            try {
              var t = el.innerText || el.textContent || '';
              return t.replace(/\s+/g, ' ').trim().slice(0, 40);
            } catch (e) { return ''; }
          }
          function looksPlay(el, text) {
            if (LOOK.test(text)) return true;
            var n = el, i = 0;
            while (n && n.nodeType === 1 && i < 6) {
              var c = (typeof n.className === 'string' ? n.className : '') + ' ' + (n.id || '');
              if (c && (CLS.test(c) || EP.test(c))) return true;
              n = n.parentElement; i++;
            }
            return false;
          }
          function cn2num(s) {
            if (/^[0-9]+$/.test(s)) return parseInt(s, 10);
            var map = {零:0,〇:0,一:1,二:2,两:2,三:3,四:4,五:5,六:6,七:7,八:8,九:9};
            var unit = {十:10,百:100,千:1000};
            var total = 0, cur = 0;
            for (var i = 0; i < s.length; i++) {
              var c = s.charAt(i);
              if (map[c] !== undefined) cur = map[c];
              else if (unit[c]) {
                if (cur === 0) cur = 1;
                total += cur * unit[c];
                cur = 0;
              } else return 0;
            }
            return total + cur;
          }
          function epNum(t) {
            if (!t) return 0;
            var m = t.match(EPRE);
            if (!m) return 0;
            var raw = m[1] || m[2] || m[3];
            if (!raw) return 0;
            var n = cn2num(raw);
            return n > 0 && n < 10000 ? n : 0;
          }
          function mediaInPage(doc) {
            try {
              var list = doc.querySelectorAll('video');
              for (var i = 0; i < list.length; i++) {
                var v = list[i];
                var s = v.currentSrc || v.src || '';
                if (!/^https?:/i.test(s)) {
                  var so = v.querySelector('source[src]');
                  s = so ? so.src : '';
                }
                if (/^https?:/i.test(s)) return s;
              }
            } catch (e) {}
            return '';
          }
          // 剧集列表：只认编号文本；优先「与被点链接同一条线路」的链接（路径前缀 + 纯尾号），
          // 从详情页/列表页点某集时不按当前页（否则多线路站点会串线），去重按集数、升序。
          function episodes(doc, skip) {
            try {
              var loc = doc.location || window.location;
              var here = (loc && loc.href) || '';
              var herePath = (loc && loc.pathname) || '/';
              // 参考路径：被点链接能看出「.../<数字>」时以它为准，否则用当前页
              var refPath = herePath;
              if (skip) {
                try {
                  var sp = new URL(skip, here).pathname;
                  if (/(\d+)(?:\.\w+)?\/?$/.test(sp)) refPath = sp;
                } catch (e) {}
              }
              // /mhyskan/211807-4-1/ -> /mhyskan/211807-4-
              var fam = refPath.replace(/(\d+)(?:\.\w+)?\/?$/, '');
              var dir = refPath.replace(/[^\/]*$/, '');
              var rest = refPath.slice(dir.length);
              var fm = rest.match(/^(\D*?)(\d+)/);
              var stem = fm ? dir + fm[1] + fm[2] : dir;
              var list = doc.querySelectorAll('a[href]');
              var byNum = {}, out = [], loose = [];
              for (var i = 0; i < list.length && i < 4000; i++) {
                var a = list[i];
                var t = textOf(a);
                var num = epNum(t);
                if (!num) continue;
                var h = a.href || '';
                if (!/^https?:/i.test(h)) continue;
                var p;
                try { p = new URL(h, here).pathname; } catch (e) { continue; }
                var cand = { l: t.length > 16 ? t.slice(0, 16) : t, u: h, n: num };
                if (fam.length > 1 && p.indexOf(fam) === 0 &&
                    /^\d+(?:\.\w+)?\/?$/.test(p.slice(fam.length))) {
                  if (!byNum[num]) byNum[num] = cand;
                } else if (stem.length > 2 && p.indexOf(stem) === 0) {
                  loose.push(cand);
                }
              }
              for (var k in byNum) {
                if (Object.prototype.hasOwnProperty.call(byNum, k)) out.push(byNum[k]);
              }
              // 连当前页的线路都对不上（详情页/特殊路由）：同剧同目录的编号链接兜底
              if (out.length < 2) {
                var seenL = {}, tmp = [];
                for (var j = 0; j < loose.length; j++) {
                  var c = loose[j];
                  if (!seenL[c.n]) { seenL[c.n] = 1; tmp.push(c); }
                }
                out = tmp.length >= 2 ? tmp : [];
              }
              out.sort(function (x, y) { return x.n - y.n; });
              // 只有一个「剧集」且就是被点的播放链接：不是真正的剧集列表，别显示单集
              if (skip && out.length === 1 && out[0].u === skip) out = [];
              if (out.length > 300) out = out.slice(0, 300);
              return out;
            } catch (e) { return []; }
          }
          function send(doc, href, label, skip) {
            try {
              var w = doc.defaultView;
              var nonce = (w && w.__nvVideoHook) ? w.__nvVideoHook.n : NONCE;
              PuffBridge.videoIntent(nonce, href, label, JSON.stringify(episodes(doc, skip)));
            } catch (e) {}
          }
          function install(doc) {
            var w = doc.defaultView;
            if (!w) return;
            // 同一窗口可能被多次注入（onPageStarted / onPageFinished / 重定向）：
            // 监听器只挂一次，nonce 用可变持有者，后续注入就地刷新，避免旧 nonce 失效
            if (w.__nvVideoHook) { w.__nvVideoHook.n = NONCE; return; }
            var ctx = { n: NONCE };
            w.__nvVideoHook = ctx;
            doc.addEventListener('click', function (e) {
              try {
                var enabled = false;
                try { enabled = PuffBridge && PuffBridge.standalonePlayerEnabled(ctx.n) === true; } catch (err) {}
                if (!enabled) return;
                var t = e.target;
                if (!t || t.nodeType !== 1) return;
                var a = t.closest ? t.closest('a[href]') : null;
                var inVideo = t.tagName === 'VIDEO' || (t.closest && t.closest('video'));
                var label = textOf(a || t);
                // 目录卡片角标（更新至N集/已完结）不是播放入口：外层类名含 play 也不拦截，按普通导航进入详情页
                if (!inVideo && /更新至|已完结|完结/.test(label) && !/播放|观看|立即看/.test(label)) return;
                if (!inVideo && !looksPlay(a || t, label)) return;
                var href = a ? (a.getAttribute('href') || '') : '';
                var realLink = !!(a && /^https?:/i.test(a.href || '') &&
                  href.indexOf('#') !== 0 && href.indexOf('javascript:') !== 0);
                var media = mediaInPage(doc);
                // 点的是剧集/播放链接且不是视频本体：按链接页解析（否则多集页面会用当前集地址）
                if (!inVideo && realLink) {
                  e.preventDefault(); e.stopPropagation();
                  send(doc, a.href, label, a.href);
                  return;
                }
                if (media) {
                  if (a) { e.preventDefault(); e.stopPropagation(); }
                  send(doc, media, label, a ? a.href : '');
                  return;
                }
                send(doc, '', label, '');
              } catch (err) {}
            }, true);
            // 原生 <video controls> 的点按会被 Chromium 媒体控件吃掉，不产生 click：
            // 触摸设备上以 touchend 兜底（只处理 video 上的手势，避免误伤普通链接）
            var enabledNow = function () {
              try { return PuffBridge && PuffBridge.standalonePlayerEnabled(ctx.n) === true; } catch (err) { return false; }
            };
            var isVideo = function (t) {
              return t && t.nodeType === 1 && (t.tagName === 'VIDEO' || (t.closest && t.closest('video')));
            };
            doc.addEventListener('touchstart', function (e) {
              try {
                var t = e.touches && e.touches[0];
                ctx.tap = isVideo(e.target) && t ? { x: t.clientX, y: t.clientY, at: Date.now() } : null;
              } catch (err) { ctx.tap = null; }
            }, true);
            doc.addEventListener('touchend', function (e) {
              try {
                var tap = ctx.tap;
                ctx.tap = null;
                if (!tap || Date.now() - tap.at > 800 || !enabledNow()) return;
                var t = e.changedTouches && e.changedTouches[0];
                // 滑动/长按不算点击，避免滚动后误弹播放器
                if (t && Math.abs(t.clientX - tap.x) + Math.abs(t.clientY - tap.y) > 12) return;
                var media = mediaInPage(doc);
                send(doc, media || '', textOf(e.target), '');
              } catch (err) {}
            }, true);
          }
          function hookFrames(doc) {
            try {
              var list = doc.querySelectorAll('iframe');
              for (var i = 0; i < list.length; i++) {
                try { install(list[i].contentDocument); } catch (e) {}
              }
            } catch (e) {}
          }
          install(document);
          hookFrames(document);
          setTimeout(function () { hookFrames(document); }, 1200);
        })();
    """.trimIndent()
    }

    /**
     * 自动填充触发器：只有当用户真实把焦点移到含密码框的表单时才向原生要凭据
     * （isTrusted 过滤脚本伪造的 focus），避免旧版在页面加载后静默把密码写进 DOM。
     */
    fun autofillTrigger(nonce: String): String {
        val n = JSONObject.quote(nonce)
        return """
        (function () {
          if (window.__nvAfHooked) return;
          window.__nvAfHooked = true;
          var NONCE = $n;
          var asked = false;
          document.addEventListener('focusin', function (e) {
            if (asked || !e.isTrusted) return;
            try {
              var t = e.target;
              if (!t || t.tagName !== 'INPUT') return;
              var form = t.closest ? t.closest('form') : null;
              var root = form || document;
              if (!root.querySelector('input[type=password]')) return;
              asked = true;
              PuffBridge.requestAutofill(NONCE);
            } catch (err) {}
          }, true);
        })();
    """.trimIndent()
    }

    /**
     * 桌面模式：强制宽视口，避免响应式站点按手机宽度出移动布局。
     * 不能带 initial-scale=1：那会锁死 1:1 渲染，屏幕只能看到页面左上角
     * （eruda 等 fixed/absolute 于 layout 右下的元素直接不可见）；
     * 只写 width 时 WebView 按 loadWithOverviewMode 整页 fit 到屏幕。
     */
    val DESKTOP_VIEWPORT = """
        (function () {
          var m = document.querySelector('meta[name=viewport]');
          if (!m) {
            m = document.createElement('meta');
            m.setAttribute('name', 'viewport');
            (document.head || document.documentElement).appendChild(m);
          }
          m.setAttribute('content', 'width=1280');
        })();
    """.trimIndent()

    /** 页面整体缩放（CSS zoom，含布局与图片），100 时移除 */
    fun zoomCss(percent: Int): String {
        val p = percent.coerceIn(50, 200)
        val value = if (p == 100) "''" else "'" + (p / 100.0) + "'"
        return """
            (function () {
              document.documentElement.style.zoom = $value;
            })();
        """.trimIndent()
    }

    /** 替换 id=<elementId> 的样式元素，空 css 即清除（页面级持久样式注入的通用形态） */
    fun styleCss(elementId: String, css: String): String =
        "var css = " + JSONObject.quote(css) + ";" + """
            (function () {
              var el = document.getElementById(${JSONObject.quote(elementId)});
              if (!css) {
                if (el) el.parentNode.removeChild(el);
                return;
              }
              if (!el) { el = document.createElement('style'); el.id = ${JSONObject.quote(elementId)}; document.head.appendChild(el); }
              el.textContent = css;
            })();
        """.trimIndent()

    /** 字体覆盖：替换 id=nv-font 的样式元素，空 family 即清除覆盖 */
    fun fontCss(family: String): String {
        val fam = family.replace(Regex("[^a-zA-Z0-9 ,\\-']"), "").trim()
        val rule = if (fam.isEmpty()) ""
        else "body,input,textarea,select,button{font-family:$fam !important;}"
        return styleCss("nv-font", rule)
    }

    /**
     * 元素屏蔽取词：高亮悬停/点中的元素，点选后生成唯一 CSS 选择器交给原生保存。
     * 选择器回传走 PuffBridge.onPickAdElement（带 nonce，只接受本脚本注入的页面）。
     */
    fun adElementPicker(nonce: String, tip: String, cancel: String): String {
        val n = JSONObject.quote(nonce)
        val t = JSONObject.quote(tip)
        val c = JSONObject.quote(cancel)
        return """
        (function () {
          if (window.__nvPicker && window.__nvPicker.cancel) window.__nvPicker.cancel();
          var NONCE = $n;
          var box = document.createElement('div');
          box.style.cssText = 'position:fixed;z-index:2147483647;pointer-events:none;border:2px solid #ff5722;background:rgba(255,87,34,0.15);display:none;box-sizing:border-box;';
          var bar = document.createElement('div');
          bar.style.cssText = 'position:fixed;left:0;right:0;bottom:0;z-index:2147483647;background:rgba(0,0,0,0.85);color:#fff;font:14px sans-serif;padding:12px 16px;text-align:center;';
          var tipEl = document.createElement('span');
          tipEl.textContent = $t;
          var cancelEl = document.createElement('span');
          cancelEl.textContent = $c;
          cancelEl.style.cssText = 'display:inline-block;margin-left:18px;color:#ff8a65;text-decoration:underline;';
          bar.appendChild(tipEl);
          bar.appendChild(cancelEl);
          var cur = null;
          function inBar(e) { var el = e.target; return !!el && (el === bar || bar.contains(el)); }
          function ours(el) { return el === box || el === bar || bar.contains(el); }
          function show(el) {
            if (!el || ours(el) || el === document.documentElement || el === document.body) return;
            cur = el;
            var r = el.getBoundingClientRect();
            box.style.display = 'block';
            box.style.left = r.left + 'px';
            box.style.top = r.top + 'px';
            box.style.width = r.width + 'px';
            box.style.height = r.height + 'px';
          }
          function at(x, y) {
            var el = document.elementFromPoint(x, y);
            if (el) show(el);
          }
          function point(e) {
            var t = (e.touches && e.touches[0]) || (e.changedTouches && e.changedTouches[0]);
            return t ? { x: t.clientX, y: t.clientY } : { x: e.clientX, y: e.clientY };
          }
          function esc(s) {
            if (window.CSS && CSS.escape) return CSS.escape(s);
            var out = '';
            for (var i = 0; i < s.length; i++) {
              var c = s.charAt(i);
              if (/[a-zA-Z0-9_-]/.test(c)) out += c;
              else out += String.fromCharCode(92) + c;
            }
            return out;
          }
          function uniq(sel) {
            try { return document.querySelectorAll(sel).length === 1; } catch (e) { return false; }
          }
          function pathOf(el) {
            if (el.id) {
              var idSel = '#' + esc(el.id);
              if (uniq(idSel)) return idSel;
            }
            var parts = [];
            var node = el;
            var depth = 0;
            while (node && node.nodeType === 1 && depth < 5) {
              var part = node.tagName.toLowerCase();
              var cls = (typeof node.className === 'string') ? node.className.trim() : '';
              if (cls) {
                var names = cls.split(/\s+/).slice(0, 3);
                for (var i = 0; i < names.length; i++) part += '.' + esc(names[i]);
              }
              var parent = node.parentElement;
              if (parent) {
                var same = [];
                for (var j = 0; j < parent.children.length; j++) {
                  if (parent.children[j].tagName === node.tagName) same.push(parent.children[j]);
                }
                if (same.length > 1) part += ':nth-of-type(' + (same.indexOf(node) + 1) + ')';
              }
              parts.unshift(part);
              var sel = parts.join(' > ');
              if (uniq(sel)) return sel;
              node = parent;
              depth++;
            }
            return parts.join(' > ');
          }
          function pick() {
            if (!cur) return;
            var sel = pathOf(cur);
            cleanup();
            if (!sel || sel.length > 200) return;
            try { PuffBridge.onPickAdElement(NONCE, sel); } catch (e) {}
          }
          function onTouchStart(e) {
            if (inBar(e)) return;
            var p = point(e);
            at(p.x, p.y);
          }
          function onTouchEnd(e) {
            e.preventDefault();
            e.stopPropagation();
            if (inBar(e)) { cleanup(); return; }
            var p = point(e);
            at(p.x, p.y);
            pick();
          }
          function onMove(e) {
            if (inBar(e)) return;
            var p = point(e);
            at(p.x, p.y);
          }
          function onClick(e) {
            e.preventDefault();
            e.stopPropagation();
            if (inBar(e)) { cleanup(); return; }
            var p = point(e);
            at(p.x, p.y);
            pick();
          }
          function onKey(e) {
            if (e.key === 'Escape') { e.preventDefault(); cleanup(); }
          }
          function cleanup() {
            document.removeEventListener('touchstart', onTouchStart, true);
            document.removeEventListener('touchend', onTouchEnd, true);
            document.removeEventListener('mousemove', onMove, true);
            document.removeEventListener('click', onClick, true);
            document.removeEventListener('keydown', onKey, true);
            if (box.parentNode) box.parentNode.removeChild(box);
            if (bar.parentNode) bar.parentNode.removeChild(bar);
            cur = null;
            window.__nvPicker = null;
          }
          document.documentElement.appendChild(box);
          document.documentElement.appendChild(bar);
          document.addEventListener('touchstart', onTouchStart, true);
          document.addEventListener('touchend', onTouchEnd, true);
          document.addEventListener('mousemove', onMove, true);
          document.addEventListener('click', onClick, true);
          document.addEventListener('keydown', onKey, true);
          window.__nvPicker = { cancel: cleanup };
        })();
        """.trimIndent()
    }

    /** 自动填充：走原生 value setter + 派发 input/change 事件，兼容 React/Vue 受控输入 */
    fun autofill(username: String, password: String): String {
        val payload = JSONObject().put("u", username).put("p", password).toString()
        return """
            (function () {
              var d;
              try { d = JSON.parse(${JSONObject.quote(payload)}); } catch (e) { return; }
              var proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
              if (!proto) return;
              var desc = Object.getOwnPropertyDescriptor(proto, 'value');
              if (!desc || !desc.set) return;
              var pws = document.querySelectorAll('input[type=password]');
              if (!pws.length) return;
              function setVal(el, v) {
                // 用户已经开始输入（或站点预填）时不覆盖
                if (el.value) return;
                desc.set.call(el, v);
                try {
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                } catch (e) {}
              }
              if (d.u) {
                var u = document.querySelector(
                  'input[autocomplete=username i], input[type=email], input[type=tel], input[type=text]');
                if (u) setVal(u, d.u);
              }
              if (d.p) setVal(pws[0], d.p);
            })();
        """.trimIndent()
    }
}
