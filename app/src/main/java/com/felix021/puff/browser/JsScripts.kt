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
