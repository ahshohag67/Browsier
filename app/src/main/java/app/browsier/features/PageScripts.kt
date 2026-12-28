package app.browsier.features

/**
 * Self-contained page scripts for WebView.evaluateJavascript.
 * Every script is idempotent and safe to run more than once on the same page.
 *
 * Required manifest permissions / entries: None.
 */
object PageScripts {

    /**
     * Web Highlighter tool.
     * Running once enables a floating color bar, restores saved highlights from localStorage,
     * and highlights selected text. Running again hides the toolbar while keeping highlights.
     */
    val HIGHLIGHTER: String = """
(function() {
  var BAR_ID = '__browsier_hl_bar__';
  var STORE_KEY = '__browsier_highlights_v1__' + location.pathname;
  var COLORS = [
    { name: 'Yellow', value: '#fff3a3' },
    { name: 'Green', value: '#c7f9cc' },
    { name: 'Blue', value: '#bde0fe' },
    { name: 'Pink', value: '#ffd6e0' }
  ];

  function loadSaved() {
    try {
      var raw = localStorage.getItem(STORE_KEY);
      var parsed = raw ? JSON.parse(raw) : [];
      return Array.isArray(parsed) ? parsed : [];
    } catch (e) {
      return [];
    }
  }

  function persist(list) {
    try {
      localStorage.setItem(STORE_KEY, JSON.stringify(list.slice(-100)));
    } catch (e) {}
  }

  function saveCurrentMarks() {
    var marks = document.querySelectorAll('mark[data-browsier-hl="1"]');
    var out = [];
    for (var i = 0; i < marks.length; i++) {
      var txt = (marks[i].textContent || '').trim();
      if (txt.length >= 2) {
        out.push({ t: txt, c: marks[i].getAttribute('data-browsier-color') || '#fff3a3' });
      }
    }
    persist(out);
  }

  function wrapTextNode(node, start, end, color) {
    var text = node.nodeValue || '';
    if (start < 0) start = 0;
    if (end > text.length) end = text.length;
    if (end <= start) return null;
    var range = document.createRange();
    range.setStart(node, start);
    range.setEnd(node, end);
    var mark = document.createElement('mark');
    mark.setAttribute('data-browsier-hl', '1');
    mark.setAttribute('data-browsier-color', color);
    mark.style.cssText = 'background:' + color + ';color:#111;border-radius:3px;padding:0 1px;cursor:pointer;';
    mark.title = 'Tap to remove highlight';
    try {
      range.surroundContents(mark);
      return mark;
    } catch (e) {
      return null;
    }
  }

  function highlightSelection(color) {
    var sel = window.getSelection ? window.getSelection() : null;
    if (!sel || sel.rangeCount === 0 || sel.isCollapsed) return false;
    var range = sel.getRangeAt(0);
    if (!document.body || !document.body.contains(range.commonAncestorContainer)) return false;

    var nodes = [];
    var walker = document.createTreeWalker(
      range.commonAncestorContainer.nodeType === 3 ? range.commonAncestorContainer.parentNode : range.commonAncestorContainer,
      NodeFilter.SHOW_TEXT,
      {
        acceptNode: function(n) {
          if (!n.nodeValue || !n.nodeValue.trim()) return NodeFilter.FILTER_REJECT;
          var p = n.parentElement;
          if (!p) return NodeFilter.FILTER_REJECT;
          var tag = p.tagName.toLowerCase();
          if (tag === 'script' || tag === 'style' || tag === 'textarea' || tag === 'input' || p.closest('#' + BAR_ID)) {
            return NodeFilter.FILTER_REJECT;
          }
          return range.intersectsNode(n) ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT;
        }
      }
    );
    var cur;
    while ((cur = walker.nextNode())) nodes.push(cur);

    var wrapped = 0;
    for (var i = nodes.length - 1; i >= 0; i--) {
      var n = nodes[i];
      var s = (n === range.startContainer) ? range.startOffset : 0;
      var e = (n === range.endContainer) ? range.endOffset : (n.nodeValue || '').length;
      if (wrapTextNode(n, s, e, color)) wrapped++;
    }
    try { sel.removeAllRanges(); } catch (e) {}
    if (wrapped > 0) saveCurrentMarks();
    return wrapped > 0;
  }

  function restoreSaved() {
    if (window.__browsierHlRestored) return;
    window.__browsierHlRestored = true;
    var saved = loadSaved();
    if (!saved.length || !document.body) return;
    for (var i = 0; i < saved.length; i++) {
      var item = saved[i];
      if (!item || !item.t || item.t.length < 3) continue;
      var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
      var node;
      while ((node = walker.nextNode())) {
        var val = node.nodeValue || '';
        var idx = val.indexOf(item.t);
        if (idx >= 0) {
          var p = node.parentElement;
          if (p && !p.closest('mark[data-browsier-hl="1"]') && p.tagName !== 'SCRIPT' && p.tagName !== 'STYLE') {
            wrapTextNode(node, idx, idx + item.t.length, item.c || '#fff3a3');
            break;
          }
        }
      }
    }
  }

  if (!window.__browsierHlClickBound) {
    window.__browsierHlClickBound = true;
    document.addEventListener('click', function(e) {
      if (!window.__browsierHlActive) return;
      var target = e.target;
      if (target && target.matches && target.matches('mark[data-browsier-hl="1"]')) {
        var parent = target.parentNode;
        while (target.firstChild) parent.insertBefore(target.firstChild, target);
        parent.removeChild(target);
        if (parent.normalize) parent.normalize();
        saveCurrentMarks();
      }
    }, true);
  }

  restoreSaved();

  var existing = document.getElementById(BAR_ID);
  if (existing) {
    existing.remove();
    window.__browsierHlActive = false;
    return 'off';
  }

  var state = { color: COLORS[0].value };
  var bar = document.createElement('div');
  bar.id = BAR_ID;
  bar.style.cssText = 'position:fixed;bottom:84px;left:50%;transform:translateX(-50%);z-index:2147483646;display:flex;align-items:center;gap:6px;padding:8px 10px;background:#1a1d1f;color:#fff;border-radius:18px;box-shadow:0 8px 24px rgba(0,0,0,.35);font-family:system-ui,-apple-system,sans-serif;font-size:12px;';

  for (var c = 0; c < COLORS.length; c++) {
    (function(entry) {
      var dot = document.createElement('button');
      dot.type = 'button';
      dot.title = entry.name;
      dot.style.cssText = 'width:24px;height:24px;border-radius:50%;border:2px solid ' + (entry.value === state.color ? '#fff' : 'transparent') + ';background:' + entry.value + ';cursor:pointer;padding:0;';
      dot.addEventListener('click', function() {
        state.color = entry.value;
        var ok = highlightSelection(state.color);
        var dots = bar.querySelectorAll('button[data-hl-dot="1"]');
        for (var k = 0; k < dots.length; k++) dots[k].style.borderColor = 'transparent';
        dot.style.borderColor = '#fff';
        if (!ok) {
          hint.textContent = 'Select text, then tap Highlight';
        } else {
          hint.textContent = 'Saved';
        }
      });
      dot.setAttribute('data-hl-dot', '1');
      bar.appendChild(dot);
    })(COLORS[c]);
  }

  var applyBtn = document.createElement('button');
  applyBtn.type = 'button';
  applyBtn.textContent = 'Highlight';
  applyBtn.style.cssText = 'background:#fff;color:#111;border:none;border-radius:10px;padding:6px 10px;font-weight:600;font-size:12px;cursor:pointer;';
  applyBtn.addEventListener('click', function() {
    hint.textContent = highlightSelection(state.color) ? 'Saved' : 'Select text first';
  });
  bar.appendChild(applyBtn);

  var hint = document.createElement('span');
  hint.style.cssText = 'color:#cbd5d1;font-size:11px;max-width:120px;overflow:hidden;white-space:nowrap;text-overflow:ellipsis;';
  hint.textContent = 'Ready';
  bar.appendChild(hint);

  var closeBtn = document.createElement('button');
  closeBtn.type = 'button';
  closeBtn.textContent = '×';
  closeBtn.title = 'Close highlighter';
  closeBtn.style.cssText = 'background:transparent;color:#fff;border:none;font-size:18px;line-height:1;padding:0 4px;cursor:pointer;';
  closeBtn.addEventListener('click', function() {
    bar.remove();
    window.__browsierHlActive = false;
  });
  bar.appendChild(closeBtn);

  if (document.body) {
    document.body.appendChild(bar);
    window.__browsierHlActive = true;
  }
  return 'on';
})();
""".trimIndent()

