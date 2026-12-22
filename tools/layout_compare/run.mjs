#!/usr/bin/env node
/**
 * SGline layout compare — KaTeX reference geometry vs SGline geometry.
 *
 * Uses an existing local KaTeX installation and browser.
 *   - KaTeX is read in place from a local install (dist served read-only over
 *     127.0.0.1 from its own directory; nothing is installed or downloaded).
 *   - A local headless Chrome/Edge is driven over the DevTools protocol with
 *     Node built-ins (fetch + WebSocket).
 *   - Each LaTeX row is rendered with KaTeX display mode at the requested em size
 *     and measured from the live DOM (trust is granted only for \\htmlId, the
 *     one trusted command SGline's corpus uses):
 *       widthEm  = horizontal extent of the `.katex-html > .base` boxes
 *       heightEm = max ascent + max depth read from the `.strut` boxes
 *                  (strut height = ascent + depth, vertical-align = -depth)
 *     The DOM result is cross-checked against KaTeX's own `__renderToDomTree`
 *     height/depth (recorded as a harness self-check, not as the reference).
 *
 * Inputs
 *   --formulas <tsv>   column 1 = LaTeX, remaining columns ignored (assertions).
 *                      Default: math/src/test/resources/formulas.tsv
 *   --geometry <tsv>   SGline geometry: widthEm<TAB>heightEm per row, no header,
 *                      in the same row order as formulas.tsv.
 *                      Default: math/build/reports/formula/geometry.tsv (optional; pass
 *                      `--geometry none` to skip the comparison).
 *
 * Outputs (default --out tools/layout_compare/out)
 *   katex_geometry.tsv   widthEm<TAB>heightEm per row, `NA<TAB>NA` when KaTeX
 *                        cannot render the row (rows are never dropped)
 *   katex_detail.tsv     per-row measurement details
 *   compare.tsv          KaTeX vs SGline numbers, deltas and status
 *   report.md            human readable summary (deviations + unsupported rows)
 *   summary.json         machine readable summary
 *   preview/NNN.png      standard KaTeX rendering of each supported row
 *   sheet.png            all rows stacked (one overview image)
 *   index.html           preview gallery
 *
 * Usage
 *   node tools/layout_compare/run.mjs
 *   node tools/layout_compare/run.mjs --limit 12 --tol 0.05
 *   node tools/layout_compare/run.mjs --out out/latex-verify/katex
 *
 * Exit codes: 0 report written (deviations are data, not failures),
 *             2 harness/usage error (missing input, no KaTeX, no browser).
 */
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const REPO = path.resolve(HERE, '..', '..');
const KATEX_PREFERRED_VERSION = '0.16.44'; // matches SGline's FontData tables

const USAGE = `node tools/layout_compare/run.mjs [options]

  --formulas <tsv>   LaTeX column TSV (default math/src/test/resources/formulas.tsv)
  --geometry <tsv>   SGline widthEm/heightEm TSV (default math/build/reports/formula/geometry.tsv;
                     pass "none" to skip the comparison)
  --out <dir>        output directory (default tools/layout_compare/out)
  --limit <n>        only the first n formula rows (default 0 = all rows)
  --tol <em>         deviation tolerance in em (default 0.05)
  --em <px>          KaTeX 1em size in px for measurement/preview (default 100)
  --katex <dir>      explicit KaTeX package directory (default: auto-located)
  --chrome <exe>     explicit Chrome/Edge executable (default: auto-located)
  --no-preview       skip PNG previews
  --probe            print located KaTeX / browser / input files and exit
  -h, --help         show this help
`;

function die(message) {
  console.error('[layout_compare] ' + message);
  process.exit(2);
}

function parseArgs(argv) {
  const o = {
    formulas: 'math/src/test/resources/formulas.tsv',
    geometry: 'math/build/reports/formula/geometry.tsv',
    out: 'tools/layout_compare/out',
    limit: 0,
    tol: 0.05,
    em: 100,
    katex: '',
    chrome: '',
    preview: true,
    probe: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const next = () => {
      const v = argv[++i];
      if (v === undefined) die(`missing value for ${a}`);
      return v;
    };
    switch (a) {
      case '--formulas': o.formulas = next(); break;
      case '--geometry': o.geometry = next(); break;
      case '--out': o.out = next(); break;
      case '--limit': o.limit = Number(next()); break;
      case '--tol': o.tol = Number(next()); break;
      case '--em': o.em = Number(next()); break;
      case '--katex': o.katex = next(); break;
      case '--chrome': o.chrome = next(); break;
      case '--no-preview': o.preview = false; break;
      case '--probe': o.probe = true; break;
      case '-h': case '--help': console.log(USAGE); process.exit(0); break;
      default: die(`unknown option ${a}\n${USAGE}`);
    }
  }
  for (const k of ['limit', 'tol', 'em']) {
    if (!Number.isFinite(o[k]) || o[k] < 0) die(`--${k} must be a finite non-negative number`);
  }
  if (o.em <= 0) die('--em must be positive');
  o.formulas = path.isAbsolute(o.formulas) ? o.formulas : path.resolve(REPO, o.formulas);
  o.out = path.isAbsolute(o.out) ? o.out : path.resolve(REPO, o.out);
  o.geometryOff = o.geometry === 'none' || o.geometry === 'off';
  if (!o.geometryOff) o.geometry = path.isAbsolute(o.geometry) ? o.geometry : path.resolve(REPO, o.geometry);
  return o;
}

