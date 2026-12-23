/*
 * PrintJet Word layout pass. Runs once in the converted document before it is printed to PDF.
 * Word tab stops have no CSS equivalent, so each tab (span.t) is sized here: the text column on
 * screen is exactly as wide as on paper, so a width measured now holds on every printed page.
 * It also waits for the bundled fonts and the pictures. window.__pjLayout reads "running",
 * then "done:<tabs>" (or "error:<message>").
 */
(function () {
  // typeof: a bookmark or element called __pjLayout in the document also shows up on window.
  if (typeof window.__pjLayout === 'string') return;
  window.__pjLayout = 'running';

  var PX = 96 / 72;
  var PARA = 'p,h1,h2,h3,h4,h5,h6,.bp';

  function num(s) { var n = parseFloat(s); return isNaN(n) ? 0 : n; }

  function stopsOf(p, deftab) {
    var stops = [];
    var raw = p.getAttribute('data-tabs');
    if (raw) raw.split(';').forEach(function (s) {
      var f = s.split(',');
      var pos = num(f[0]) * PX;
      if (pos > 0) stops.push({ pos: pos, align: f[1] || 'left', leader: f[2] || '' });
    });
    var hang = p.getAttribute('data-hang');
    // Word treats a hanging indent as a tab stop, which is how list text lines up.
    if (hang !== null && num(hang) > 0) {
      var h = num(hang) * PX;
      if (!stops.some(function (s) { return Math.abs(s.pos - h) < 0.5; })) stops.push({ pos: h, align: 'left', leader: '', hang: true });
    }
    stops.sort(function (a, b) { return a.pos - b.pos; });
    var last = 0;
    stops.forEach(function (s) { if (!s.hang && s.pos > last) last = s.pos; });
    return { list: stops, last: last, def: deftab > 0 ? deftab : 36 * PX };
  }

  // The width of the text after a tab, up to the next tab or the end of its line.
  function segment(p, tab, next, rtl, scale, decimal) {
    var r = document.createRange();
    r.setStartAfter(tab);
    if (next) r.setEndBefore(next); else r.setEnd(p, p.childNodes.length);
    if (decimal) {
      var w = document.createTreeWalker(p, NodeFilter.SHOW_TEXT);
      var n;
      while ((n = w.nextNode())) {
        if (!r.intersectsNode(n)) continue;
        var start = n === r.startContainer ? r.startOffset : 0;
        var i = n.data.indexOf('.', start);
        if (i < 0) i = n.data.indexOf(',', start);
        if (i >= 0) {
          var cmp = r.comparePoint(n, i);
          if (cmp === 0) { r.setEnd(n, i); break; }
        }
      }
    }
    var rects = r.getClientRects();
    var first = null, lo = Infinity, hi = -Infinity;
    for (var k = 0; k < rects.length; k++) {
      var q = rects[k];
      if (q.width <= 0 && q.height <= 0) continue;
      if (!first) first = q;
      if (q.top >= first.bottom) continue;
      if (q.left < lo) lo = q.left;
      if (q.right > hi) hi = q.right;
    }
    return first && hi > lo ? (hi - lo) / scale : 0;
  }

  function inlineLength(v) {
    if (!v) return 0;
    var n = num(v);
    if (/pt$/.test(v)) return n * PX;
    return n;
  }

  function layoutPara(p, tabs, deftab) {
    var stops = stopsOf(p, deftab);
    var rtl = getComputedStyle(p).direction === 'rtl';
    tabs.forEach(function (t) { t.style.width = '0px'; t.className = 't'; });
    // How many screen pixels one CSS pixel of this paragraph takes (tables shrunk with zoom).
    tabs[0].style.width = '100px';
    var scale = tabs[0].getBoundingClientRect().width / 100 || 1;
    tabs[0].style.width = '0px';
    var ml = inlineLength(p.style.marginInlineStart || p.style.marginLeft);
    var mr = inlineLength(p.style.marginInlineEnd || p.style.marginRight);
    var box = p.getBoundingClientRect();
    var startEdge = rtl ? box.right + Math.min(mr, 0) * scale : box.left - Math.min(ml, 0) * scale;
    var colWidth = box.width / scale + Math.min(ml, 0) + Math.min(mr, 0);
    for (var i = 0; i < tabs.length; i++) {
      var t = tabs[i];
      var tr = t.getBoundingClientRect();
      var x = (rtl ? startEdge - tr.right : tr.left - startEdge) / scale;
      var stop = null;
      var fixed = t.getAttribute('data-p');
      if (fixed) {
        stop = { pos: fixed === 'center' ? colWidth / 2 : fixed === 'right' ? colWidth : 0, align: fixed, leader: '' };
      } else {
        for (var s = 0; s < stops.list.length; s++) if (stops.list[s].pos > x + 0.5) { stop = stops.list[s]; break; }
        if (!stop) {
          var d = stops.def;
          var pos = (Math.floor((x + 0.5) / d) + 1) * d;
          while (pos <= stops.last) pos += d;
          stop = { pos: pos, align: 'left', leader: '' };
        }
      }
      // A stop past the right margin (common in files made for other paper): Word lets the
      // text run into the margin, which a browser would wrap instead, so stop at the margin.
      var pos = Math.min(stop.pos, colWidth - 1);
      var w = pos - x;
      if (stop.align === 'right' || stop.align === 'end' || stop.align === 'center' || stop.align === 'decimal') {
        var seg = segment(p, t, tabs[i + 1], rtl, scale, stop.align === 'decimal');
        w -= stop.align === 'center' ? seg / 2 : seg;
      }
      if (w < 0) w = 0;
      t.style.width = w.toFixed(2) + 'px';
      if (stop.leader && stop.leader !== 'none') t.className = 't l-' + stop.leader;
    }
  }

  // How many screen pixels one CSS pixel takes inside el (tables shrunk to fit use zoom).
  function zoomAt(el) {
    var probe = document.createElement('span');
    probe.style.cssText = 'display:inline-block;width:100px;height:0;padding:0;border:0;margin:0';
    el.appendChild(probe);
    var k = probe.getBoundingClientRect().width / 100 || 1;
    el.removeChild(probe);
    return k;
  }

  // Word's character scale (w:w, "--w" here) stretches letters sideways. Browsers can't, so the
  // run's letter spacing takes up the difference: the same width, so the same line breaks.
  function stretch() {
    var spans = document.querySelectorAll('span[style*="--w"]');
    var jobs = [];
    var zooms = new Map();
    for (var i = 0; i < spans.length; i++) {
      var s = spans[i];
      var k = num(s.style.getPropertyValue('--w'));
      var n = (s.textContent || '').length;
      if (!k || Math.abs(k - 1) < 0.01 || !n) continue;
      var host = s.closest('.fit') || document.body;
      if (!zooms.has(host)) zooms.set(host, zoomAt(host));
      var rects = s.getClientRects();
      var w = 0;
      for (var r = 0; r < rects.length; r++) w += rects[r].width;
      var ls = getComputedStyle(s).letterSpacing;
      jobs.push([s, (ls === 'normal' ? 0 : num(ls)) + (k - 1) * (w / zooms.get(host)) / n]);
    }
    // Measured first, then changed, so each run is measured once.
    jobs.forEach(function (j) { j[0].style.letterSpacing = j[1].toFixed(3) + 'px'; });
    return jobs.length;
  }

  function layout() {
    try { stretch(); } catch (e) { /* leave the letters as they are */ }
    var deftab = num(document.body.getAttribute('data-deftab')) * PX;
    var groups = new Map();
    var all = document.querySelectorAll('span.t');
    for (var i = 0; i < all.length; i++) {
      var p = all[i].parentElement && all[i].parentElement.closest(PARA);
      if (!p) continue;
      if (!groups.has(p)) groups.set(p, []);
      groups.get(p).push(all[i]);
    }
    var done = 0;
    groups.forEach(function (tabs, p) {
      try { layoutPara(p, tabs, deftab); done += tabs.length; } catch (e) { /* leave this paragraph's tabs as they are */ }
    });
    return done;
  }

  function settle() {
    var waits = [];
    if (document.fonts) {
      document.fonts.forEach(function (f) { waits.push(f.load().catch(function () {})); });
    }
    Array.prototype.forEach.call(document.images, function (img) {
      if (!img.complete) waits.push(new Promise(function (ok) { img.addEventListener('load', ok); img.addEventListener('error', ok); }));
    });
    var all = Promise.all(waits).then(function () { return document.fonts ? document.fonts.ready : null; });
    var timeout = new Promise(function (ok) { setTimeout(ok, 15000); });
    return Promise.race([all, timeout]);
  }

  window.PrintJetLayout = { layout: layout };
  settle().then(function () {
    var n = layout();
    window.__pjLayout = 'done:' + n;
  }).catch(function (e) {
    window.__pjLayout = 'error:' + (e && e.message ? e.message : e);
  });
})();