    /**
     * Cookie-banner reject script.
     * Clicks ONLY explicit reject / decline / necessary-only buttons; NEVER clicks accept or agree.
     * Safe to run repeatedly on the same page.
     */
    val COOKIE_REJECT: String = """
(function() {
  if (window.__browsierCookieRejectState && window.__browsierCookieRejectState.running) {
    window.__browsierCookieRejectState.scan();
    return 'rescanned';
  }

  var KNOWN_REJECT_SELECTORS = [
    '#onetrust-reject-all-handler',
    '#CybotCookiebotDialogBodyButtonDecline',
    '#didomi-notice-disagree-button',
    '.fc-cta-do-not-consent',
    '[data-cookiefirst-action="reject"]',
    '[data-testid="cookie-policy-dialog-reject-button"]',
    '[data-testid*="reject-all" i]',
    '[data-testid*="cookie-reject" i]',
    '[aria-label*="reject all" i]',
    '[aria-label*="decline all" i]'
  ];

  var BANNER_SELECTORS = [
    '[role="dialog"]',
    '[aria-modal="true"]',
    '[id*="cookie" i]',
    '[class*="cookie" i]',
    '[id*="consent" i]',
    '[class*="consent" i]',
    '[id*="gdpr" i]',
    '[class*="gdpr" i]',
    '[id*="cmp" i]',
    '[id*="onetrust" i]',
    '[id*="cookiebot" i]',
    '[id*="didomi" i]',
    '[id*="privacy" i]',
    '[class*="privacy-banner" i]'
  ].join(',');

  var POSITIVE_RE = /^(reject all|reject|reject optional|reject non-essential|decline all|decline|refuse all|refuse|deny all|deny|only necessary|necessary only|use necessary cookies only|use necessary only|essential only|only essential|continue without accepting|proceed without accepting|do not accept|don't accept|do not consent|opt out|no,? thanks)$/i;
  var FORBIDDEN_RE = /\b(accept|allow all|agree|enable all|consent to all|got it|okay|ok|yes|understand|save & accept|accept & continue|accept and continue)\b/i;
  var SAFE_NEGATIVE_OVERRIDE_RE = /(without accepting|do not accept|don't accept|do not consent|no consent|reject|decline|refuse|deny)/i;

  function isVisible(el) {
    if (!el || !el.getBoundingClientRect) return false;
    var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
    if (style && (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0')) {
      return false;
    }
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }

  function labelOf(el) {
    var txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
    if (!txt && el.getAttribute) {
      txt = (el.getAttribute('aria-label') || el.getAttribute('title') || el.getAttribute('value') || '').replace(/\s+/g, ' ').trim();
    }
    return txt;
  }

  function isStrictlyRejectButton(el) {
    if (!el || !isVisible(el)) return false;
    if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
    var label = labelOf(el);
    if (!label || label.length > 48) return false;
    if (FORBIDDEN_RE.test(label) && !SAFE_NEGATIVE_OVERRIDE_RE.test(label)) return false;
    return POSITIVE_RE.test(label);
  }

  var clicked = new WeakSet();
  var clickCount = 0;

  function tryClick(el) {
    if (!el || clicked.has(el) || !isVisible(el)) return false;
    var label = labelOf(el);
    if (FORBIDDEN_RE.test(label) && !SAFE_NEGATIVE_OVERRIDE_RE.test(label)) return false;
    clicked.add(el);
    try {
      el.click();
      clickCount++;
      return true;
    } catch (e) {
      return false;
    }
  }

  function scan() {
    for (var i = 0; i < KNOWN_REJECT_SELECTORS.length; i++) {
      var hits = document.querySelectorAll(KNOWN_REJECT_SELECTORS[i]);
      for (var j = 0; j < hits.length; j++) {
        if (tryClick(hits[j])) return true;
      }
    }

    var banners = document.querySelectorAll(BANNER_SELECTORS);
    for (var b = 0; b < banners.length; b++) {
      var banner = banners[b];
      if (!isVisible(banner)) continue;
      var text = (banner.innerText || '').toLowerCase();
      if (!/(cookie|consent|gdpr|privacy|tracking|personaliz)/.test(text)) continue;
      var buttons = banner.querySelectorAll('button, a[role="button"], input[type="button"], input[type="submit"], [role="button"]');
      for (var k = 0; k < buttons.length; k++) {
        if (isStrictlyRejectButton(buttons[k]) && tryClick(buttons[k])) {
          return true;
        }
      }
    }
    return false;
  }

  scan();

  var observer = null;
  if (typeof MutationObserver !== 'undefined' && document.documentElement) {
    observer = new MutationObserver(function() {
      if (clickCount >= 3) {
        observer.disconnect();
        return;
      }
      scan();
    });
    observer.observe(document.documentElement, { childList: true, subtree: true });
    setTimeout(function() {
      if (observer) observer.disconnect();
      if (window.__browsierCookieRejectState) {
        window.__browsierCookieRejectState.running = false;
      }
    }, 10000);
  }

  window.__browsierCookieRejectState = {
    running: true,
    scan: scan
  };
  return clickCount > 0 ? 'rejected' : 'watching';
})();
""".trimIndent()

    /**
     * Universal dark-pages toggle script.
     * Running once enables dark inversion while preserving images, videos, and icons.
     * Running again removes the style and restores the original page.
     */
    val DARK_PAGES: String = """
(function() {
  var STYLE_ID = '__browsier_dark_pages__';
  var existing = document.getElementById(STYLE_ID);
  if (existing) {
    existing.remove();
    return 'off';
  }

  var css =
    'html{background:#111315!important;filter:invert(0.94) hue-rotate(180deg)!important;}' +
    'body{background:#fff!important;}' +
    'img,video,picture,canvas,svg,iframe,[style*="background-image"]{filter:invert(1) hue-rotate(180deg)!important;}';

  var style = document.createElement('style');
  style.id = STYLE_ID;
  style.type = 'text/css';
  style.textContent = css;
  var target = document.head || document.documentElement;
  if (target) target.appendChild(style);
  return 'on';
})();
""".trimIndent()
}