const rel = (p) => {
  const r = path.relative(REPO, p);
  return r && !r.startsWith('..') ? r.split(path.sep).join('/') : p;
};

// --------------------------------------------------------------------------
// Inputs
// --------------------------------------------------------------------------

function readFormulas(file) {
  if (!fs.existsSync(file)) {
    die(`formulas TSV not found: ${file}\n` +
      '  expected: no header, column 1 = LaTeX, remaining tab separated columns are assertions.');
  }
  const rows = [];
  const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
  for (let n = 0; n < lines.length; n++) {
    const line = lines[n];
    if (!line.trim() || line.trimStart().startsWith('#')) continue;
    const cols = line.split('\t');
    rows.push({ index: rows.length + 1, line: n + 1, latex: cols[0].trim(), assertions: cols.slice(1) });
  }
  return rows;
}

function readGeometry(file) {
  const rows = [];
  const lines = fs.readFileSync(file, 'utf8').split(/\r?\n/);
  for (const line of lines) {
    if (!line.trim()) continue;
    const cols = line.split('\t');
    const w = Number(cols[0]);
    const h = Number(cols[1]);
    rows.push({
      raw: line,
      widthEm: Number.isFinite(w) && w > 0 ? w : null,
      heightEm: Number.isFinite(h) && h > 0 ? h : null,
    });
  }
  return rows;
}

// --------------------------------------------------------------------------
// Local KaTeX and browser discovery
// --------------------------------------------------------------------------

function inspectKatexDir(dir) {
  try {
    const pkg = JSON.parse(fs.readFileSync(path.join(dir, 'package.json'), 'utf8'));
    if (pkg.name !== 'katex') return null;
    const dist = path.join(dir, 'dist');
    if (!fs.existsSync(path.join(dist, 'katex.min.css'))) return null;
    if (!fs.existsSync(path.join(dist, 'katex.mjs'))) return null;
    return { dir, dist, version: String(pkg.version || '?') };
  } catch {
    return null;
  }
}

function findKatex(explicit) {
  const candidates = [];
  const add = (p) => { if (p) candidates.push(p); };
  if (explicit) return inspectKatexDir(explicit) || die('invalid KaTeX directory supplied with --katex');
  add(process.env.SG_KATEX_DIR);
  add(process.env.KATEX_DIR);
  add(path.join(REPO, 'tools/layout_compare/node_modules/katex'));
  add(path.join(REPO, 'node_modules/katex'));
  // bun install cache (packages stay in place; nothing is copied)
  const bunCache = path.join(os.homedir(), '.bun', 'install', 'cache');
  if (fs.existsSync(bunCache)) {
    for (const name of fs.readdirSync(bunCache).sort()) {
      if (name.startsWith('katex@')) add(path.join(bunCache, name));
    }
  }
  // npm global root
  for (const base of [process.env.APPDATA, process.env.PREFIX, '/usr/local/lib'].filter(Boolean)) {
    add(path.join(base, 'node_modules', 'katex'));
    add(path.join(base, 'lib', 'node_modules', 'katex'));
  }
  const found = [];
  const seen = new Set();
  for (const c of candidates) {
    const key = path.resolve(c);
    if (seen.has(key)) continue;
    seen.add(key);
    const info = inspectKatexDir(key);
    if (info) found.push(info);
  }
  if (!found.length) {
    die('no local KaTeX package found.\n' +
      '  looked in: ' + [...seen].join(', ') + '\n' +
      '  pass --katex <dir> or set SG_KATEX_DIR.');
  }
  return found.find((k) => k.version === KATEX_PREFERRED_VERSION) || found[0];
}

function findChrome(explicit) {
  const list = [];
  const add = (p) => { if (p) list.push(p); };
  add(explicit);
  add(process.env.SG_CHROME_PATH);
  add(process.env.CHROME_PATH);
  if (process.platform === 'win32') {
    const pf = process.env.ProgramFiles || process.env.ProgramW6432 || '';
    const pf86 = process.env['ProgramFiles(x86)'] || pf;
    const local = process.env.LOCALAPPDATA || '';
    add(path.join(pf, 'Google/Chrome/Application/chrome.exe'));
    add(path.join(pf86, 'Google/Chrome/Application/chrome.exe'));
    add(path.join(local, 'Google/Chrome/Application/chrome.exe'));
    add(path.join(pf86, 'Microsoft/Edge/Application/msedge.exe'));
    add(path.join(pf, 'Microsoft/Edge/Application/msedge.exe'));
    add(path.join(local, 'Microsoft/Edge/Application/msedge.exe'));
    add(path.join(pf, 'Chromium/Application/chrome.exe'));
  } else if (process.platform === 'darwin') {
    add('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome');
    add('/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge');
    add('/Applications/Chromium.app/Contents/MacOS/Chromium');
  } else {
    for (const name of ['google-chrome', 'google-chrome-stable', 'chromium', 'chromium-browser', 'microsoft-edge']) {
      for (const dir of (process.env.PATH || '').split(path.delimiter)) add(path.join(dir, name));
    }
  }
  for (const p of list) {
    try { if (fs.statSync(p).isFile()) return p; } catch { /* keep looking */ }
  }
  die('no local headless browser found.\n  tried: ' + list.join(', ') + '\n  pass --chrome <exe>.');
}

