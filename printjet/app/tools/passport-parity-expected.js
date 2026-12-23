// Makes the expected outputs for the Android port's parity test (PassportParityTest.kt): runs
// SnapForge's own passport code, taken out of its files as written, on the random inputs that the
// iPhone port's parity check uses (ios/Tests/SnapForgeParity/parity.js, same generator and seed),
// and writes what it got. The Swift port matches these outputs 768/768, so the file is also what
// the Swift code gives. Big pixel outputs are stored as SHA-256 of their bytes. Both ports depart
// from SnapForge in one place, a real head's proportions: SnapForge's fit is run with the ports'
// eye line (portEye below) and the ports are given the head SnapForge's face model sees, as the
// iPhone's parity.js does.
// usage: node passport-parity-expected.js <snapforge checkout> <out.json>
const fs = require('fs');
const crypto = require('crypto');
const [SF, OUT] = process.argv.slice(2);
const blk = fs.readFileSync(SF + '/public/js/01-block.js', 'utf8');
const enh = fs.readFileSync(SF + '/public/js/passport-enhancer.js', 'utf8');

/** The text of `function name(...) {...}` in src, by brace matching. */
function fn(src, name) {
  const start = src.indexOf('function ' + name + '(');
  if (start < 0) throw new Error('no function ' + name);
  let depth = 0;
  for (let i = src.indexOf('{', start); i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}' && --depth === 0) return src.slice(start, i + 1);
  }
  throw new Error('unbalanced ' + name);
}
function between(src, a, b) {
  const i = src.indexOf(a), j = src.indexOf(b, i);
  if (i < 0 || j < 0) throw new Error('no segment ' + a);
  return src.slice(i, j);
}

// Deterministic random numbers (mulberry32).
let seed = 20261218;
function rnd() { seed |= 0; seed = seed + 0x6D2B79F5 | 0; let t = Math.imul(seed ^ seed >>> 15, 1 | seed); t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t; return ((t ^ t >>> 14) >>> 0) / 4294967296; }
const ri = (a, b) => a + Math.floor(rnd() * (b - a + 1));

const PRESETS = new Function(between(blk, 'var MM=function', 'var SHEET_A') + 'return PRESETS;')();
const SHEET = new Function(between(blk, 'var SHEET_A', ';\n') + '; return {SHEET_A, SHEET_B, PREVIEW_H};')();

// The port's eye line (PassportPreset.eyeLine): where a real head between SnapForge's crown and chin
// guides has its eyes, eyes to chin being 0.48 of the head (Passport.EYES_TO_CHIN) rather than
// SnapForge's 0.55. The USA sets its eye height, so the port keeps SnapForge's 0.38 there. SnapForge's
// autoFit() is handed this eye line below, as the iPhone's parity.js hands it the Swift port's.
const EYES_TO_CHIN = 0.48;
function portEye(preset) {
  const head = preset.head || 0.70;
  return preset.id === 'us' ? preset.eye : (1 - head) * 0.45 + (1 - EYES_TO_CHIN) * head;
}

