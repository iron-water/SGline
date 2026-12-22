'use strict';

// 桌面外挂复用同一份 Starry 核心（ai/src/main/assets/starry/starry.js）：
// 读各装置只追加日志 -> rebuild 算知识图 -> 主题回写 Markdown；以及 ways / remember 查询。

const fs = require('node:fs');
const path = require('node:path');
const proto = require('./protocol');
const { GENERATED_MARK } = require('./store');

const KIND_LABEL = {
  proposition: '命題',
  concept: '概念',
  method: '方法',
  question: '問題',
  chapter: '章節',
};
const TOPIC_KINDS = ['proposition', 'concept', 'method', 'question'];
const LEVEL_NAMES = ['沒碰過', '讀過', '問過', '自己寫出來過', '獨立做對過'];
const BY_LABEL = { article: '原文', me: '使用者', ai: 'AI 說的（不算事實）' };

function loadStarry(source) {
  const module = { exports: {} };
  const sandboxGlobal = {};
  const fn = new Function('module', 'exports', 'globalThis', String(source == null ? '' : source));
  fn(module, module.exports, sandboxGlobal);
  const api =
    module.exports && typeof module.exports.rebuild === 'function' ? module.exports : sandboxGlobal.Starry;
  if (!api || typeof api.rebuild !== 'function') throw new Error('starry source did not export Starry');
  return api;
}

function parseJsonl(text) {
  const out = [];
  let skipped = 0;
  for (const line of String(text || '').split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed) continue;
    try {
      out.push(JSON.parse(trimmed));
    } catch (_) {
      skipped++; // 只追加日志的残尾行：跳过，不影响前面完整行。
    }
  }
  return { rows: out, skipped };
}

// 读 <vault>/SGline/starry/ 下全部 raw-*.jsonl 与 ops-*.jsonl（各装置各写各的，合并=全部行）。
function loadLogs(store) {
  const raw = [];
  const ops = [];
  const files = {};
  for (const name of store.listStarry()) {
    let text = '';
    try {
      text = fs.readFileSync(store.starryFile(name), 'utf8');
    } catch (_) {
      continue;
    }
    const parsed = parseJsonl(text);
    files[name] = { rows: parsed.rows.length, skipped: parsed.skipped };
    if (name.startsWith('raw-')) raw.push(...parsed.rows);
    else if (name.startsWith('ops-')) ops.push(...parsed.rows);
  }
  return { raw, ops, files };
}

function rebuild(starry, options = {}) {
  const raw = Array.isArray(options.raw) ? options.raw : [];
  const ops = Array.isArray(options.ops) ? options.ops : [];
  const opts = { raw };
  if (Number.isFinite(options.now)) opts.now = options.now;
  if (Number.isFinite(options.staleMs)) opts.staleMs = options.staleMs;
  return starry.rebuild(ops, opts);
}

function rawIndex(raw) {
  const index = {};
  for (const record of Array.isArray(raw) ? raw : []) {
    if (record && typeof record.id === 'string') index[record.id] = record;
  }
  return index;
}

function stripMd(file) {
  return String(file || '').replace(/\\/g, '/').replace(/\.md$/i, '');
}

function yamlString(value) {
  return JSON.stringify(String(value == null ? '' : value));
}

function condState(cond) {
  const level = LEVEL_NAMES[cond.level] || LEVEL_NAMES[0];
  return level + (cond.wrong ? '，做錯過還沒做對' : '');
}

function kindSummary(node) {
  if (node.kind === 'proposition') {
    const conds = (node.conds || [])
      .map((c) => c.text + '（' + condState(c) + '）')
      .join('、');
    return '命題：' + (conds || '（無條件）') + ' ⊢ ' + (node.concl || '');
  }
  if (node.kind === 'concept') return '概念：' + (node.def || node.name);
  if (node.kind === 'method') return '方法：' + (node.when || '') + ' → ' + (node.how || '');
  if (node.kind === 'question') {
    let text = '問題：' + (node.ask || node.name);
    if (node.plain) text += '（' + node.plain + '）';
    if (node.stuck) text += ' · 卡在：' + node.stuck;
    return text;
  }
  return '';
}

function noteLink(noteFolders, id, title) {
  const info = noteFolders && noteFolders[id];
  if (!info) return null;
  return '[[' + ['SGline', 'notes', info.dirName, 'note'].join('/') + '|' + (info.title || title || id) + ']]';
}

function sourceRef(raw, spotId, noteFolders) {
  const parts = [];
  if (raw) {
    const link = raw.note ? noteLink(noteFolders, raw.note, raw.title) : null;
    if (link) {
      parts.push(link + (proto.isPageNumber(raw.page) ? ' · 第 ' + raw.page + ' 頁' : ''));
    } else if (raw.file) {
      parts.push('[[' + stripMd(raw.file) + ']]');
    }
  }
  if (spotId) parts.push('原始紀錄 `' + spotId + '`');
  return parts.join(' · ');
}