// --------------------------------------------------------------------------
// Rendering page
// --------------------------------------------------------------------------

const escapeHtml = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

function buildPage(cases, emPx) {
  const blocks = cases.map((c) => {
    const inner = c.error
      ? `<div class="err">${escapeHtml(c.error)}</div>`
      : c.html;
    return `<div class="case${c.error ? ' failed' : ''}" id="c${c.index}" data-row="${c.index}">${inner}</div>`;
  }).join('\n');
  return `<!doctype html>
<html><head><meta charset="utf-8">
<link rel="stylesheet" href="/katex/katex.min.css">
<style>
  html, body { margin: 0; padding: 0; background: #ffffff; color: #000000; }
  #cases { display: block; }
  .case { padding: 14px 18px; background: #ffffff; }
  .case .katex { font-size: ${emPx}px; }
  .case .katex-display { text-align: left; margin: 0; }
  .case .katex-display > .katex { text-align: left; }
  .case .err { font: 13px/1.4 Consolas, monospace; color: #a00000; white-space: pre-wrap; }
</style>
</head><body><div id="cases">
${blocks}
</div></body></html>`;
}

const MIME = {
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.woff2': 'font/woff2',
  '.woff': 'font/woff',
  '.ttf': 'font/ttf',
  '.html': 'text/html; charset=utf-8',
};

function startServer(katexDist, pageHtml) {
  const root = path.resolve(katexDist);
  const server = http.createServer((req, res) => {
    try {
      const url = new URL(req.url, 'http://127.0.0.1');
      if (url.pathname === '/' || url.pathname === '/page.html') {
        res.writeHead(200, { 'content-type': MIME['.html'], 'cache-control': 'no-store' });
        res.end(pageHtml);
        return;
      }
      if (url.pathname.startsWith('/katex/')) {
        const relPath = decodeURIComponent(url.pathname.slice('/katex/'.length));
        const file = path.resolve(root, relPath);
        if (!file.startsWith(root + path.sep) || !fs.existsSync(file) || !fs.statSync(file).isFile()) {
          res.writeHead(404); res.end('not found'); return;
        }
        res.writeHead(200, { 'content-type': MIME[path.extname(file)] || 'application/octet-stream' });
        fs.createReadStream(file).pipe(res);
        return;
      }
      res.writeHead(404); res.end('not found');
    } catch (e) {
      res.writeHead(500); res.end(String(e));
    }
  });
  return new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => resolve({ server, port: server.address().port }));
  });
}

// --------------------------------------------------------------------------
// Minimal DevTools protocol client
// --------------------------------------------------------------------------

class Cdp {
  constructor(ws) {
    this.ws = ws;
    this.nextId = 1;
    this.pending = new Map();
    this.events = [];
    this.waiters = [];
    ws.addEventListener('message', (ev) => {
      const msg = JSON.parse(ev.data);
      if (msg.id && this.pending.has(msg.id)) {
        const p = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        if (msg.error) p.reject(new Error(`${msg.error.message || JSON.stringify(msg.error)}`));
        else p.resolve(msg.result);
      } else if (msg.method) {
        this.events.push(msg);
        for (const w of [...this.waiters]) {
          if (w.method === msg.method) {
            this.waiters.splice(this.waiters.indexOf(w), 1);
            clearTimeout(w.timer);
            w.resolve(msg.params);
          }
        }
      }
    });
  }

  static async connect(wsUrl) {
    const ws = new WebSocket(wsUrl);
    await new Promise((resolve, reject) => {
      ws.addEventListener('open', resolve, { once: true });
      ws.addEventListener('error', () => reject(new Error('WebSocket connect failed: ' + wsUrl)), { once: true });
    });
    return new Cdp(ws);
  }

  send(method, params = {}) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  waitEvent(method, timeoutMs = 30000) {
    return new Promise((resolve, reject) => {
      const w = { method, resolve };
      w.timer = setTimeout(() => {
        this.waiters.splice(this.waiters.indexOf(w), 1);
        reject(new Error(`timeout waiting for ${method}`));
      }, timeoutMs);
      this.waiters.push(w);
    });
  }

  close() {
    try { this.ws.close(); } catch { /* ignore */ }
  }
}

async function pageTargetWs(browserWsUrl) {
  const port = new URL(browserWsUrl).port;
  const list = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  const page = list.find((t) => t.type === 'page');
  if (!page || !page.webSocketDebuggerUrl) throw new Error('no page target exposed by the browser');
  return page.webSocketDebuggerUrl;
}