// ---- cases
const cases = { lighting: [], flood: [], matte: [], stats: [], fit: [], checks: [], jpeg: [] };
for (let n = 0; n < 60; n++) {
  const l = [ri(-50, 50), ri(-50, 50), ri(0, 50), ri(0, 30)];
  if (n === 0) l.splice(0, 4, 12, 8, 10, 5);
  const px = []; for (let i = 0; i < 400; i++) px.push(ri(0, 255), ri(0, 255), ri(0, 255), ri(0, 255));
  cases.lighting.push({ l, px });
}
function picture(w, h) {
  // a wall with noise, a "person" block and a few stray blocks
  const wall = [ri(150, 255), ri(150, 255), ri(150, 255)], px = [];
  const bx = [ri(1, w / 3 | 0), ri(1, h / 3 | 0), ri(w / 2 | 0, w - 2), ri(h / 2 | 0, h - 1)];
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const inBody = x >= bx[0] && y >= bx[1] && x <= bx[2] && y <= bx[3];
    const base = inBody ? [ri(20, 120), ri(10, 90), ri(10, 90)] : wall.map(v => Math.max(0, Math.min(255, v + ri(-40, 40))));
    px.push(base[0], base[1], base[2], 255);
  }
  return px;
}
for (let n = 0; n < 30; n++) { const w = ri(6, 48), h = ri(6, 40); cases.flood.push({ w, h, tol: ri(15, 160), px: picture(w, h) }); }
for (let n = 0; n < 24; n++) {
  const w = ri(8, 90), h = ri(8, 90), px = picture(w, h), mask = [];
  const cx = ri(0, w), cy = ri(0, h), r = ri(3, Math.max(4, Math.min(w, h)));
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
    const d = Math.hypot(x - cx, y - cy) - r;
    mask.push(Math.max(0, Math.min(255, Math.round(128 - d * ri(10, 60) + ri(-20, 20)))));
  }
  cases.matte.push({ w, h, px, mask });
}
for (let n = 0; n < 12; n++) {
  const w = n === 0 ? 358 : ri(20, 120), h = n === 0 ? 460 : ri(20, 150), px = [];
  for (let i = 0; i < w * h; i++) px.push(ri(0, 255), ri(0, 255), ri(0, 255), 255);
  cases.stats.push({ w, h, px });
}
for (let n = 0; n < 60; n++) {
  const p = PRESETS[n % PRESETS.length], iw = ri(200, 1600), ih = ri(200, 1600);
  cases.fit.push({ preset: p.id, iw, ih, ex: ri(0, iw), ey: ri(0, ih * 0.7 | 0), cy: 0 });
  const c = cases.fit[n]; c.cy = c.ey + ri(5, ih / 2 | 0);
}
for (let n = 0; n < 400; n++) {
  const p = PRESETS[n % PRESETS.length];
  cases.checks.push({
    preset: p.id,
    face: rnd() < 0.15 ? null : [ri(0, 1600), ri(0, 1600), ri(0, 1600) + rnd() * 30, ri(0, 1600) + rnd() * 30, ri(60, 900)],
    scale: 0.05 + rnd() * 1.2, offX: ri(-900, 300), offY: ri(-900, 300), removed: rnd() < 0.3,
    stats: [rnd() * 70, rnd() * 260],
  });
  const c = cases.checks[n];
  if (c.face) { c.face[3] = c.face[2] + (rnd() < 0.5 ? rnd() * 0.12 * c.face[4] : 0); }
}
for (let n = 0; n < 40; n++) {
  const jfif = rnd() < 0.5, len = ri(30, 300), buf = [0xFF, 0xD8];
  if (jfif) buf.push(0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x00, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00);
  else buf.push(0xFF, 0xE1, 0x00, 0x08, 1, 2, 3, 4, 5, 6);
  while (buf.length < len) buf.push(ri(0, 255));
  cases.jpeg.push({ buf, dpi: ri(72, 600), min: rnd() < 0.3 ? ri(10, len) : ri(len + 1, 60000) });
}

const sha = (a) => crypto.createHash('sha256').update(Buffer.from(Array.from(a))).digest('hex');
const out = { seed, lighting: [], flood: [], matte: [], matteInputs: [], stats: [], sheets: [], fit: [], checks: [], jpeg: [] };

// ---- lighting (passport-enhancer.js applyLighting)
const applyLighting = new Function(fn(enh, 'applyLighting') + 'return applyLighting;')();
cases.lighting.forEach((c) => { const d = Uint8ClampedArray.from(c.px); applyLighting(d, ...c.l); out.lighting.push(sha(d)); });

// ---- flood fill (removeBgLocal) with a canvas that hands over the pixels
cases.flood.forEach((c) => {
  let result;
  const document = { createElement() { const cv = { getContext() { return {
    drawImage() {}, getImageData() { return { data: Uint8ClampedArray.from(c.px) }; }, putImageData(id) { result = id.data; } }; } }; return cv; } };
  const removeBgLocal = new Function('document', fn(blk, 'removeBgLocal') + 'return removeBgLocal;')(document);
  removeBgLocal({ naturalWidth: c.w, naturalHeight: c.h }, c.tol);
  out.flood.push(sha(result));
});

// ---- matte edge (removeBgAI, from the background grid to the alpha)
const matteText = between(blk, '/* coarse grid of local background colour', 'ox.putImageData(od,0,0);');
const matte = new Function('W', 'H', 'pa', 'd', 'var i;' + matteText + 'return d;');
cases.matte.forEach((c) => {
  const pa = new Uint8ClampedArray(c.w * c.h * 4);
  c.mask.forEach((v, i) => { pa[i * 4] = pa[i * 4 + 1] = pa[i * 4 + 2] = v; pa[i * 4 + 3] = 255; });
  out.matte.push(sha(matte(c.w, c.h, pa, Uint8ClampedArray.from(c.px))));
  out.matteInputs.push(sha(c.mask.concat(c.px)));
});

