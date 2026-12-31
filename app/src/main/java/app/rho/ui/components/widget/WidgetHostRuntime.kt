package app.rho.ui.components.widget

/**
 * Exposes Preact + HTM globals from a single unified hook export map (`__rhoHooks`) so both
 * `useState(...)` and `hooks.useState(...)` share the exact same state-persisting wrapper.
 */
internal fun buildWidgetPreactShimJs(): String = """
if (window.preact && window.preactHooks && window.htm) {
  var __rhoRawUseState = window.preactHooks.useState;
  var __rhoNextHookSlot = 0;
  var __rhoHookValues = Object.create(null);
  window.__rhoHookValues = __rhoHookValues;

  function __rhoCanPersist(v) {
    if (v === null || v === undefined) return true;
    var t = typeof v;
    if (t === 'boolean' || t === 'string') return true;
    if (t === 'number') return isFinite(v);
    if (t !== 'object') return false;
    if (typeof Node !== 'undefined' && v instanceof Node) return false;
    try {
      var s = JSON.stringify(v);
      return typeof s === 'string' && s.length <= 4096;
    } catch (_) {
      return false;
    }
  }

  function __rhoMatchesType(saved, initVal) {
    if (initVal === null || initVal === undefined) return true;
    if (Array.isArray(initVal)) return Array.isArray(saved);
    return typeof saved === typeof initVal;
  }

  var __rhoUseState = function(initialState) {
    var slotRef = window.preactHooks.useRef(null);
    var isFirstMount = slotRef.current === null;
    if (isFirstMount) {
      slotRef.current = 'h' + (__rhoNextHookSlot++);
    }
    var slotKey = slotRef.current;
    var pair = __rhoRawUseState(function() {
      var resolvedInit = typeof initialState === 'function' ? initialState() : initialState;
      var savedHooks = window.__rhoInitialState && window.__rhoInitialState.__hooks;
      if (isFirstMount && savedHooks && Object.prototype.hasOwnProperty.call(savedHooks, slotKey)) {
        var restored = savedHooks[slotKey];
        if (__rhoMatchesType(restored, resolvedInit)) {
          __rhoHookValues[slotKey] = restored;
          return restored;
        }
      }
      if (__rhoCanPersist(resolvedInit)) {
        __rhoHookValues[slotKey] = resolvedInit;
      }
      return resolvedInit;
    });
    var rawSet = pair[1];
    var setterRef = window.preactHooks.useRef(null);
    if (!setterRef.current) {
      setterRef.current = function(next) {
        if (typeof next === 'function') {
          rawSet(function(prev) {
            var computed = next(prev);
            if (__rhoCanPersist(computed)) {
              __rhoHookValues[slotKey] = computed;
              if (window.__rhoNotifyStateChange) window.__rhoNotifyStateChange();
            }
            return computed;
          });
        } else {
          if (__rhoCanPersist(next)) {
            __rhoHookValues[slotKey] = next;
            if (window.__rhoNotifyStateChange) window.__rhoNotifyStateChange();
          }
          rawSet(next);
        }
      };
    }
    return [pair[0], setterRef.current];
  };

  var __rhoHooks = Object.assign({}, window.preactHooks, { useState: __rhoUseState });
  window.hooks = __rhoHooks;
  window.h = window.preact.h;
  window.render = window.preact.render;
  window.Fragment = window.preact.Fragment;
  window.html = window.htm.bind(window.preact.h);
  window.useState = __rhoHooks.useState;
  window.useEffect = __rhoHooks.useEffect;
  window.useMemo = __rhoHooks.useMemo;
  window.useRef = __rhoHooks.useRef;
  window.useCallback = __rhoHooks.useCallback;
  window.useReducer = __rhoHooks.useReducer;
}
""".trimIndent()

/**
 * Host bridge script injected into every `rho-widget` document for height sync, state persistence,
 * live theme updates, overflow hints (`.seg` / `table`), touch locking, and canvas helpers.
 */