async function withChrome(chromePath, fn) {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'sgline-layout-compare-'));
  const child = spawn(chromePath, [
    '--headless=new', '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1',
    '--no-first-run', '--no-default-browser-check', '--disable-extensions', '--mute-audio',
    '--disable-background-networking', '--disable-component-update', '--disable-sync',
    '--force-color-profile=srgb', '--disable-lcd-text',
    '--window-size=1600,1200', '--remote-debugging-port=0',
    `--user-data-dir=${profile}`, 'about:blank',
  ], { stdio: ['ignore', 'ignore', 'pipe'] });

  let stderr = '';
  let cdp = null;
  try {
    const browserWs = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Chrome did not expose DevTools within 30s\n' + stderr.slice(-1500))), 30000);
      child.stderr.on('data', (d) => {
        stderr += d.toString();
        const m = stderr.match(/DevTools listening on (ws:\/\/[^\s]+)/);
        if (m) { clearTimeout(timer); resolve(m[1]); }
      });
      child.on('exit', (code) => { clearTimeout(timer); reject(new Error(`Chrome exited early (code ${code})\n${stderr.slice(-1500)}`)); });
    });
    cdp = await Cdp.connect(await pageTargetWs(browserWs));
    return await fn(cdp);
  } finally {
    if (cdp) {
      try { await cdp.send('Browser.close'); } catch { /* ignore */ }
      cdp.close();
    }
    try { child.kill(); } catch { /* ignore */ }
    await new Promise((r) => setTimeout(r, 200));
    try { fs.rmSync(profile, { recursive: true, force: true, maxRetries: 6, retryDelay: 150 }); } catch { /* ignore */ }
  }
}

// --------------------------------------------------------------------------
// In-page measurement
// --------------------------------------------------------------------------

const MEASURE_JS = `(() => {
  const out = [];
  for (const el of document.querySelectorAll('.case')) {
    const row = Number(el.dataset.row);
    const katexEl = el.querySelector('.katex');
    if (!katexEl) { out.push({ row, missing: true }); continue; }
    const emPx = parseFloat(getComputedStyle(katexEl).fontSize);
    const bases = Array.from(el.querySelectorAll('.katex-html > .base'));
    let left = Infinity, right = -Infinity, top = Infinity, bottom = -Infinity;
    let ascent = 0, depth = 0, missingStrut = 0;
    const lines = [];
    let line = null;
    for (const node of Array.from(el.querySelectorAll('.katex-html > .base, .katex-html > .newline'))) {
      if (node.classList.contains('newline')) { line = null; continue; }
      const r = node.getBoundingClientRect();
      if (r.width > 0) { left = Math.min(left, r.left); right = Math.max(right, r.right); }
      top = Math.min(top, r.top);
      bottom = Math.max(bottom, r.bottom);
      if (!line) { line = { ascent: 0, depth: 0, width: 0 }; lines.push(line); }
      line.width = Math.max(line.width, r.width / emPx);
      const s = node.querySelector(':scope > .strut');
      if (!s) { missingStrut++; continue; }
      const cs = getComputedStyle(s);
      const h = parseFloat(cs.height) / emPx;
      const va = /px$/.test(cs.verticalAlign) ? parseFloat(cs.verticalAlign) / emPx : 0;
      if (Number.isFinite(h)) {
        line.ascent = Math.max(line.ascent, h + va);
        line.depth = Math.max(line.depth, -va);
        ascent = Math.max(ascent, h + va);
        depth = Math.max(depth, -va);
      }
    }
    const ok = Number.isFinite(left) && bases.length > 0;
    const stackHeightEm = lines.reduce((a, l) => a + l.ascent + l.depth, 0);
    const visualHeightEm = ok ? (bottom - top) / emPx : 0;
    out.push({
      row, emPx, bases: bases.length, missingStrut,
      widthEm: ok ? (right - left) / emPx : 0,
      ascentEm: ascent, depthEm: depth,
      lineBoxHeightEm: ascent + depth,
      // Single line: TeX layout box (max ascent + max depth of the strut boxes).
      // Several base boxes separated by .newline (top-level display line break): KaTeX stacks them
      // as CSS line boxes (line-height), so the rendered stack height is the union DOM box.
      heightEm: lines.length > 1 ? visualHeightEm : ascent + depth,
      lines: lines.length,
      stackHeightEm,
      visualHeightEm,
      maxLineWidthEm: lines.reduce((a, l) => Math.max(a, l.width), 0),
      box: ok ? { left: left + window.scrollX, top: top + window.scrollY, right: right + window.scrollX, bottom: bottom + window.scrollY } : null,
    });
  }
  return JSON.stringify(out);
})()`;

async function evaluate(cdp, expression, awaitPromise = false) {
  const res = await cdp.send('Runtime.evaluate', { expression, awaitPromise, returnByValue: true });
  if (res.exceptionDetails) {
    throw new Error('page script failed: ' + (res.exceptionDetails.exception?.description || res.exceptionDetails.text));
  }
  return res.result.value;
}

// --------------------------------------------------------------------------
// Main
// --------------------------------------------------------------------------

const opts = parseArgs(process.argv.slice(2));

if (opts.probe) {
  const katexInfo = findKatex(opts.katex);
  const chromePath = findChrome(opts.chrome);
  console.log(`katex      ${katexInfo.version}  ${rel(katexInfo.dir)}`);
  console.log(`browser    ${rel(chromePath)}`);
  console.log(`formulas   ${rel(opts.formulas)}  ${fs.existsSync(opts.formulas) ? 'present' : 'MISSING'}`);
  console.log(`geometry   ${opts.geometryOff ? '(skipped)' : rel(opts.geometry) + '  ' + (fs.existsSync(opts.geometry) ? 'present' : 'absent')}`);
  process.exit(0);
}

