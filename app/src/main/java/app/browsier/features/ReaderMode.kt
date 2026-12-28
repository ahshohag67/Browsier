package app.browsier.features

/**
 * Self-contained Reader Mode script for WebView.evaluateJavascript.
 * Running [SCRIPT] once extracts the main article into a clean Shadow DOM reading view.
 * Running [SCRIPT] again turns Reader Mode off and restores the original page.
 *
 * Required manifest permissions / entries: None.
 */
object ReaderMode {

    val SCRIPT: String = """
(function() {
  var HOST_ID = '__browsier_reader_host__';
  var existing = document.getElementById(HOST_ID);
  if (existing) {
    existing.remove();
    document.documentElement.style.overflow = window.__browsierReaderDocOverflow || '';
    if (document.body) {
      document.body.style.overflow = window.__browsierReaderBodyOverflow || '';
    }
    window.__browsierReaderActive = false;
    return 'off';
  }

  function scoreElement(el) {
    if (!el || !el.tagName) return -1;
    var tag = el.tagName.toLowerCase();
    if (tag === 'script' || tag === 'style' || tag === 'noscript' || tag === 'nav' ||
        tag === 'header' || tag === 'footer' || tag === 'aside' || tag === 'form') {
      return -100;
    }
    var hint = ((el.className || '') + ' ' + (el.id || '')).toString().toLowerCase();
    var score = 0;
    if (tag === 'article') score += 45;
    else if (tag === 'main') score += 35;
    else if (el.getAttribute && el.getAttribute('role') === 'main') score += 35;

    if (/(^|[\s_-])(article|content|entry|post|story|body|prose|main-content)([\s_-]|$)/.test(hint)) {
      score += 22;
    }
    if (/(^|[\s_-])(comment|sidebar|nav|footer|header|menu|popup|modal|cookie|banner|advert|promo|social|share|related|newsletter)([\s_-]|$)/.test(hint)) {
      score -= 35;
    }

    var text = (el.innerText || '').trim();
    var textLen = text.length;
    if (textLen < 120) return score - 20;

    var paragraphs = el.querySelectorAll('p');
    var pLen = 0;
    for (var i = 0; i < paragraphs.length; i++) {
      var pt = (paragraphs[i].innerText || '').trim();
      if (pt.length > 40) pLen += pt.length;
    }
    score += Math.min(60, Math.floor(pLen / 80));
    score += Math.min(25, paragraphs.length * 3);

    var commas = (text.match(/,/g) || []).length;
    score += Math.min(20, commas);

    var links = el.querySelectorAll('a');
    var linkLen = 0;
    for (var j = 0; j < links.length; j++) {
      linkLen += (links[j].innerText || '').length;
    }
    var linkDensity = textLen > 0 ? linkLen / textLen : 1;
    score = score * (1 - Math.min(0.8, linkDensity));
    return score;
  }

  function findBestContainer() {
    var candidates = document.querySelectorAll('article, main, [role="main"], section, div');
    var best = null;
    var bestScore = -1;
    for (var i = 0; i < candidates.length; i++) {
      var el = candidates[i];
      var s = scoreElement(el);
      if (s > bestScore) {
        bestScore = s;
        best = el;
      }
    }
    return (best && bestScore > 10) ? best : document.body;
  }

  function safeUrl(raw) {
    if (!raw) return '';
    try {
      var u = new URL(raw, location.href);
      if (u.protocol === 'http:' || u.protocol === 'https:' || u.protocol === 'data:') {
        return u.href;
      }
    } catch (e) {}
    return '';
  }

  function cleanClone(root) {
    var clone = root.cloneNode(true);
    var removeSel = [
      'script', 'style', 'noscript', 'iframe', 'object', 'embed', 'form',
      'button', 'input', 'select', 'textarea', 'nav', 'aside', 'svg',
      '[aria-hidden="true"]', '[role="navigation"]', '[role="banner"]',
      '[role="complementary"]', '[role="dialog"]',
      '.ad', '.ads', '.advertisement', '.social', '.share', '.related',
      '.newsletter', '.comments', '#comments'
    ].join(',');
    var bad = clone.querySelectorAll(removeSel);
    for (var i = 0; i < bad.length; i++) {
      if (bad[i].parentNode) bad[i].parentNode.removeChild(bad[i]);
    }

    var all = clone.querySelectorAll('*');
    for (var j = 0; j < all.length; j++) {
      var node = all[j];
      var tag = node.tagName.toLowerCase();
      var attrs = Array.prototype.slice.call(node.attributes || []);
      for (var k = 0; k < attrs.length; k++) {
        var name = attrs[k].name.toLowerCase();
        var keep = (tag === 'img' && (name === 'src' || name === 'alt')) ||
                   (tag === 'a' && name === 'href') ||
                   ((tag === 'td' || tag === 'th') && (name === 'colspan' || name === 'rowspan'));
        if (!keep) node.removeAttribute(attrs[k].name);
      }
      if (tag === 'img') {
        var src = safeUrl(node.getAttribute('src'));
        if (src) node.setAttribute('src', src);
        else if (node.parentNode) node.parentNode.removeChild(node);
      }
      if (tag === 'a') {
        var href = safeUrl(node.getAttribute('href'));
        if (href) {
          node.setAttribute('href', href);
          node.setAttribute('target', '_blank');
          node.setAttribute('rel', 'noopener noreferrer');
        } else {
          node.removeAttribute('href');
        }
      }
    }
    return clone;
  }

  function findTitle() {
    var h1 = document.querySelector('article h1, main h1, h1');
    if (h1 && (h1.innerText || '').trim()) return h1.innerText.trim();
    return (document.title || location.hostname || 'Reader').trim();
  }

  function findByline() {
    var meta = document.querySelector('meta[name="author"]');
    if (meta && meta.content) return meta.content.trim();
    var el = document.querySelector('[rel="author"], .author, .byline');
    if (el && (el.innerText || '').trim().length < 80) return el.innerText.trim();
    return '';
  }

  var source = findBestContainer();
  var cleaned = cleanClone(source);
  var wordCount = ((cleaned.innerText || cleaned.textContent || '').trim().split(/\s+/) || []).length;
  var minutes = Math.max(1, Math.round(wordCount / 220));
  var title = findTitle();
  var byline = findByline();

  var host = document.createElement('div');
  host.id = HOST_ID;
  host.style.cssText = 'position:fixed;inset:0;z-index:2147483647;display:block;';
  var shadow = host.attachShadow({ mode: 'open' });

  var prefersDark = false;
  try {
    prefersDark = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
  } catch (e) {}

  var state = {
    size: 18,
    theme: prefersDark ? 'dark' : 'light',
    serif: true
  };

  var style = document.createElement('style');
  style.textContent =
    ':host{all:initial;font-family:Georgia,serif;}' +
    '.wrap{position:fixed;inset:0;overflow-y:auto;-webkit-overflow-scrolling:touch;transition:background .2s,color .2s;}' +
    '.wrap.light{background:#fafaf8;color:#1b1b19;--muted:#66665f;--bar:#ffffff;--line:#e4e4dd;--accent:#0f766e;}' +
    '.wrap.sepia{background:#f5efe2;color:#2b2318;--muted:#6f614d;--bar:#eee5d3;--line:#ddd0b8;--accent:#8a5a19;}' +
    '.wrap.dark{background:#121314;color:#e8e8e6;--muted:#9ea09b;--bar:#1b1d1f;--line:#2d3033;--accent:#4ecdc4;}' +
    '.bar{position:sticky;top:0;z-index:10;display:flex;align-items:center;gap:6px;padding:10px 14px;background:var(--bar);border-bottom:1px solid var(--line);font-family:system-ui,-apple-system,sans-serif;}' +
    '.spacer{flex:1;}' +
    'button{appearance:none;border:1px solid var(--line);background:transparent;color:inherit;border-radius:10px;padding:6px 10px;font-size:13px;font-weight:600;cursor:pointer;}' +
    'button:active{opacity:.7;}' +
    'main{max-width:68ch;margin:0 auto;padding:28px 20px 72px;line-height:1.72;word-wrap:break-word;}' +
    'main.sans{font-family:system-ui,-apple-system,Roboto,sans-serif;}' +
    'main.serif{font-family:Georgia,"Times New Roman",serif;}' +
    'h1.title{font-size:1.7em;line-height:1.22;margin:0 0 10px;font-weight:700;}' +
    '.meta{color:var(--muted);font-size:13px;font-family:system-ui,-apple-system,sans-serif;margin-bottom:26px;}' +
    'article p{margin:0 0 1.1em;}' +
    'article h1,article h2,article h3,article h4{line-height:1.3;margin:1.4em 0 .6em;}' +
    'article img{max-width:100%;height:auto;border-radius:10px;margin:14px 0;display:block;}' +
    'article a{color:var(--accent);text-decoration:underline;}' +
    'article blockquote{border-left:3px solid var(--line);margin:1.2em 0;padding:2px 0 2px 16px;color:var(--muted);}' +
    'article pre,article code{font-family:monospace;font-size:.9em;}' +
    'article pre{overflow-x:auto;padding:12px;border:1px solid var(--line);border-radius:10px;}' +
    'article table{border-collapse:collapse;width:100%;overflow-x:auto;display:block;margin:14px 0;}' +
    'article th,article td{border:1px solid var(--line);padding:6px 10px;text-align:left;}';
  shadow.appendChild(style);

  var wrap = document.createElement('div');
  wrap.className = 'wrap ' + state.theme;

  var bar = document.createElement('div');
  bar.className = 'bar';
  function makeBtn(label, titleText, fn) {
    var b = document.createElement('button');
    b.textContent = label;
    b.title = titleText;
    b.addEventListener('click', fn);
    return b;
  }

  var main = document.createElement('main');
  main.className = 'serif';
  main.style.fontSize = state.size + 'px';

  bar.appendChild(makeBtn('A-', 'Smaller text', function() {
    state.size = Math.max(13, state.size - 2);
    main.style.fontSize = state.size + 'px';
  }));
  bar.appendChild(makeBtn('A+', 'Larger text', function() {
    state.size = Math.min(30, state.size + 2);
    main.style.fontSize = state.size + 'px';
  }));
  bar.appendChild(makeBtn('Font', 'Toggle serif or sans font', function() {
    state.serif = !state.serif;
    main.className = state.serif ? 'serif' : 'sans';
  }));
  bar.appendChild(makeBtn('Theme', 'Cycle theme', function() {
    var order = ['light', 'sepia', 'dark'];
    state.theme = order[(order.indexOf(state.theme) + 1) % order.length];
    wrap.className = 'wrap ' + state.theme;
  }));
  var spacer = document.createElement('div');
  spacer.className = 'spacer';
  bar.appendChild(spacer);
  bar.appendChild(makeBtn('Close', 'Exit reader mode', function() {
    host.remove();
    document.documentElement.style.overflow = window.__browsierReaderDocOverflow || '';
    if (document.body) {
      document.body.style.overflow = window.__browsierReaderBodyOverflow || '';
    }
    window.__browsierReaderActive = false;
  }));
  wrap.appendChild(bar);

  var heading = document.createElement('h1');
  heading.className = 'title';
  heading.textContent = title;
  main.appendChild(heading);

  var meta = document.createElement('div');
  meta.className = 'meta';
  var metaParts = [location.hostname, minutes + ' min read'];
  if (byline) metaParts.unshift(byline);
  meta.textContent = metaParts.join(' · ');
  main.appendChild(meta);

  var article = document.createElement('article');
  article.appendChild(cleaned);
  main.appendChild(article);

  wrap.appendChild(main);
  shadow.appendChild(wrap);

  window.__browsierReaderDocOverflow = document.documentElement.style.overflow;
  window.__browsierReaderBodyOverflow = document.body ? document.body.style.overflow : '';
  document.documentElement.style.overflow = 'hidden';
  if (document.body) document.body.style.overflow = 'hidden';

  document.documentElement.appendChild(host);
  window.__browsierReaderActive = true;
  return 'on';
})();
""".trimIndent()
}
