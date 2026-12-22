'use strict';

// 文章指纹：划选/提问过的段落记下原文、文件与指纹，文章移动或改过仍找得到（PROTOCOL.md §9）。

const fs = require('node:fs');
const path = require('node:path');
const proto = require('./protocol');

const SKIP_DIRS = new Set(['SGline', 'node_modules', '.git', '.obsidian', '.trash']);
const MAX_SCAN_BYTES = 4 * 1024 * 1024;
const DEFAULT_THRESHOLD = 0.6;

function normalizeText(text) {
  return String(text == null ? '' : text)
    .normalize('NFKC')
    .replace(/\s+/g, ' ')
    .trim();
}

function fingerprint(text) {
  return proto.sha256Hex(Buffer.from(normalizeText(text), 'utf8'));
}

function bigrams(normalized) {
  const compact = normalized.replace(/ /g, '');
  const set = new Set();
  for (let i = 0; i + 1 < compact.length; i++) set.add(compact.slice(i, i + 2));
  return set;
}

function similarity(a, b) {
  const A = bigrams(normalizeText(a));
  const B = bigrams(normalizeText(b));
  if (!A.size || !B.size) return 0;
  let inter = 0;
  for (const gram of A) if (B.has(gram)) inter++;
  return inter / (A.size + B.size - inter);
}

function listMarkdown(vaultRoot) {
  const out = [];
  const walk = (dir, rel) => {
    let entries;
    try {
      entries = fs.readdirSync(dir, { withFileTypes: true });
    } catch (_) {
      return;
    }
    for (const entry of entries) {
      if (entry.isDirectory()) {
        if (entry.name.startsWith('.') || SKIP_DIRS.has(entry.name)) continue;
        walk(path.join(dir, entry.name), rel ? rel + '/' + entry.name : entry.name);
      } else if (entry.isFile() && entry.name.toLowerCase().endsWith('.md')) {
        out.push(rel ? rel + '/' + entry.name : entry.name);
      }
    }
  };
  walk(vaultRoot, '');
  return out.sort();
}

function paragraphs(text) {
  return String(text)
    .split(/\r?\n\s*\r?\n/)
    .map((p) => p.trim())
    .filter(Boolean);
}

function contextAround(text, excerpt, span = 32) {
  const norm = normalizeText(text);
  const target = normalizeText(excerpt);
  const at = target ? norm.indexOf(target) : -1;
  if (at < 0) return { before: '', after: '' };
  return {
    before: norm.slice(Math.max(0, at - span), at).trim(),
    after: norm.slice(at + target.length, at + target.length + span).trim(),
  };
}

// 生成一条指纹记录；text 为选中原文（未规范化），fileText 为所在文章全文（可选）。
function makeRecord(input) {
  const excerpt = String(input.excerpt == null ? '' : input.excerpt).trim();
  const record = {
    id: input.id || 'q-' + Date.now().toString(36) + '-' + Math.random().toString(16).slice(2, 6),
    path: typeof input.path === 'string' ? input.path.replace(/\\/g, '/') : '',
    title: typeof input.title === 'string' ? input.title : '',
    excerpt,
    fingerprint: fingerprint(excerpt),
    before: typeof input.before === 'string' ? input.before : '',
    after: typeof input.after === 'string' ? input.after : '',
    question: typeof input.question === 'string' ? input.question : '',
    at: Number.isFinite(input.at) ? input.at : Date.now(),
  };
  if (typeof input.fileText === 'string' && excerpt) {
    const around = contextAround(input.fileText, excerpt);
    if (!record.before) record.before = around.before;
    if (!record.after) record.after = around.after;
  }
  return record;
}

// 在 vault 的 .md 里定位记录：优先按指纹原文精确命中（文章移动/改名仍命中），
// 原文被改过则用二元组相似度找最相近段落（changed:true），否则 missing。
function locate(vaultRoot, record, options = {}) {
  const threshold = Number.isFinite(options.threshold) ? options.threshold : DEFAULT_THRESHOLD;
  const target = normalizeText(record && record.excerpt);
  const found = [];
  let best = null;
  if (!target) return { fingerprint: fingerprint(''), found, best: null, status: 'missing' };
  for (const rel of listMarkdown(vaultRoot)) {
    const file = path.join(vaultRoot, ...rel.split('/'));
    let text;
    try {
      if (fs.statSync(file).size > MAX_SCAN_BYTES) continue;
      text = fs.readFileSync(file, 'utf8');
    } catch (_) {
      continue;
    }
    const norm = normalizeText(text);
    const index = norm.indexOf(target);
    if (index >= 0) {
      found.push({ path: rel, exact: true, index });
      continue;
    }
    for (const para of paragraphs(text)) {
      const normPara = normalizeText(para);
      if (normPara.length < 8) continue;
      const score = similarity(target, normPara);
      if (!best || score > best.similarity) {
        best = { path: rel, exact: false, similarity: Number(score.toFixed(3)), changed: true };
      }
    }
  }
  if (found.length) {
    return { fingerprint: fingerprint(target), found, best: null, status: 'found' };
  }
  if (best && best.similarity >= threshold) {
    return { fingerprint: fingerprint(target), found: [], best, status: 'changed' };
  }
  return { fingerprint: fingerprint(target), found: [], best: null, status: 'missing' };
}

module.exports = {
  normalizeText,
  fingerprint,
  similarity,
  listMarkdown,
  paragraphs,
  contextAround,
  makeRecord,
  locate,
};