const formulas = readFormulas(opts.formulas);
if (!formulas.length) die(`no formula rows found in ${opts.formulas}`);

// A short geometry file must not silently shrink the requested corpus.
let geometry = [];
let geometryFileExists = false;
if (!opts.geometryOff && fs.existsSync(opts.geometry)) {
  geometry = readGeometry(opts.geometry);
  geometryFileExists = true;
}

const selected = opts.limit > 0 ? formulas.slice(0, opts.limit) : formulas;
if (!opts.geometryOff && !geometryFileExists) die('Missing SGline geometry. Run the JVM tests or pass --geometry none.');
if (geometryFileExists && (geometry.length < selected.length || geometry.length > formulas.length)) {
  die(`Geometry row count ${geometry.length} does not match requested corpus (${selected.length} of ${formulas.length}).`);
}

const katexInfo = findKatex(opts.katex);
const chromePath = findChrome(opts.chrome);
const katex = (await import(pathToFileURL(path.join(katexInfo.dist, 'katex.mjs')).href)).default;

const RENDER_OPTS = {
  displayMode: true, output: 'html', throwOnError: true, strict: 'ignore',
  // The reference must lay out the marked content, not KaTeX's unsupported-command label.
  trust: (context) => context.command === '\\htmlId' && /^[A-Za-z_][A-Za-z0-9_-]{0,254}$/.test(context.id),
};

const cases = selected.map((row) => {
  const c = { index: row.index, line: row.line, latex: row.latex, html: '', error: null, tree: null };
  try {
    c.html = katex.renderToString(row.latex, RENDER_OPTS);
    try {
      const tree = katex.__renderToDomTree(row.latex, RENDER_OPTS);
      if (tree && Number.isFinite(tree.height) && Number.isFinite(tree.depth)) {
        c.tree = { height: tree.height, depth: tree.depth };
      }
    } catch { /* self-check only */ }
  } catch (e) {
    c.error = String((e && e.message) || e);
  }
  return c;
});

const pageHtml = buildPage(cases, opts.em);
const { server, port } = await startServer(katexInfo.dist, pageHtml);

fs.mkdirSync(opts.out, { recursive: true });
const previewDir = path.join(opts.out, 'preview');
if (opts.preview) fs.mkdirSync(previewDir, { recursive: true });

let browserVersion = '?';
let measured = [];
let shotFiles = [];
let sheetFile = null;

try {
  await withChrome(chromePath, async (cdp) => {
    try {
      const v = await cdp.send('Browser.getVersion');
      browserVersion = v.product || browserVersion;
    } catch { /* optional */ }

    await cdp.send('Page.enable');
    await cdp.send('Runtime.enable');
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1600, height: 1200, deviceScaleFactor: 1, mobile: false });

    const loaded = cdp.waitEvent('Page.loadEventFired');
    await cdp.send('Page.navigate', { url: `http://127.0.0.1:${port}/page.html` });
    await loaded;

    const fontStatus = await evaluate(cdp, `(async () => {
      const families = ['KaTeX_Main', 'KaTeX_Math', 'KaTeX_AMS', 'KaTeX_Caligraphic', 'KaTeX_Fraktur',
        'KaTeX_SansSerif', 'KaTeX_Script', 'KaTeX_Typewriter', 'KaTeX_Size1', 'KaTeX_Size2', 'KaTeX_Size3', 'KaTeX_Size4'];
      await Promise.all(families.map((f) => document.fonts.load('1em "' + f + '"').catch(() => null)));
      await document.fonts.ready;
      return document.fonts.status;
    })()`, true);
    if (fontStatus !== 'loaded') throw new Error(`KaTeX fonts did not finish loading (document.fonts.status=${fontStatus})`);

    measured = JSON.parse(await evaluate(cdp, MEASURE_JS));

    if (opts.preview) {
      const pad = 10;
      const byRow = new Map(measured.map((m) => [m.row, m]));
      for (const c of cases) {
        if (c.error) continue;
        const m = byRow.get(c.index);
        if (!m || !m.box) continue;
        const x = Math.max(0, m.box.left - pad);
        const y = Math.max(0, m.box.top - pad);
        const w = Math.max(1, m.box.right - m.box.left + pad * 2);
        const h = Math.max(1, m.box.bottom - m.box.top + pad * 2);
        const shot = await cdp.send('Page.captureScreenshot', {
          format: 'png', captureBeyondViewport: true,
          clip: { x, y, width: w, height: h, scale: 1 },
        });
        const name = String(c.index).padStart(3, '0') + '.png';
        fs.writeFileSync(path.join(previewDir, name), Buffer.from(shot.data, 'base64'));
        shotFiles.push({ row: c.index, file: 'preview/' + name });
      }
      const dims = JSON.parse(await evaluate(cdp, 'JSON.stringify({ w: document.documentElement.scrollWidth, h: document.documentElement.scrollHeight })'));
      const scale = Math.min(1, 15000 / Math.max(1, dims.h));
      const sheet = await cdp.send('Page.captureScreenshot', {
        format: 'png', captureBeyondViewport: true,
        clip: { x: 0, y: 0, width: dims.w, height: dims.h, scale },
      });
      sheetFile = 'sheet.png';
      fs.writeFileSync(path.join(opts.out, sheetFile), Buffer.from(sheet.data, 'base64'));
    }
  });
} finally {
  server.close();
}