internal fun buildWidgetBridgeJs(bridgeName: String): String = """
(function() {
  var bridge = window.$bridgeName || null;
  var lastHeight = 0;
  var rafId = 0;
  var touchLocked = false;
  var saveStateTimer = 0;
  var isRestoringState = false;

  function controlKey(el, idx) {
    var tag = (el.tagName || '').toLowerCase();
    var type = (el.type || '').toLowerCase();
    var stable = el.id || el.name || '';
    return stable ? (tag + ':' + type + ':' + stable + ':' + idx) : (tag + ':' + type + ':#' + idx);
  }

  function collectControlState() {
    var state = {};
    var hooks = window.__rhoHookValues;
    if (hooks) {
      var hookKeys = Object.keys(hooks);
      if (hookKeys.length > 0) {
        var hooksCopy = {};
        for (var hi = 0; hi < hookKeys.length; hi++) {
          var hk = hookKeys[hi];
          hooksCopy[hk] = hooks[hk];
        }
        state.__hooks = hooksCopy;
      }
    }
    var els = document.querySelectorAll('input, select, textarea');
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var type = (el.type || '').toLowerCase();
      if (type === 'password' || type === 'file' || type === 'button' || type === 'submit' || type === 'reset') continue;
      var k = controlKey(el, i);
      if (type === 'checkbox' || type === 'radio') {
        state[k] = { t: type, c: !!el.checked, v: el.value };
      } else {
        state[k] = { t: type || el.tagName.toLowerCase(), v: el.value };
      }
    }
    return state;
  }

  function scheduleSaveState() {
    if (isRestoringState || !bridge || !bridge.onStateChange) return;
    if (saveStateTimer) clearTimeout(saveStateTimer);
    saveStateTimer = setTimeout(function() {
      saveStateTimer = 0;
      try {
        bridge.onStateChange(JSON.stringify(collectControlState()));
      } catch (_) {}
    }, 180);
  }
  window.__rhoNotifyStateChange = scheduleSaveState;

  function setNativeValue(el, value) {
    var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype
      : el.tagName === 'SELECT' ? window.HTMLSelectElement.prototype
      : window.HTMLInputElement.prototype;
    var desc = proto && Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) desc.set.call(el, value);
    else el.value = value;
  }

  function restoreControlState() {
    var saved = window.__rhoInitialState;
    if (!saved || typeof saved !== 'object') return;
    window.__rhoInitialState = null;
    isRestoringState = true;
    try {
      var els = document.querySelectorAll('input, select, textarea');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        var type = (el.type || '').toLowerCase();
        var k = controlKey(el, i);
        var entry = saved[k];
        if (!entry || typeof entry !== 'object') continue;
        var expectedType = type || el.tagName.toLowerCase();
        if (entry.t !== expectedType) continue;
        if (type === 'checkbox' || type === 'radio') {
          if (!!el.checked !== !!entry.c) {
            el.checked = !!entry.c;
            el.dispatchEvent(new Event('change', { bubbles: true }));
          }
        } else if (entry.v !== undefined && String(el.value) !== String(entry.v)) {
          setNativeValue(el, String(entry.v));
          el.dispatchEvent(new Event('input', { bubbles: true }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
        }
      }
    } catch (_) {}
    setTimeout(function() { isRestoringState = false; }, 50);
  }

  function updateSegFade(seg) {
    if (!seg) return;
    var maxScroll = seg.scrollWidth - seg.clientWidth;
    if (maxScroll > 2) {
      if (!seg.hasAttribute('data-scrollable')) seg.setAttribute('data-scrollable', '1');
      if (seg.scrollLeft > 2) {
        if (!seg.hasAttribute('data-fade-left')) seg.setAttribute('data-fade-left', '1');
      } else if (seg.hasAttribute('data-fade-left')) {
        seg.removeAttribute('data-fade-left');
      }
      if (seg.scrollLeft < maxScroll - 2) {
        if (!seg.hasAttribute('data-fade-right')) seg.setAttribute('data-fade-right', '1');
      } else if (seg.hasAttribute('data-fade-right')) {
        seg.removeAttribute('data-fade-right');
      }
    } else {
      if (seg.hasAttribute('data-scrollable')) seg.removeAttribute('data-scrollable');
      if (seg.hasAttribute('data-fade-left')) seg.removeAttribute('data-fade-left');
      if (seg.hasAttribute('data-fade-right')) seg.removeAttribute('data-fade-right');
    }
  }

  function hasHorizontalScrollAncestor(el) {
    var p = el.parentElement;
    while (p && p !== document.body && p !== document.documentElement) {
      var ox = getComputedStyle(p).overflowX;
      if (ox === 'auto' || ox === 'scroll') return true;
      p = p.parentElement;
    }
    return false;
  }

  function updateTableOverflow(table) {
    if (!table || hasHorizontalScrollAncestor(table)) {
      if (table && table.hasAttribute('data-overflow-x')) table.removeAttribute('data-overflow-x');
      return;
    }
    var parent = table.parentElement;
    var pcs = parent ? getComputedStyle(parent) : null;
    var padX = pcs ? ((parseFloat(pcs.paddingLeft) || 0) + (parseFloat(pcs.paddingRight) || 0)) : 0;
    var avail = parent ? Math.max(0, parent.clientWidth - padX) : (document.documentElement ? document.documentElement.clientWidth : 0);
    if (!avail) return;
    var overflowing = table.hasAttribute('data-overflow-x')
      ? (table.scrollWidth > table.clientWidth + 2)
      : (table.scrollWidth > avail + 2);
    if (overflowing) {
      if (!table.hasAttribute('data-overflow-x')) table.setAttribute('data-overflow-x', '1');
    } else if (table.hasAttribute('data-overflow-x')) {
      table.removeAttribute('data-overflow-x');
    }
  }

  function updateOverflowHints() {
    var segs = document.querySelectorAll('.seg');
    for (var i = 0; i < segs.length; i++) updateSegFade(segs[i]);
    var tables = document.querySelectorAll('table');
    for (var j = 0; j < tables.length; j++) updateTableOverflow(tables[j]);
  }

  function revealActiveSegButtons() {
    var segs = document.querySelectorAll('.seg');
    for (var i = 0; i < segs.length; i++) {
      var seg = segs[i];
      if (seg.scrollWidth <= seg.clientWidth + 2) continue;
      var activeBtn = seg.querySelector('button.primary, button.active');
      if (!activeBtn) continue;
      var br = activeBtn.getBoundingClientRect();
      var sr = seg.getBoundingClientRect();
      if (br.right > sr.right - 12) {
        seg.scrollLeft += (br.right - sr.right) + 16;
      } else if (br.left < sr.left + 12) {
        seg.scrollLeft = Math.max(0, seg.scrollLeft - (sr.left - br.left) - 16);
      }
      updateSegFade(seg);
    }
  }

  function reportHeight() {
    rafId = 0;
    updateOverflowHints();
    if (!bridge || !bridge.onHeight) return;
    var root = document.documentElement;
    var body = document.body;
    var app = document.getElementById('app');
    var h = 0;
    if (body) {
      var children = body.children;
      for (var i = 0; i < children.length; i++) {
        var child = children[i];
        if (!child || child.tagName === 'SCRIPT' || child.tagName === 'STYLE') continue;
        var cr = child.getBoundingClientRect();
        if (cr.height > 0) {
          var cs = getComputedStyle(child);
          var mb = parseFloat(cs && cs.marginBottom) || 0;
          h = Math.max(h, Math.ceil(cr.bottom + mb));
        }
      }
    }
    if (app) {
      var appRect = app.getBoundingClientRect();
      if (appRect.height > 0) {
        h = Math.max(h, Math.ceil(appRect.bottom));
      }
    }
    if (h <= 0 && body) {
      var bodyRect = body.getBoundingClientRect();
      h = Math.max(Math.ceil(bodyRect.height), body.scrollHeight);
    }
    if (h <= 0 && root) h = root.scrollHeight;
    if (h > 0) {
      var reported = h + 2;
      if (Math.abs(reported - lastHeight) >= 2) {
        lastHeight = reported;
        try { bridge.onHeight(reported); } catch (_) {}
      }
    }
  }

  function scheduleHeight() {
    if (rafId) return;
    rafId = (window.requestAnimationFrame || setTimeout)(reportHeight);
  }

  function setTouchLock(locked) {
    var next = !!locked;
    if (next === touchLocked) return;
    touchLocked = next;
    if (bridge && bridge.onTouchLock) {
      try { bridge.onTouchLock(next); } catch (_) {}
    }
  }

  function isInteractiveTarget(el) {
    while (el && el !== document.body && el !== document.documentElement) {
      var tag = (el.tagName || '').toLowerCase();
      if (tag === 'input' && (el.type === 'range' || el.type === 'color')) return true;
      if (el.hasAttribute && el.hasAttribute('data-interactive')) return true;
      el = el.parentElement;
    }
    return false;
  }

  function reportError(message) {
    if (!bridge || !bridge.onError) return;
    try { bridge.onError(String(message || 'Unknown script error').slice(0, 400)); } catch (_) {}
  }

  window.__rhoApplyTheme = function(vars, isDark) {
    var root = document.documentElement;
    if (!root) return;
    root.setAttribute('data-theme', isDark ? 'dark' : 'light');
    root.style.colorScheme = isDark ? 'dark' : 'light';
    // The host reapplies the theme when a pooled WebView is attached to a new card.
    lastHeight = 0;
    scheduleHeight();
    if (vars && typeof vars === 'object') {
      Object.keys(vars).forEach(function(k) { root.style.setProperty(k, vars[k]); });
    }
    try {
      window.dispatchEvent(new CustomEvent('rho-theme-change', { detail: { isDark: !!isDark, vars: vars } }));
    } catch (_) {}
  };

  window.readTheme = function() {
    var cs = getComputedStyle(document.documentElement);
    function g(n) { return (cs.getPropertyValue(n) || '').trim(); }
    return {
      isDark: document.documentElement.getAttribute('data-theme') === 'dark',
      bg: g('--bg'),
      surface: g('--surface'),
      surface2: g('--surface-2'),
      text: g('--text'),
      muted: g('--text-muted'),
      primary: g('--primary'),
      onPrimary: g('--on-primary'),
      primaryContainer: g('--primary-container'),
      onPrimaryContainer: g('--on-primary-container'),
      secondaryContainer: g('--secondary-container'),
      onSecondaryContainer: g('--on-secondary-container'),
      border: g('--border'),
      ok: g('--ok'),
      warn: g('--warn'),
      error: g('--error')
    };
  };

  window.setupCanvas = function(canvas) {
    if (!canvas) return null;
    var dpr = Math.min(2, window.devicePixelRatio || 1);
    var w = canvas.clientWidth;
    var h = canvas.clientHeight;
    if (!w || !h) return null;
    var cw = Math.round(w * dpr);
    var ch = Math.round(h * dpr);
    if (canvas.width !== cw || canvas.height !== ch) {
      canvas.width = cw;
      canvas.height = ch;
    }
    var ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    return { ctx: ctx, w: w, h: h };
  };

  window.rhoWidget = {
    setTouchLock: setTouchLock,
    refreshHeight: scheduleHeight,
    reportError: reportError,
    isDark: function() { return document.documentElement.getAttribute('data-theme') === 'dark'; }
  };

  window.addEventListener('error', function(e) {
    if (e && e.message) reportError(e.message);
  });
  window.addEventListener('unhandledrejection', function(e) {
    var r = e && e.reason;
    reportError(r && (r.message || String(r)));
  });

  document.addEventListener('touchstart', function(e) {
    if (isInteractiveTarget(e.target)) setTouchLock(true);
  }, { passive: true, capture: true });
  document.addEventListener('touchend', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('touchcancel', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('pointerdown', function(e) {
    if (isInteractiveTarget(e.target)) setTouchLock(true);
  }, { passive: true, capture: true });
  document.addEventListener('pointerup', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('pointercancel', function() { setTouchLock(false); }, { passive: true, capture: true });
  document.addEventListener('focusin', function(e) {
    if (bridge && bridge.onEditorFocus && (e.target.matches('input, textarea') || e.target.isContentEditable)) {
      bridge.onEditorFocus();
    }
  }, true);
  document.addEventListener('input', scheduleSaveState, { passive: true, capture: true });
  document.addEventListener('change', scheduleSaveState, { passive: true, capture: true });
  document.addEventListener('scroll', function(e) {
    var target = e.target;
    if (target && target.classList && target.classList.contains('seg')) {
      updateSegFade(target);
    }
  }, { passive: true, capture: true });
  document.addEventListener('click', function(e) {
    var btn = e.target && e.target.closest ? e.target.closest('.seg > button') : null;
    if (!btn) return;
    var seg = btn.parentElement;
    if (!seg || seg.scrollWidth <= seg.clientWidth + 2) return;
    var br = btn.getBoundingClientRect();
    var sr = seg.getBoundingClientRect();
    if (br.right > sr.right - 16) {
      seg.scrollTo({ left: seg.scrollLeft + (br.right - sr.right) + 16, behavior: 'smooth' });
    } else if (br.left < sr.left + 16) {
      seg.scrollTo({ left: Math.max(0, seg.scrollLeft - (sr.left - br.left) - 16), behavior: 'smooth' });
    }
  }, true);
  window.addEventListener('resize', updateOverflowHints);

  window.addEventListener('load', function() {
    setTimeout(function() {
      restoreControlState();
      revealActiveSegButtons();
    }, 30);
    scheduleHeight();
    setTimeout(scheduleHeight, 120);
    setTimeout(scheduleHeight, 400);
    setTimeout(scheduleHeight, 800);
    if (window.ResizeObserver && document.body) {
      try {
        var ro = new ResizeObserver(scheduleHeight);
        ro.observe(document.body);
        var appEl = document.getElementById('app');
        if (appEl) ro.observe(appEl);
      } catch (_) {}
    }
    if (window.MutationObserver && document.body) {
      try {
        new MutationObserver(scheduleHeight).observe(document.body, {
          childList: true,
          subtree: true,
          attributes: true,
          attributeFilter: ['style', 'class', 'open', 'hidden']
        });
      } catch (_) {}
    }
  });
  document.addEventListener('DOMContentLoaded', scheduleHeight);
})();
""".trimIndent()