function topicRefs(node, ctx) {
  const lines = [];
  const seen = new Set();
  const add = (line) => {
    if (!line || seen.has(line)) return;
    seen.add(line);
    lines.push(line);
  };
  for (const spot of node.spots || []) {
    const raw = ctx.rawIndex[spot.raw];
    add(sourceRef(raw, spot.raw, ctx.noteFolders));
  }
  for (const id of node.src || []) {
    const raw = ctx.rawIndex[id];
    if (raw && raw.file) add('[[' + stripMd(raw.file) + ']]');
    else if (raw && raw.note) add(noteLink(ctx.noteFolders, raw.note, raw.title));
  }
  for (const claim of node.claims || []) {
    for (const id of claim.src || []) {
      const raw = ctx.rawIndex[id];
      if (raw && raw.file) add('[[' + stripMd(raw.file) + ']]');
      else if (raw && raw.note) add(noteLink(ctx.noteFolders, raw.note, raw.title));
    }
  }
  return lines.slice(0, 16);
}

function buildTopicMarkdown(node, ctx) {
  const out = [];
  out.push('---');
  out.push(GENERATED_MARK);
  out.push('topic: ' + node.id);
  out.push('kind: ' + node.kind);
  out.push('aliases: [' + yamlString(node.name) + ']');
  out.push('---');
  out.push('# ' + node.name);
  out.push('');
  const summary = kindSummary(node);
  if (summary) {
    out.push('> ' + summary);
    out.push('');
  }
  if (node.kind === 'proposition' && Array.isArray(node.conds) && node.conds.length) {
    out.push('## 條件');
    out.push('');
    for (const cond of node.conds) {
      out.push('- ' + cond.text + (cond.of ? '（`' + cond.of + '`）' : '') + ' · ' + condState(cond));
    }
    out.push('');
  }
  out.push('## 掌握');
  out.push('');
  out.push(
    '- ' +
      (LEVEL_NAMES[node.level] || LEVEL_NAMES[0]) +
      (node.wrong ? '；做錯過還沒做對' : '') +
      (node.stale ? '；很久沒碰' : '')
  );
  out.push('');
  const liveClaims = (node.claims || []).filter((c) => c.status !== 'void' && !c.replacedBy);
  if (liveClaims.length) {
    out.push('## 說法');
    out.push('');
    for (const claim of liveClaims) {
      const src = (claim.src || []).join('、');
      out.push('- ' + claim.text + '（' + (BY_LABEL[claim.by] || claim.by) + (src ? '，出處 ' + src : '') + '）');
    }
    out.push('');
  }
  const refs = topicRefs(node, ctx);
  if (refs.length) {
    out.push('## 出處');
    out.push('');
    for (const line of refs) out.push('- ' + line);
    out.push('');
  }
  return out.join('\n');
}

// 主题回写：每个命题/概念/方法/问题一份 Markdown；内容没变不写，用户手写的同名文件不覆盖。
function writeTopics(store, state, options = {}) {
  const noteFolders = {};
  for (const note of store.listNotes()) {
    noteFolders[note.id] = { dirName: note.dirName, title: note.title || note.id };
  }
  const ctx = { rawIndex: rawIndex(options.raw), noteFolders };
  const nodes = Object.values((state && state.graph) || {})
    .filter((n) => n && TOPIC_KINDS.includes(n.kind))
    .sort((a, b) => (a.kind + '\u0000' + a.name + '\u0000' + a.id).localeCompare(b.kind + '\u0000' + b.name + '\u0000' + b.id));
  const result = { written: [], unchanged: [], skipped: [], conflict: [] };
  for (const node of nodes) {
    const content = buildTopicMarkdown(node, ctx);
    const base = proto.topicFileName(node.name, node.id);
    let out = store.writeTopic(base, node.id, content);
    if (out.status === 'conflict') {
      out = store.writeTopic(base + ' ' + node.id, node.id, content);
    }
    const entry = { id: node.id, name: node.name, file: path.basename(out.file) };
    if (out.status === 'written') result.written.push(entry);
    else if (out.status === 'unchanged') result.unchanged.push(entry);
    else if (out.status === 'skipped') result.skipped.push(entry);
    else result.conflict.push(entry);
  }
  return result;
}

// 面板写自己的原始记录（文章划过的段落、提问）：追加到 raw-pc.jsonl，只增不改。
function appendRaw(store, device, record) {
  const name = 'raw-' + device + '.jsonl';
  if (!proto.isStarryName(name)) throw new Error('invalid device');
  const file = store.starryFile(name);
  fs.mkdirSync(store.starryDir, { recursive: true });
  fs.appendFileSync(file, JSON.stringify(record) + '\n');
  return record;
}

module.exports = {
  KIND_LABEL,
  LEVEL_NAMES,
  BY_LABEL,
  loadStarry,
  parseJsonl,
  loadLogs,
  rebuild,
  rawIndex,
  buildTopicMarkdown,
  writeTopics,
  appendRaw,
};