// --------------------------------------------------------------------------
// Assemble per-row results
// --------------------------------------------------------------------------

const measuredByRow = new Map(measured.map((m) => [m.row, m]));
const geometryOff = opts.geometryOff;
const comparisonActive = !geometryOff && geometryFileExists;
let geometryNote = '';
if (!geometryOff) {
  if (geometryFileExists) {
    if (geometry.length > cases.length) geometryNote = `geometry has ${geometry.length} rows, only ${cases.length} referenced`;
    else if (geometry.length < cases.length) geometryNote = `geometry covers rows 1..${geometry.length}; rows ${geometry.length + 1}..${cases.length} have no SGline geometry`;
  } else {
    geometryNote = `geometry TSV not found (${rel(opts.geometry)}); comparison skipped`;
  }
} else {
  geometry = [];
}

const rows = cases.map((c, i) => {
  const m = measuredByRow.get(c.index);
  const g = i < geometry.length ? geometry[i] : null;
  const rec = {
    row: c.index,
    line: c.line,
    latex: c.latex,
    katexOk: !c.error && !!m && !m.missing,
    katexError: c.error,
    widthEm: m && !m.missing ? m.widthEm : null,
    heightEm: m && !m.missing ? m.heightEm : null,
    ascentEm: m && !m.missing ? m.ascentEm : null,
    depthEm: m && !m.missing ? m.depthEm : null,
    lineBoxHeightEm: m && !m.missing ? m.lineBoxHeightEm : null,
    stackHeightEm: m && !m.missing ? m.stackHeightEm : null,
    visualHeightEm: m && !m.missing ? m.visualHeightEm : null,
    lines: m && !m.missing ? m.lines : null,
    bases: m && !m.missing ? m.bases : null,
    missingStrut: m && !m.missing ? m.missingStrut : null,
    treeAscent: c.tree ? c.tree.height : null,
    treeDepth: c.tree ? c.tree.depth : null,
    sgline: g,
    status: '',
    dw: null, dh: null,
  };

  if (!rec.katexOk) {
    rec.status = 'katex-unsupported';
  } else if (!comparisonActive) {
    rec.status = 'measured';
  } else if (!g) {
    rec.status = 'sgline-absent';
  } else if (g.widthEm === null || g.heightEm === null) {
    rec.status = 'sgline-invalid';
  } else {
    rec.dw = g.widthEm - rec.widthEm;
    rec.dh = g.heightEm - rec.heightEm;
    rec.status = Math.abs(rec.dw) <= opts.tol && Math.abs(rec.dh) <= opts.tol ? 'ok' : 'deviation';
  }
  return rec;
});

const domTreeDeltas = rows.filter((r) => r.katexOk && r.treeAscent !== null)
  .map((r) => Math.abs(r.lineBoxHeightEm - (r.treeAscent + r.treeDepth)));
const maxDomTreeDelta = domTreeDeltas.length ? Math.max(...domTreeDeltas) : null;

const counts = {};
for (const r of rows) counts[r.status] = (counts[r.status] || 0) + 1;
const compared = rows.filter((r) => r.status === 'ok' || r.status === 'deviation');
const maxAbsDw = compared.length ? Math.max(...compared.map((r) => Math.abs(r.dw))) : null;
const maxAbsDh = compared.length ? Math.max(...compared.map((r) => Math.abs(r.dh))) : null;

// --------------------------------------------------------------------------
// Outputs
// --------------------------------------------------------------------------

const f4 = (v) => (v === null || v === undefined || !Number.isFinite(v) ? 'NA' : v.toFixed(4));
const f6 = (v) => (v === null || v === undefined || !Number.isFinite(v) ? '' : v.toFixed(6));

fs.writeFileSync(path.join(opts.out, 'katex_geometry.tsv'),
  rows.map((r) => (r.katexOk ? `${f4(r.widthEm)}\t${f4(r.heightEm)}` : 'NA\tNA')).join('\n') + '\n');

fs.writeFileSync(path.join(opts.out, 'katex_detail.tsv'), [
  'row\tline\tstatus\twidthEm\theightEm\tascentEm\tdepthEm\tlines\tlineBoxHeightEm\tstackHeightEm\tvisualHeightEm\tbases\tmissingStrut\ttreeAscent\ttreeDepth\tlatex',
  ...rows.map((r) => [
    r.row, r.line, r.status, f6(r.widthEm), f6(r.heightEm), f6(r.ascentEm), f6(r.depthEm),
    r.lines ?? '', f6(r.lineBoxHeightEm), f6(r.stackHeightEm), f6(r.visualHeightEm),
    r.bases ?? '', r.missingStrut ?? '', r.treeAscent ?? '', r.treeDepth ?? '',
    r.latex.replace(/\t/g, ' '),
  ].join('\t')),
].join('\n') + '\n');