// ---- photo check measurements (_stats)
cases.stats.forEach((c) => {
  const document = { createElement() { return { getContext() { return { getImageData() { return { data: Uint8ClampedArray.from(c.px) }; } }; } }; } };
  const stats = new Function('document', 'renderComposite', 'pw', 'ph', fn(blk, '_lum') + fn(blk, '_stats') + 'return _stats;')(document, () => {}, c.w, c.h);
  const s = stats();
  out.stats.push([s.bgStd, s.faceLum]);
});

// ---- sheets, dims, frame, names (sheetPlan, composeSheet, composeEnhancedSheet, refreshDims, setPreviewSize)
PRESETS.forEach((preset) => {
  const s = { id: preset.id };
  const draws = [], moves = [];
  const ctx = new Proxy({}, { get(t, k) { if (k === 'drawImage') return (img, x, y) => draws.push(x, y); if (k === 'moveTo') return (x, y) => moves.push([x, y]); return t[k] || (() => {}); }, set(t, k, v) { t[k] = v; return true; } });
  const document = { createElement() { return { getContext() { return ctx; } }; } };
  const scope = { preset, document, renderComposite() {}, ...SHEET };
  const run = (body) => new Function(...Object.keys(scope), body)(...Object.values(scope));
  const plan = run(fn(blk, 'cell') + fn(blk, 'sheetPlan') + 'return sheetPlan();');
  s.plan = [plan.w, plan.h, plan.cols, plan.rows, plan.count];
  draws.length = 0;
  run(fn(blk, 'cell') + fn(blk, 'sheetPlan') + fn(blk, 'composeSheet') + 'return composeSheet();');
  s.sheet = draws.slice();
  draws.length = 0; moves.length = 0;
  const PP = { getImg: () => ({}), getPreset: () => preset, getPrint: () => ({ w: preset.printW || preset.w, h: preset.printH || preset.h }), renderC() {} };
  new Function('__PP', 'document', fn(enh, 'composeEnhancedSheet') + 'return composeEnhancedSheet();')(PP, document);
  s.marks = draws.slice();
  s.tlen = moves[0][1] - draws[1];
  const dims = { textContent: '' }, sheetInfo = { textContent: '' };
  new Function('preset', 'dims', 'sheetInfo', 'SHEET_A', 'SHEET_B', fn(blk, 'cell') + fn(blk, 'sheetPlan') + fn(blk, 'refreshDims') + fn(blk, 'refreshSheetInfo') + 'refreshDims(); refreshSheetInfo();')(preset, dims, sheetInfo, SHEET.SHEET_A, SHEET.SHEET_B);
  s.dims = dims.textContent;
  s.sheetinfo = sheetInfo.textContent;
  const el = () => ({ style: {} });
  s.frame = new Function('preset', 'PREVIEW_H', 'pv', 'gd', 'fitFrame', 'var pw, ph;' + fn(blk, 'cell') + fn(blk, 'setPreviewSize') + 'setPreviewSize(); return [pw, ph];')(preset, SHEET.PREVIEW_H, el(), el(), () => {});
  // File names, with the expressions from 01-block.js and passport-enhancer.js (parity.js checks they are still there).
  s.single = 'passport-' + preset.id + '-' + preset.w + 'x' + preset.h + '.jpg';
  s.cutname = 'passport-sheet-cutmarks-' + preset.label.replace(/[^a-z0-9]/gi, '') + '.jpg';
  s.pdfname = (preset.label ? preset.label.replace(/[^a-z0-9]+/gi, '_').replace(/^_+|_+$/g, '') : 'passport') + '.pdf';
  s.head = [preset.head || 0.70, preset.eye || 0.42];
  s.eye = portEye(preset);
  // drawGuides(): the crown, chin and eye lines SnapForge draws in the editor frame, in that order.
  const ys = [];
  const gctx = new Proxy({}, { get(t, k) { if (k === 'moveTo') return (x, y) => ys.push(y); return t[k] || (() => {}); }, set(t, k, v) { t[k] = v; return true; } });
  new Function('gctx', 'pw', 'ph', 'showGuides', 'preset', 'getComputedStyle', 'document', fn(blk, 'drawGuides') + 'drawGuides();')(
    gctx, s.frame[0], s.frame[1], true, preset, () => ({ fontFamily: 'sans-serif' }), { body: {} });
  s.guides = ys;
  out.sheets.push(s);
});

