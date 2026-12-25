(function() {
  if (window.__aether && window.__aether.version === '1.2') return;
  var state = {
    version: '1.2',
    enabled: false,
    multiSelect: false,
    excludeMode: false,
    hoverEl: null,
    currentEl: null,
    boxMode: false,
    dragBox: null,
    boxDiv: null,
    suppressClickUntil: 0,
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
    o.setAttribute('style', 'position:absolute;z-index:2147483646;pointer-events:none;border:3px dotted #1E90FF;background:rgba(30,144,255,0.18);display:none;transition:all 60ms;box-shadow:0 0 0 1px rgba(0,0,0,0.4);');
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
    o.style.borderColor = color || (state.excludeMode ? '#E46C75' : '#1E90FF');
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
      o.setAttribute('style', 'position:absolute;z-index:2147483645;pointer-events:none;border:2px dotted ' + color + ';background:rgba(30,144,255,0.18);left:' + (r.left + window.pageXOffset) + 'px;top:' + (r.top + window.pageYOffset) + 'px;width:' + r.width + 'px;height:' + r.height + 'px;');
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
    if (state.boxMode || Date.now() < state.suppressClickUntil) {
      e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
      return;
    }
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

  state.renderSelected = function() {
    clearPreviewOverlays();
    var els = [];
    state.selected.forEach(function(s) {
      try {
        var found = document.querySelectorAll(s.css);
        for (var i = 0; i < found.length && i < 30; i++) els.push(found[i]);
      } catch (e) {}
    });
    if (els.length) highlightList(els, '#1E90FF');
    if (state.currentEl) positionBox(state.currentEl, '#1E90FF');
  };
  state.enable = function(on) {
    state.enabled = !!on;
    if (!on) { hideBox(); clearPreviewOverlays(); if (state._tick) { clearInterval(state._tick); state._tick = null; } }
    else {
      ensureOverlay();
      state.renderSelected();
      if (!state._tick) state._tick = setInterval(function() { if (state.enabled) state.renderSelected(); }, 1400);
    }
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
    state.renderSelected();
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
    state.renderSelected();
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
    state.renderSelected();
    return JSON.stringify({ok: true, action: 'CONFIRM_SIMILAR', selected: state.selected});
  };
  state.removeLastOrSelector = function(css) {
    pushHistory();
    if (css) state.selected = state.selected.filter(function(s) { return s.css !== css; });
    else if (state.selected.length) state.selected.pop();
    clearPreviewOverlays();
    state.renderSelected();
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
    state.renderSelected();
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

  function isOverlayNode(n) {
    return n && (n.id === '__aether_overlay' || n.id === '__aether_box_overlay' || n.id === '__aether_box_dash' || n.getAttribute('data-aether-preview') === '1');
  }
  // Mark preview overlays with a data attribute so box picker ignores them
  var origHighlight = highlightList;
  highlightList = function(elements, color) {
    clearPreviewOverlays();
    elements.slice(0, 100).forEach(function(el) {
      if (!el || !document.contains(el)) return;
      var r = el.getBoundingClientRect();
      if (r.width === 0 || r.height === 0) return;
      var o = document.createElement('div');
      o.setAttribute('data-aether-preview', '1');
      o.setAttribute('style', 'position:absolute;z-index:2147483645;pointer-events:none;border:2px dotted ' + color + ';background:rgba(30,144,255,0.18);left:' + (r.left + window.pageXOffset) + 'px;top:' + (r.top + window.pageYOffset) + 'px;width:' + r.width + 'px;height:' + r.height + 'px;');
      document.documentElement.appendChild(o);
      state.previewOverlays.push(o);
    });
  };

  function cleanOverlaysInDom() {
    document.querySelectorAll('div').forEach(function(d) {
      if (d !== state.overlay && d.style && d.style.zIndex === '2147483645' && d.style.pointerEvents === 'none' && d.id !== '__aether_box_dash') {
        // keep only if tracked in state.previewOverlays
        if (state.previewOverlays.indexOf(d) < 0 && d.getBoundingClientRect().borderStyle !== '') { /* leave unrelated page nodes alone */ }
      }
    });
  }

  function pickAt(x, y) {
    var els = document.elementsFromPoint ? document.elementsFromPoint(x, y) : [];
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      if (el && el.nodeType === 1 && !isOverlayNode(el) && el !== state.overlay) return el;
    }
    return document.elementFromPoint(x, y);
  }

  function pickContainerForBox(x0, y0, x1, y1) {
    var l = Math.min(x0, x1), r = Math.max(x0, x1), t = Math.min(y0, y1), b = Math.max(y0, y1);
    var bw = r - l, bh = b - t;
    var base = pickAt((l + r) / 2, (t + b) / 2) || document.body;
    if (bw < 14 && bh < 14) return base;
    var el = base;
    while (el && el.parentElement && el !== document.body && el.tagName !== 'BODY') {
      var rect = el.getBoundingClientRect();
      if (rect.width >= bw * 0.78 && rect.height >= bh * 0.78) return el;
      el = el.parentElement;
    }
    return base;
  }

  function drawBoxDiv(x0, y0, x1, y1) {
    if (!state.boxDiv || !document.contains(state.boxDiv)) {
      var d = document.createElement('div');
      d.id = '__aether_box_dash';
      document.documentElement.appendChild(d);
      state.boxDiv = d;
    }
    var l = Math.min(x0, x1), t = Math.min(y0, y1);
    var w = Math.abs(x1 - x0), h = Math.abs(y1 - y0);
    state.boxDiv.setAttribute('style', 'position:fixed;left:' + l + 'px;top:' + t + 'px;width:' + w + 'px;height:' + h + 'px;z-index:2147483647;pointer-events:none;border:3px dotted #1E90FF;background:rgba(30,144,255,0.18);box-shadow:0 0 0 9999px rgba(0,0,0,0.04);');
  }

  function removeBoxDiv() {
    if (state.boxDiv && state.boxDiv.parentNode) state.boxDiv.parentNode.removeChild(state.boxDiv);
    state.boxDiv = null;
  }

  function onPointerDown(e) {
    if (!state.enabled || !state.boxMode) return;
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    e.preventDefault(); e.stopPropagation();
    state.dragBox = { x0: e.clientX, y0: e.clientY, x1: e.clientX, y1: e.clientY };
    drawBoxDiv(e.clientX, e.clientY, e.clientX, e.clientY);
  }
  function onPointerMoveBox(e) {
    if (!state.enabled || !state.boxMode || !state.dragBox) return;
    e.preventDefault(); e.stopPropagation();
    state.dragBox.x1 = e.clientX; state.dragBox.y1 = e.clientY;
    drawBoxDiv(state.dragBox.x0, state.dragBox.y0, state.dragBox.x1, state.dragBox.y1);
  }
  function onPointerUpBox(e) {
    if (!state.enabled || !state.boxMode || !state.dragBox) return;
    e.preventDefault(); e.stopPropagation();
    var d = state.dragBox;
    state.dragBox = null;
    removeBoxDiv();
    state.suppressClickUntil = Date.now() + 450;
    var el = pickContainerForBox(d.x0, d.y0, d.x1, d.y1);
    if (el) {
      pushHistory();
      state.currentEl = el;
      if (!state.multiSelect) state.selected = [];
      var desc = describe(el);
      var idx = state.selected.findIndex(function(s) { return s.css === desc.cssSelector; });
      if (idx < 0) state.selected.push({css: desc.cssSelector, exclude: !!state.excludeMode, descriptor: desc});
      positionBox(el, '#1E90FF');
      state.renderSelected();
      if (window.AetherBridge) window.AetherBridge.onCandidate(JSON.stringify({current: desc, selected: state.selected}));
    }
  }

  document.addEventListener('pointerdown', onPointerDown, true);
  document.addEventListener('pointermove', onPointerMoveBox, true);
  document.addEventListener('pointerup', onPointerUpBox, true);
  document.addEventListener('pointercancel', onPointerUpBox, true);

  state.enableBox = function(on) {
    state.boxMode = !!on;
    state.dragBox = null;
    if (!on) removeBoxDiv();
    try { document.documentElement.style.cursor = on ? 'crosshair' : ''; } catch(e) {}
    return state.boxMode;
  };

  return 'aether-selector-ready';
})();