fs.writeFileSync(path.join(opts.out, 'compare.tsv'), [
  'row\tstatus\tkatexWidthEm\tkatexHeightEm\tsglineWidthEm\tsglineHeightEm\tdWidthEm\tdHeightEm\tlatex',
  ...rows.map((r) => [
    r.row, r.status, f6(r.widthEm), f6(r.heightEm),
    r.sgline && r.sgline.widthEm !== null ? f6(r.sgline.widthEm) : '',
    r.sgline && r.sgline.heightEm !== null ? f6(r.sgline.heightEm) : '',
    f6(r.dw), f6(r.dh), r.latex.replace(/\t/g, ' '),
  ].join('\t')),
].join('\n') + '\n');

const summary = {
  generatedBy: 'tools/layout_compare/run.mjs',
  command: ['node', 'tools/layout_compare/run.mjs', ...process.argv.slice(2)].join(' '),
  formulas: rel(opts.formulas),
  formulaRows: formulas.length,
  selectedRows: selected.length,
  limit: opts.limit || null,
  geometry: geometryOff ? null : rel(opts.geometry),
  geometryRows: geometry.length,
  geometryNote: geometryNote || null,
  katex: { version: katexInfo.version, dir: rel(katexInfo.dir), emPx: opts.em },
  browser: { product: browserVersion, exe: rel(chromePath) },
  toleranceEm: opts.tol,
  counts,
  compared: compared.length,
  maxAbsDeltaWidthEm: maxAbsDw,
  maxAbsDeltaHeightEm: maxAbsDh,
  domVsTreeMaxDeltaEm: maxDomTreeDelta,
  rows: rows.map((r) => ({
    row: r.row, latex: r.latex, status: r.status,
    katex: r.katexOk ? {
      widthEm: r.widthEm, heightEm: r.heightEm, ascentEm: r.ascentEm, depthEm: r.depthEm,
      lines: r.lines, lineBoxHeightEm: r.lineBoxHeightEm, stackHeightEm: r.stackHeightEm,
      visualHeightEm: r.visualHeightEm, bases: r.bases,
    } : null,
    katexError: r.katexError || undefined,
    sgline: r.sgline && r.sgline.widthEm !== null ? { widthEm: r.sgline.widthEm, heightEm: r.sgline.heightEm } : null,
    dWidthEm: r.dw, dHeightEm: r.dh,
  })),
};
fs.writeFileSync(path.join(opts.out, 'summary.json'), JSON.stringify(summary, null, 2) + '\n');

// index.html preview gallery
if (opts.preview) {
  const shotByRow = new Map(shotFiles.map((s) => [s.row, s.file]));
  const items = rows.map((r) => {
    const img = shotByRow.get(r.row);
    const cells = [
      `<td>${r.row}</td>`,
      `<td><code>${escapeHtml(r.latex)}</code></td>`,
      `<td>${r.katexOk ? f4(r.widthEm) : 'NA'}</td>`,
      `<td>${r.katexOk ? f4(r.heightEm) : 'NA'}</td>`,
      `<td>${r.status}</td>`,
      `<td>${img ? `<img src="${img}" alt="row ${r.row}">` : escapeHtml(r.katexError || '')}</td>`,
    ];
    return `<tr>${cells.join('')}</tr>`;
  }).join('\n');
  fs.writeFileSync(path.join(opts.out, 'index.html'), `<!doctype html>
<html><head><meta charset="utf-8"><title>KaTeX preview</title>
<style>body{font:13px/1.5 system-ui,sans-serif;margin:16px}table{border-collapse:collapse}td,th{border:1px solid #ccc;padding:4px 8px;vertical-align:middle}code{white-space:pre-wrap}img{display:block;max-width:900px}</style>
</head><body>
<h1>KaTeX preview — ${escapeHtml(katexInfo.version)}</h1>
<p>${rows.length} rows · tolerance ${opts.tol} em · geometry: ${escapeHtml(geometryOff ? 'skipped' : rel(opts.geometry))}</p>
<table><thead><tr><th>row</th><th>latex</th><th>widthEm</th><th>heightEm</th><th>status</th><th>KaTeX render</th></tr></thead>
<tbody>
${items}
</tbody></table></body></html>
`);
}

