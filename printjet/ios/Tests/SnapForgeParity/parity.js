// Parity check: runs SnapForge's own passport code (taken out of its files as written) and the
// Swift port on the same random inputs, and compares every output.
// usage: node parity.js <snapforge checkout> <swift binary>
const fs = require('fs');
const { execFileSync } = require('child_process');
const [SF, SWIFT] = process.argv.slice(2);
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
fs.writeFileSync('cases.json', JSON.stringify(cases));
execFileSync(SWIFT, ['cases.json', 'swift.json'], { stdio: 'inherit' });
const sw = JSON.parse(fs.readFileSync('swift.json', 'utf8'));

let failures = 0, total = 0;
const failedKinds = {};
function same(what, a, b) {
  total++;
  const ok = JSON.stringify(a) === JSON.stringify(b);
  if (!ok) failedKinds[what.split(' ')[0]] = (failedKinds[what.split(' ')[0]] || 0) + 1;
  if (!ok && failures++ < 12) console.log('DIFF', what, '\n  snapforge:', JSON.stringify(a).slice(0, 400), '\n  swift:    ', JSON.stringify(b).slice(0, 400));
}
function near(what, a, b, eps) {
  total++;
  const ok = a.length === b.length && a.every((v, i) => Math.abs(v - b[i]) <= eps * Math.max(1, Math.abs(v)));
  if (!ok) failedKinds[what.split(' ')[0]] = (failedKinds[what.split(' ')[0]] || 0) + 1;
  if (!ok && failures++ < 12) console.log('DIFF', what, '\n  snapforge:', a, '\n  swift:    ', b);
}

// ---- lighting (passport-enhancer.js applyLighting)
const applyLighting = new Function(fn(enh, 'applyLighting') + 'return applyLighting;')();
cases.lighting.forEach((c, n) => {
  const d = Uint8ClampedArray.from(c.px); applyLighting(d, ...c.l);
  same('lighting ' + n + ' ' + c.l, Array.from(d), sw.lighting[n]);
});

// ---- flood fill (removeBgLocal) with a canvas that hands over the pixels
cases.flood.forEach((c, n) => {
  let result;
  const document = { createElement() { const cv = { getContext() { return {
    drawImage() {}, getImageData() { return { data: Uint8ClampedArray.from(c.px) }; }, putImageData(id) { result = id.data; } }; } }; return cv; } };
  const removeBgLocal = new Function('document', fn(blk, 'removeBgLocal') + 'return removeBgLocal;')(document);
  removeBgLocal({ naturalWidth: c.w, naturalHeight: c.h }, c.tol);
  same('flood ' + n, Array.from(result), sw.flood[n]);
});

// ---- matte edge (removeBgAI, from the background grid to the alpha)
const matteText = between(blk, '/* coarse grid of local background colour', 'ox.putImageData(od,0,0);');
const matte = new Function('W', 'H', 'pa', 'd', 'var i;' + matteText + 'return d;');
cases.matte.forEach((c, n) => {
  const pa = new Uint8ClampedArray(c.w * c.h * 4);
  c.mask.forEach((v, i) => { pa[i * 4] = pa[i * 4 + 1] = pa[i * 4 + 2] = v; pa[i * 4 + 3] = 255; });
  same('matte ' + n + ' ' + c.w + 'x' + c.h, Array.from(matte(c.w, c.h, pa, Uint8ClampedArray.from(c.px))), sw.matte[n]);
});

// ---- photo check measurements (_stats)
cases.stats.forEach((c, n) => {
  const document = { createElement() { return { getContext() { return { getImageData() { return { data: Uint8ClampedArray.from(c.px) }; } }; } }; } };
  const stats = new Function('document', 'renderComposite', 'pw', 'ph', fn(blk, '_lum') + fn(blk, '_stats') + 'return _stats;')(document, () => {}, c.w, c.h);
  const s = stats();
  near('stats ' + n, [s.bgStd, s.faceLum], sw.stats[n], 1e-9);
});