// ---- frame fit: fitImage + syncZoom, and autoFit with a stand-in face model. The port puts the
// eyes where a real head between the guides has them (portEye) and measures the head with eyes to
// chin at 0.48 of it, not 0.55; PassportParityTest gives the port the same head SnapForge's model
// sees, and SnapForge gets the port's eye line here, so everything else is still compared.
cases.fit.forEach((c) => {
  const sf = PRESETS.find(p => p.id === c.preset);
  const preset = Object.assign({}, sf, { eye: portEye(sf) });
  const frame = new Function('preset', 'PREVIEW_H', 'var pw, ph;' + fn(blk, 'cell') + 'var p=cell(); ph=PREVIEW_H; pw=Math.round(PREVIEW_H*p.w/p.h); return [pw, ph];')(preset, SHEET.PREVIEW_H);
  const sync = (v) => ({ then(f) { const r = f(v); return r && r.then ? r : sync(r); }, catch() { return this; } });
  const preds = [{ topLeft: [0, 0], bottomRight: [10, c.cy], landmarks: [[c.ex, c.ey], [c.ex, c.ey]] }];
  const r = new Function('preset', 'img', 'originalImg', 'zoom', 'pw', 'ph', 'loadFaceModel', 'showOv', 'hideOv', 'toast', 'render',
    'var scale, offX, offY, lastFace;' + fn(blk, 'syncZoom') + fn(blk, 'fitImage') + fn(blk, 'autoFit') +
    'fitImage(); var a=[scale, offX, offY, +zoom.min, +zoom.max]; autoFit(); return a.concat([scale, offX, offY]);')(
    preset, { naturalWidth: c.iw, naturalHeight: c.ih }, {}, {}, frame[0], frame[1],
    () => sync({ estimateFaces: () => preds }), () => {}, () => {}, () => {}, () => {});
  out.fit.push(r);
});

// ---- the photo check rows (runCheck + _row), read back from its HTML
const COL = { '#2e9e6b': 'OK', '#c2870e': 'WARN', '#c4453a': 'BAD' };
cases.checks.forEach((c) => {
  const preset = PRESETS.find(p => p.id === c.preset);
  const frame = [Math.round(SHEET.PREVIEW_H * (preset.printW || preset.w) / (preset.printH || preset.h)), SHEET.PREVIEW_H];
  const list = { innerHTML: '' };
  const lastFace = c.face && { eyeX: c.face[0], eyeY: c.face[1], rY: c.face[2], lY: c.face[3], headPx: Math.max(1, (c.face[1] + c.face[4] * 0.48 - c.face[1]) / 0.48) };  // as PassportParityTest builds it
  new Function('$', 'img', 'lastFace', 'scale', 'offX', 'ph', 'pw', 'preset', 'removed', '_stats', fn(blk, '_row') + fn(blk, 'runCheck') + 'runCheck();')(
    () => list, {}, lastFace, c.scale, c.offX, frame[1], frame[0], preset, c.removed, () => ({ bgStd: c.stats[0], faceLum: c.stats[1] }));
  const rows = [];
  const re = /background:(#[0-9a-f]{6});[^>]*>[^<]*<\/span><span[^>]*>(.*?)<\/span><\/div>/g;
  let m;
  while ((m = re.exec(list.innerHTML))) {
    const body = m[1] && m[2];
    const tip = /^(.*?) <span style="color:var\(--muted\)">\u2014 (.*?)<\/span>$/.exec(body);
    rows.push(COL[m[1]] + '|' + (tip ? tip[1] : body) + '|' + (tip ? tip[2] : ''));
  }
  out.checks.push(rows);
});

// ---- JPEG header and padding (setJpegDpi, padJpeg)
const jp = new Function(fn(blk, 'setJpegDpi') + fn(blk, 'padJpeg') + 'return {setJpegDpi, padJpeg};')();
cases.jpeg.forEach((c) => {
  const a = jp.setJpegDpi(new Uint8Array(c.buf), c.dpi), b = jp.padJpeg(new Uint8Array(c.buf), c.min);
  out.jpeg.push([sha(a), a.length, sha(b), b.length]);
});

fs.writeFileSync(OUT, JSON.stringify(out));
console.log('wrote', OUT, 'seed', seed);