// report.md
const mdRow = (r) => `| ${r.row} | \`${r.latex.replace(/\|/g, '\\|')}\` | ${f4(r.widthEm)} | ${f4(r.heightEm)} | ${r.lines ?? ''} | ${f4(r.sgline && r.sgline.widthEm)} | ${f4(r.sgline && r.sgline.heightEm)} | ${f4(r.dw)} | ${f4(r.dh)} | ${r.status} |`;
const mdHead = ['| row | latex | katex w | katex h | lines | sgline w | sgline h | Δw | Δh | status |', '|---:|---|---:|---:|---:|---:|---:|---:|---:|---|'];
const deviations = rows.filter((r) => r.status === 'deviation');
const unsupported = rows.filter((r) => r.status === 'katex-unsupported');
const sglineIssues = rows.filter((r) => r.status === 'sgline-absent' || r.status === 'sgline-invalid');
const report = [
  '# KaTeX vs SGline geometry',
  '',
  `- formulas: \`${rel(opts.formulas)}\` (${formulas.length} rows, ${selected.length} selected${opts.limit ? `, limit ${opts.limit}` : ''})`,
  `- SGline geometry: ${geometryOff ? 'skipped' : (comparisonActive ? `\`${rel(opts.geometry)}\` (${geometry.length} rows)` : 'not found — comparison skipped')}${geometryNote && comparisonActive ? ` — ${geometryNote}` : ''}`,
  `- KaTeX ${katexInfo.version} (\`${rel(katexInfo.dir)}\`), display mode, 1em = ${opts.em}px`,
  `- browser: ${browserVersion} (\`${rel(chromePath)}\`)`,
  `- tolerance: ${opts.tol} em (|Δwidth| and |Δheight|)`,
  '',
  '## Summary',
  '',
  `- selected rows: ${rows.length}`,
  `- KaTeX rendered: ${rows.filter((r) => r.katexOk).length}, KaTeX unsupported: ${unsupported.length}`,
  `- compared with SGline: ${compared.length} → ok ${counts.ok || 0}, deviation ${counts.deviation || 0}${comparisonActive ? '' : ' (comparison skipped)'}`,
  `- sgline-absent: ${counts['sgline-absent'] || 0}, sgline-invalid: ${counts['sgline-invalid'] || 0}`,
  `- max |Δwidth|: ${f4(maxAbsDw)} em, max |Δheight|: ${f4(maxAbsDh)} em`,
  `- harness self-check (DOM strut box vs KaTeX __renderToDomTree height+depth): max |Δ| = ${f4(maxDomTreeDelta)} em over ${domTreeDeltas.length} rows`,
  `- geometry rows covered: ${Math.min(geometry.length, rows.length)} / ${rows.length}${geometryNote ? ` (${geometryNote})` : ''}`,
  '',
  '## Deviations (|Δ| > tolerance)',
  '',
  ...(deviations.length ? [...mdHead, ...deviations.map(mdRow)] : ['none']),
  '',
  '## KaTeX unsupported rows (kept)',
  '',
  ...(unsupported.length ? unsupported.map((r) => `- row ${r.row} \`${r.latex}\` — ${r.katexError}`) : ['none']),
  '',
  '## SGline geometry absent/invalid rows (kept)',
  '',
  ...(sglineIssues.length ? sglineIssues.map((r) => `- row ${r.row} \`${r.latex}\` — ${r.status}${r.status === 'sgline-absent' ? ' (no geometry row for this index)' : ' (geometry row is not two numbers)'}`) : ['none']),
  '',
  '## All rows',
  '',
  ...mdHead,
  ...rows.map(mdRow),
  '',
  '## Method',
  '',
  '- KaTeX is rendered in headless Chrome (display mode, `output: "html"`, 1em = the `.katex` computed font size); the DOM is measured after `document.fonts.ready` and an explicit font preload.',
  '- widthEm: union of the `.katex-html > .base` bounding boxes divided by the em size (advance width of the whole formula).',
  '- heightEm: `max ascent + max depth` read from each `.base > .strut` computed `height` and `vertical-align` (strut height = ascent + depth, vertical-align = -depth). For a top-level display `\\\\` (`.newline` separators, several `.base` boxes) KaTeX stacks the lines as CSS line boxes, so the union DOM box height is used instead; `stackHeightEm` (sum of the strut boxes, no inter-line glue) is kept in `katex_detail.tsv` for diagnosis.',
  '- This is the TeX-metric layout box, comparable to SGline `Formula.width/height` divided by its `size`.',
  '- `visualHeightEm` / `lineBoxHeightEm` in `katex_detail.tsv` are DOM box heights (line-height 1.2 included) kept for diagnosis only; they are not the comparison value.',
  '- Preview PNGs are the standard KaTeX rendering; they are evidence images, not a pixel-diff.',
  '',
].join('\n');
fs.writeFileSync(path.join(opts.out, 'report.md'), report);

// --------------------------------------------------------------------------
// Console summary
// --------------------------------------------------------------------------
console.log(`[layout_compare] formulas: ${rel(opts.formulas)} — ${formulas.length} rows, ${selected.length} selected`);
console.log(`[layout_compare] katex: ${katexInfo.version} @ ${rel(katexInfo.dir)} (1em = ${opts.em}px)`);
console.log(`[layout_compare] browser: ${browserVersion} @ ${rel(chromePath)}`);
console.log(`[layout_compare] geometry: ${geometryOff ? 'skipped' : (geometry.length ? `${rel(opts.geometry)} (${geometry.length} rows)` : geometryNote)}`);
console.log(`[layout_compare] katex rendered ${rows.filter((r) => r.katexOk).length}/${rows.length}, unsupported ${unsupported.length}`);
if (compared.length) {
  console.log(`[layout_compare] compared ${compared.length}: ok ${counts.ok || 0}, deviation ${counts.deviation || 0} (tol ${opts.tol} em)`);
  console.log(`[layout_compare] max |Δw| ${f4(maxAbsDw)} em, max |Δh| ${f4(maxAbsDh)} em`);
}
if (maxDomTreeDelta !== null) console.log(`[layout_compare] self-check DOM vs KaTeX tree: max |Δheight| ${f4(maxDomTreeDelta)} em`);
console.log(`[layout_compare] out: ${rel(opts.out)} (katex_geometry.tsv, compare.tsv, katex_detail.tsv, report.md, summary.json${opts.preview ? ', preview/, sheet.png, index.html' : ''})`);