// ---- sheets, dims, frame, names (sheetPlan, composeSheet, composeEnhancedSheet, refreshDims, setPreviewSize)
PRESETS.forEach((preset, n) => {
  const s = sw.sheets[n];
  same('preset order', preset.id, s.id);
  const draws = [], moves = [];
  const ctx = new Proxy({}, { get(t, k) { if (k === 'drawImage') return (img, x, y) => draws.push(x, y); if (k === 'moveTo') return (x, y) => moves.push([x, y]); return t[k] || (() => {}); }, set(t, k, v) { t[k] = v; return true; } });
  const document = { createElement() { return { getContext() { return ctx; } }; } };
  const scope = { preset, document, renderComposite() {}, ...SHEET };
  const run = (body) => new Function(...Object.keys(scope), body)(...Object.values(scope));
  const plan = run(fn(blk, 'cell') + fn(blk, 'sheetPlan') + 'return sheetPlan();');
  same(preset.id + ' plan', [plan.w, plan.h, plan.cols, plan.rows, plan.count], s.plan);
  draws.length = 0;
  run(fn(blk, 'cell') + fn(blk, 'sheetPlan') + fn(blk, 'composeSheet') + 'return composeSheet();');
  same(preset.id + ' print sheet', draws.slice(), s.sheet);
  draws.length = 0; moves.length = 0;
  const PP = { getImg: () => ({}), getPreset: () => preset, getPrint: () => ({ w: preset.printW || preset.w, h: preset.printH || preset.h }), renderC() {} };
  new Function('__PP', 'document', fn(enh, 'composeEnhancedSheet') + 'return composeEnhancedSheet();')(PP, document);
  same(preset.id + ' cut-marks sheet', draws.slice(), s.marks);
  same(preset.id + ' mark length', moves[0][1] - draws[1], s.tlen);
  const dims = { textContent: '' }, sheetInfo = { textContent: '' };
  new Function('preset', 'dims', 'sheetInfo', 'SHEET_A', 'SHEET_B', fn(blk, 'cell') + fn(blk, 'sheetPlan') + fn(blk, 'refreshDims') + fn(blk, 'refreshSheetInfo') + 'refreshDims(); refreshSheetInfo();')(preset, dims, sheetInfo, SHEET.SHEET_A, SHEET.SHEET_B);
  same(preset.id + ' dims', dims.textContent, s.dims);
  same(preset.id + ' sheet info', sheetInfo.textContent, s.sheetinfo);
  const el = () => ({ style: {} });
  const frame = new Function('preset', 'PREVIEW_H', 'pv', 'gd', 'fitFrame', 'var pw, ph;' + fn(blk, 'cell') + fn(blk, 'setPreviewSize') + 'setPreviewSize(); return [pw, ph];')(preset, SHEET.PREVIEW_H, el(), el(), () => {});
  same(preset.id + ' frame', frame, s.frame);
  // File names, with the expressions from 01-block.js and passport-enhancer.js.
  same(preset.id + ' single name', 'passport-' + preset.id + '-' + preset.w + 'x' + preset.h + '.jpg', s.single);
  same(preset.id + ' cut-marks name', 'passport-sheet-cutmarks-' + preset.label.replace(/[^a-z0-9]/gi, '') + '.jpg', s.cutname);
  same(preset.id + ' pdf name', (preset.label ? preset.label.replace(/[^a-z0-9]+/gi, '_').replace(/^_+|_+$/g, '') : 'passport') + '.pdf', s.pdfname);
});
for (const expr of ["'passport-'+preset.id+'-'+preset.w+'x'+preset.h+'.jpg'", '"passport-sheet-cutmarks-" + label.replace(/[^a-z0-9]/gi, "") + ".jpg"', "preset.label.replace(/[^a-z0-9]+/gi,'_').replace(/^_+|_+$/g,'')"])
  same('name expression still in SnapForge: ' + expr, true, blk.includes(expr) || enh.includes(expr));

// ---- frame fit: fitImage + syncZoom, and autoFit with a stand-in face model. The port puts the
// eyes where a real head between the guides has them (PassportPreset.eyeLine) and measures the head
// with eyes to chin at 0.48 of it, not 0.55; main.swift gives the port the same head SnapForge's model
// sees, and SnapForge gets the port's eye line here, so everything else is still compared.
cases.fit.forEach((c, n) => {
  const preset = Object.assign({}, PRESETS.find(p => p.id === c.preset), { eye: sw.sheets.find(s => s.id === c.preset).eye });
  const frame = new Function('preset', 'PREVIEW_H', 'var pw, ph;' + fn(blk, 'cell') + 'var p=cell(); ph=PREVIEW_H; pw=Math.round(PREVIEW_H*p.w/p.h); return [pw, ph];')(preset, SHEET.PREVIEW_H);
  const sync = (v) => ({ then(f) { const r = f(v); return r && r.then ? r : sync(r); }, catch() { return this; } });
  const preds = [{ topLeft: [0, 0], bottomRight: [10, c.cy], landmarks: [[c.ex, c.ey], [c.ex, c.ey]] }];
  const out = new Function('preset', 'img', 'originalImg', 'zoom', 'pw', 'ph', 'loadFaceModel', 'showOv', 'hideOv', 'toast', 'render',
    'var scale, offX, offY, lastFace;' + fn(blk, 'syncZoom') + fn(blk, 'fitImage') + fn(blk, 'autoFit') +
    'fitImage(); var a=[scale, offX, offY, +zoom.min, +zoom.max]; autoFit(); return a.concat([scale, offX, offY]);')(
    preset, { naturalWidth: c.iw, naturalHeight: c.ih }, {}, {}, frame[0], frame[1],
    () => sync({ estimateFaces: () => preds }), () => {}, () => {}, () => {}, () => {});
  near('fit ' + n + ' ' + c.preset, out, sw.fit[n], 1e-12);
});

// ---- the photo check rows (runCheck + _row), read back from its HTML
const COL = { '#2e9e6b': 'ok', '#c2870e': 'warn', '#c4453a': 'bad' };
cases.checks.forEach((c, n) => {
  const preset = PRESETS.find(p => p.id === c.preset);
  const frame = [Math.round(SHEET.PREVIEW_H * (preset.printW || preset.w) / (preset.printH || preset.h)), SHEET.PREVIEW_H];
  const list = { innerHTML: '' };
  const lastFace = c.face && { eyeX: c.face[0], eyeY: c.face[1], rY: c.face[2], lY: c.face[3], headPx: Math.max(1, (c.face[1] + c.face[4] * 0.48 - c.face[1]) / 0.48) };  // as main.swift builds it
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
  same('checks ' + n, rows, sw.checks[n]);
});

// ---- JPEG header and padding (setJpegDpi, padJpeg)
const jp = new Function(fn(blk, 'setJpegDpi') + fn(blk, 'padJpeg') + 'return {setJpegDpi, padJpeg};')();
cases.jpeg.forEach((c, n) => {
  same('jpeg dpi ' + n, Array.from(jp.setJpegDpi(new Uint8Array(c.buf), c.dpi)), sw.jpeg[n][0]);
  same('jpeg pad ' + n, Array.from(jp.padJpeg(new Uint8Array(c.buf), c.min)), sw.jpeg[n][1]);
});

console.log(`${total - failures}/${total} outputs identical to SnapForge's code`, failures ? failedKinds : '');
process.exit(failures ? 1 : 0);
