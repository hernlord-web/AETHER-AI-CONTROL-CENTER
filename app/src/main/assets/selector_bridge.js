(function() {
  if (window.__aether && window.__aether.version === '1.2') return;
  var state = {
    version: '1.2',
    enabled: false,
    multiSelect: false,
    excludeMode: false,
    hoverEl: null,
    currentEl: null,
    history: [],
    future: [],
    selected: [], // {css, exclude}
    overlay: null,
    previewOverlays: []
  };
  window.__aether = state;

  function cssEscape(s) {
    if (window.CSS && CSS.escape) return CSS.escape(s);
    return String(s).replace(/[^a-zA-Z0-9_-]/g, function(c) { return '\\' + c; });
  }

  function isUnique(css) {
    try { return document.querySelectorAll(css).length === 1; } catch(e) { return false; }
  }

  function cssSelector(el) {
    if (!el || el.nodeType !== 1) return '';
    if (el.id && /^[A-Za-z][\w-]*$/.test(el.id)) {
      var idSel = '#' + cssEscape(el.id);
      if (isUnique(idSel)) return idSel;
    }
    var parts = [];
    var cur = el;
    while (cur && cur.nodeType === 1 && cur.tagName !== 'HTML') {
      var part = cur.tagName.toLowerCase();
      if (cur.id && /^[A-Za-z][\w-]*$/.test(cur.id)) {
        parts.unshift('#' + cssEscape(cur.id));
        break;
      }
      var cls = (cur.className && typeof cur.className === 'string') ? cur.className.trim().split(/\s+/).filter(function(c) {
        return c && c.indexOf('__') !== 0 && !/^(active|hover|focus|selected)$/.test(c);
      }).slice(0, 2) : [];
      if (cls.length) part += '.' + cls.map(cssEscape).join('.');
      var parent = cur.parentElement;
      if (parent) {
        var sameTag = Array.prototype.filter.call(parent.children, function(c) { return c.tagName === cur.tagName; });
        if (sameTag.length > 1) part += ':nth-of-type(' + (sameTag.indexOf(cur) + 1) + ')';
      }
      parts.unshift(part);
      var testSel = parts.join(' > ');
      if (isUnique(testSel)) return testSel;
      cur = cur.parentElement;
      if (parts.length > 6) break;
    }
    return parts.join(' > ');
  }

  function xpathOf(el) {
    if (!el || el.nodeType !== 1) return '';
    var segs = [];
    var cur = el;
    while (cur && cur.nodeType === 1) {
      var idx = 1;
      var sib = cur.previousElementSibling;
      while (sib) { if (sib.tagName === cur.tagName) idx++; sib = sib.previousElementSibling; }
      segs.unshift(cur.tagName.toLowerCase() + '[' + idx + ']');
      cur = cur.parentElement;
    }
    return '/' + segs.join('/');
  }

  function domPathOf(el) {
    if (!el || el.nodeType !== 1) return '';
    var segs = [];
    var cur = el;
    while (cur && cur.nodeType === 1 && cur.tagName !== 'BODY' && cur.tagName !== 'HTML') {
      var parent = cur.parentElement;
      var seg = cur.tagName.toLowerCase();
      if (parent) {
        var sibs = Array.prototype.filter.call(parent.children, function(c) { return c.tagName === cur.tagName; });
        if (sibs.length > 1) seg += ':nth-of-type(' + (sibs.indexOf(cur) + 1) + ')';
      }
      segs.unshift(seg);
      cur = parent;
      if (segs.length >= 4) break;
    }
    return segs.join(' > ');
  }

  function describe(el) {
    if (!el || el.nodeType !== 1) return null;
    var attrs = {};
    for (var i = 0; i < el.attributes.length && i < 15; i++) {
      var a = el.attributes[i];
      if (a.name === 'style' || a.name.indexOf('on') === 0) continue;
      attrs[a.name] = a.value.substring(0, 200);
    }
    var classes = (typeof el.className === 'string') ? el.className.trim() : '';
    var txt = (el.innerText || el.textContent || '').trim().replace(/\s+/g, ' ');
    return {
      cssSelector: cssSelector(el),
      xpath: xpathOf(el),
      domPath: domPathOf(el),
      elementId: el.id || '',
      classes: classes,
      attributesJson: JSON.stringify(attrs),
      textFingerprint: txt.substring(0, 160),
      tagName: el.tagName.toLowerCase(),
      parentTag: el.parentElement ? el.parentElement.tagName.toLowerCase() : '',
      childCount: el.children ? el.children.length : 0,
      previewText: txt.substring(0, 220),
      html: el.outerHTML ? el.outerHTML.substring(0, 2000) : ''
    };
  }

  function ensureOverlay() {
    if (state.overlay && document.contains(state.overlay)) return state.overlay;
    var o = document.createElement('div');
    o.id = '__aether_overlay';
    o.setAttribute('style', 'position:absolute;z-index:2147483646;pointer-events:none;border:3px solid #19C6B3;background:rgba(25,198,179,0.12);display:none;transition:all 60ms;box-shadow:0 0 0 1px rgba(0,0,0,0.4);');
    document.documentElement.appendChild(o);
    state.overlay = o;
    return o;
  }

  function positionBox(el, color) {
    if (!el || !document.contains(el)) return;
    var r = el.getBoundingClientRect();
    var o = ensureOverlay();
    o.style.left = (r.left + window.pageXOffset) + 'px';
    o.style.top = (r.top + window.pageYOffset) + 'px';
    o.style.width = Math.max(2, r.width) + 'px';
    o.style.height = Math.max(2, r.height) + 'px';
    o.style.borderColor = color || (state.excludeMode ? '#E46C75' : '#19C6B3');
    o.style.display = 'block';
  }

  function clearPreviewOverlays() {
    state.previewOverlays.forEach(function(o) { if (o.parentNode) o.parentNode.removeChild(o); });
    state.previewOverlays = [];
  }

  function highlightList(elements, color) {
    clearPreviewOverlays();
    elements.slice(0, 100).forEach(function(el) {
      if (!el || !document.contains(el)) return;
      var r = el.getBoundingClientRect();
      if (r.width === 0 || r.height === 0) return;
      var o = document.createElement('div');
      o.setAttribute('style', 'position:absolute;z-index:2147483645;pointer-events:none;border:2px solid ' + color + ';background:rgba(85,153,255,0.14);left:' + (r.left + window.pageXOffset) + 'px;top:' + (r.top + window.pageYOffset) + 'px;width:' + r.width + 'px;height:' + r.height + 'px;');
      document.documentElement.appendChild(o);
      state.previewOverlays.push(o);
    });
  }

  function pushHistory() {
    state.history.push(JSON.stringify({selected: state.selected, currentCss: state.currentEl ? cssSelector(state.currentEl) : null}));
    if (state.history.length > 50) state.history.shift();
    state.future = [];
  }

  function restoreSnapshot(jsonStr) {
    try {
      var snap = JSON.parse(jsonStr);
      state.selected = snap.selected || [];
      state.currentEl = snap.currentCss ? document.querySelector(snap.currentCss) : null;
      if (state.currentEl) positionBox(state.currentEl); else hideBox();
    } catch(e) {}
  }

  function hideBox() { if (state.overlay) state.overlay.style.display = 'none'; }

  function onMove(e) {
    if (!state.enabled) return;
    var el = e.target;
    if (!el || el.id === '__aether_overlay') return;
    state.hoverEl = el;
    if (!state.currentEl) positionBox(el);
  }

  function onClick(e) {
    if (!state.enabled) return;
    e.preventDefault();
    e.stopPropagation();
    e.stopImmediatePropagation();
    state.currentEl = e.target;
    state.history.push(JSON.stringify({selected: state.selected.slice(), currentCss: cssSelector(e.target)}));
    state.future = [];
    // Default click chooses highlighted element immediately into candidate list
    if (!state.multiSelect) state.selected = [];
    var d = describe(state.currentEl);
    var idx = state.selected.findIndex(function(s) { return s.css === d.cssSelector; });
    if (idx >= 0) state.selected.splice(idx, 1);
    else state.selected.push({css: d.cssSelector, exclude: !!state.excludeMode, descriptor: d});
    positionBox(state.currentEl);
    if (window.AetherBridge) window.AetherBridge.onCandidate(JSON.stringify({current: d, selected: state.selected}));
  }

  function onScrollOrResize() {
    if (state.enabled && state.currentEl) positionBox(state.currentEl);
  }

  state.enable = function(on) {
    state.enabled = !!on;
    if (!on) { hideBox(); clearPreviewOverlays(); }
    else ensureOverlay();
  };
  state.setFlags = function(multi, exclude) {
    state.multiSelect = !!multi;
    state.excludeMode = !!exclude;
  };
  state.chooseThis = function() {
    var el = state.currentEl || state.hoverEl;
    if (!el) return JSON.stringify({ok: false, message: 'Tap an element in the page first'});
    pushHistory();
    var d = describe(el);
    if (!state.multiSelect) state.selected = [];
    state.selected.push({css: d.cssSelector, exclude: !!state.excludeMode, descriptor: d});
    positionBox(el);
    return JSON.stringify({ok: true, action: 'CHOOSE_THIS', current: d, selected: state.selected});
  };
  state.expandSelection = function() {
    var el = state.currentEl || state.hoverEl;
    if (!el || !el.parentElement || el.tagName === 'BODY') return JSON.stringify({ok: false, message: 'Cannot expand above body'});
    pushHistory();
    var parent = el.parentElement;
    state.currentEl = parent;
    var d = describe(parent);
    if (!state.multiSelect) state.selected = [];
    state.selected = state.selected.filter(function(s) { return s.css !== d.cssSelector; });
    state.selected.push({css: d.cssSelector, exclude: !!state.excludeMode, descriptor: d});
    positionBox(parent);
    return JSON.stringify({ok: true, action: 'EXPAND_SELECTION', current: d, selected: state.selected});
  };
  state.includeSimilar = function(applyPreview) {
    var el = state.currentEl || state.hoverEl;
    if (!el) return JSON.stringify({ok: false, message: 'Tap a reference element first'});
    var tag = el.tagName.toLowerCase();
    var cls = (typeof el.className === 'string') ? el.className.trim().split(/\s+/).filter(Boolean) : [];
    var candidates = Array.prototype.slice.call(document.getElementsByTagName(tag)).filter(function(other) {
      if (other.id === '__aether_overlay') return false;
      if (!cls.length) return other.parentElement && el.parentElement && other.parentElement.tagName === el.parentElement.tagName;
      return cls.every(function(c) { return (' ' + other.className + ' ').indexOf(' ' + c + ' ') >= 0; });
    });
    var selectors = candidates.map(function(c) { return cssSelector(c); });
    var previews = candidates.slice(0, 80).map(function(c) {
      return {css: cssSelector(c), text: (c.innerText || c.textContent || '').trim().replace(/\s+/g, ' ').substring(0, 180), tag: tag};
    });
    if (applyPreview !== false) {
      clearPreviewOverlays();
      highlightList(candidates, '#5599FF');
    }
    var descs = candidates.slice(0, 50).map(function(c) { return describe(c); });
    return JSON.stringify({ok: true, action: 'INCLUDE_SIMILAR_ELEMENTS', count: candidates.length, selectors: selectors, previews: previews, descriptors: descs});
  };
  state.commitSimilar = function() {
    var res = JSON.parse(state.includeSimilar(false));
    if (!res.ok) return JSON.stringify(res);
    pushHistory();
    res.descriptors.forEach(function(d) {
      if (!state.selected.some(function(s) { return s.css === d.cssSelector; })) {
        state.selected.push({css: d.cssSelector, exclude: !!state.excludeMode, descriptor: d});
      }
    });
    clearPreviewOverlays();
    return JSON.stringify({ok: true, action: 'CONFIRM_SIMILAR', selected: state.selected});
  };
  state.removeLastOrSelector = function(css) {
    pushHistory();
    if (css) state.selected = state.selected.filter(function(s) { return s.css !== css; });
    else if (state.selected.length) state.selected.pop();
    clearPreviewOverlays();
    return JSON.stringify({ok: true, selected: state.selected});
  };
  state.undo = function() {
    if (!state.history.length) return JSON.stringify({ok: false, message: 'Nothing to undo'});
    state.future.push(JSON.stringify({selected: state.selected, currentCss: state.currentEl ? cssSelector(state.currentEl) : null}));
    var snap = state.history.pop();
    restoreSnapshot(snap);
    return JSON.stringify({ok: true, selected: state.selected, current: state.currentEl ? describe(state.currentEl) : null});
  };
  state.redo = function() {
    if (!state.future.length) return JSON.stringify({ok: false, message: 'Nothing to redo'});
    state.history.push(JSON.stringify({selected: state.selected, currentCss: state.currentEl ? cssSelector(state.currentEl) : null}));
    var snap = state.future.pop();
    restoreSnapshot(snap);
    return JSON.stringify({ok: true, selected: state.selected, current: state.currentEl ? describe(state.currentEl) : null});
  };
  state.clear = function() {
    pushHistory();
    state.selected = [];
    state.currentEl = null;
    clearPreviewOverlays();
    hideBox();
    return JSON.stringify({ok: true, selected: []});
  };
  state.getState = function() {
    return JSON.stringify({enabled: state.enabled, selected: state.selected, current: state.currentEl ? describe(state.currentEl) : null});
  };
  state.getPageHtml = function() { return document.documentElement.outerHTML; };

  document.addEventListener('mousemove', onMove, true);
  document.addEventListener('touchstart', onMove, {capture: true, passive: true});
  document.addEventListener('click', onClick, true);
  window.addEventListener('scroll', onScrollOrResize, {passive: true});
  window.addEventListener('resize', onScrollOrResize);
  return 'aether-selector-ready';
})();
