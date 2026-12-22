'use strict';

/*
 * 本地 Starry 资料（用户明确指定的目录）→ 重算 / ways / remember，只读。
 *
 * 核心不复制：直接加载仓库里唯一一份 ai/src/main/assets/starry/starry.js
 * （可用 SGLINE_STARRY_JS 指向同一份核心的另一位置）。
 * 资料只从调用方给出的那一个目录读取，不扫描别处，也不写回任何文件。
 * 资料布局照 ai/src/main/assets/starry/PROTOCOL.md §10：
 *   raw-<device>.jsonl（原始记录，只增不改）
 *   ops-<device>.jsonl（操作记录，只追加）
 * 另外接受 raw.json / ops.json（数组或 {raw:[…]} / {events:[…]}）便于导出的样本。
 */
const fs = require('node:fs');
const path = require('node:path');
const { ToolError } = require('./errors');

const REPO_STARRY_JS = path.resolve(
  __dirname, '..', '..', '..', 'ai', 'src', 'main', 'assets', 'starry', 'starry.js'
);
const MAX_LIMIT = 500;
const DEFAULT_LIMIT = 100;
const MAX_PROBLEMS = 50;

let cached = null;

function corePath() {
  const env = process.env.SGLINE_STARRY_JS;
  return env && env.trim() ? path.resolve(env.trim()) : REPO_STARRY_JS;
}

function loadCore() {
  const file = corePath();
  if (cached && cached.file === file) return cached.core;
  let core;
  try {
    core = require(file);
  } catch (e) {
    throw new ToolError(
      'starry-core',
      '无法加载 Starry 核心：' + file + '（' + (e && e.code ? e.code : e.message) + '）',
      '确认仓库完整（ai/src/main/assets/starry/starry.js），或用环境变量 SGLINE_STARRY_JS 指向同一份核心'
    );
  }
  if (!core || typeof core.rebuild !== 'function' || typeof core.ways !== 'function') {
    throw new ToolError(
      'starry-core',
      'Starry 核心缺少 rebuild/ways：' + file,
      '确认加载的是 ai/src/main/assets/starry/starry.js'
    );
  }
  cached = { file, core };
  return core;
}

function readJsonFile(file) {
  let text;
  try {
    text = fs.readFileSync(file, 'utf8');
  } catch (e) {
    throw new ToolError(
      'starry-material',
      '读不到资料文件 ' + path.basename(file) + '（' + (e && e.code ? e.code : e.message) + '）',
      '确认文件存在且可读'
    );
  }
  try {
    return JSON.parse(text);
  } catch (e) {
    throw new ToolError(
      'starry-material',
      path.basename(file) + ' 不是合法 JSON：' + e.message,
      '修好资料文件后再试（只读，不会替你改）'
    );
  }
}

function readJsonlFile(file) {
  let text;
  try {
    text = fs.readFileSync(file, 'utf8');
  } catch (e) {
    throw new ToolError(
      'starry-material',
      '读不到资料文件 ' + path.basename(file) + '（' + (e && e.code ? e.code : e.message) + '）',
      '确认文件存在且可读'
    );
  }
  const out = [];
  const lines = text.split(/\r?\n/);
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim();
    if (!line) continue;
    try {
      out.push(JSON.parse(line));
    } catch (e) {
      throw new ToolError(
        'starry-material',
        path.basename(file) + ':' + (i + 1) + ' 不是合法 JSON（' + e.message + '）',
        'jsonl 每行必须是一条完整 JSON 记录'
      );
    }
  }
  return out;
}

function toRecords(value, kind, name) {
  if (Array.isArray(value)) return value;
  if (value && typeof value === 'object') {
    const keys = kind === 'raw' ? ['raw'] : ['events', 'ops'];
    for (const k of keys) {
      if (Array.isArray(value[k])) return value[k];
    }
  }
  throw new ToolError(
    'starry-material',
    name + ' 须是数组' + (kind === 'raw' ? '或 {raw:[…]}' : '或 {events:[…]}'),
    '按 ai/src/main/assets/starry/PROTOCOL.md 的格式提供原始记录 / 操作记录'
  );
}

function loadMaterial(dirInput) {
  if (typeof dirInput !== 'string' || !dirInput.trim()) {
    throw new ToolError(
      'starry-dir',
      '需要 dir：用户明确指定的本地 Starry 资料目录',
      '传入存放 raw-<device>.jsonl / ops-<device>.jsonl（或 raw.json / ops.json）的目录'
    );
  }
  const dir = path.resolve(dirInput.trim());
  let st;
  try {
    st = fs.statSync(dir);
  } catch {
    throw new ToolError(
      'starry-dir',
      '资料目录不存在：' + dirInput,
      '确认路径；只读用户明确指定的目录'
    );
  }
  if (!st.isDirectory()) {
    throw new ToolError('starry-dir', '不是目录：' + dirInput, '传入目录而不是单个文件');
  }

  let names;
  try {
    names = fs.readdirSync(dir).filter((n) => /\.(jsonl|json)$/i.test(n)).sort();
  } catch (e) {
    throw new ToolError(
      'starry-dir',
      '读不了目录 ' + dirInput + '（' + (e && e.code ? e.code : e.message) + '）',
      '确认目录可读'
    );
  }

  const rawFiles = names.filter((n) => /^raw-[^\\/]+\.jsonl$/i.test(n));
  const opsFiles = names.filter((n) => /^ops-[^\\/]+\.jsonl$/i.test(n));
  const raw = [];
  const ops = [];
  const files = [];

  for (const name of rawFiles) {
    raw.push(...readJsonlFile(path.join(dir, name)));
    files.push(name);
  }
  for (const name of opsFiles) {
    ops.push(...readJsonlFile(path.join(dir, name)));
    files.push(name);
  }
  if (names.includes('raw.json')) {
    raw.push(...toRecords(readJsonFile(path.join(dir, 'raw.json')), 'raw', 'raw.json'));
    files.push('raw.json');
  }
  if (names.includes('ops.json')) {
    ops.push(...toRecords(readJsonFile(path.join(dir, 'ops.json')), 'ops', 'ops.json'));
    files.push('ops.json');
  }
  if (!files.length) {
    throw new ToolError(
      'starry-material',
      '目录里没有 Starry 资料：' + dirInput,
      '按协议 §10 放 raw-<device>.jsonl 与 ops-<device>.jsonl（或 raw.json / ops.json）'
    );
  }
  files.sort();
  return { dir, files, raw, ops };
}

function rebuildState(material, now) {
  const core = loadCore();
  const opts = { raw: material.raw };
  if (typeof now === 'number' && Number.isFinite(now)) opts.now = now;
  let state;
  try {
    state = core.rebuild(material.ops, opts);
  } catch (e) {
    throw new ToolError(
      'starry-rebuild',
      'Starry 重建失败：' + (e && e.message ? e.message : String(e)),
      '检查资料记录是否完整；坏的 op 通常会被拒收进 problems 而不是让重建失败'
    );
  }
  if (!state || typeof state !== 'object' || !state.graph) {
    throw new ToolError('starry-rebuild', 'Starry 重建没有返回知识图', '确认核心版本与协议 v1 一致');
  }
  return { core, state };
}

function clampLimit(value) {
  if (typeof value !== 'number' || !Number.isFinite(value)) return DEFAULT_LIMIT;
  return Math.min(MAX_LIMIT, Math.max(1, Math.floor(value)));
}

function countClaims(state) {
  let live = 0;
  for (const id of Object.keys(state.graph)) {
    for (const c of state.graph[id].claims || []) {
      if (c.status === 'live') live++;
    }
  }
  return live;
}

function baseLimitations(material, now) {
  const out = [
    '只读：不修改资料目录，也不写任何记录',
    '知识只由 raw + ops 算出；>16 MB 的快照折叠未实现（见 Starry 协议 §11）',
  ];
  if (material.ops.length === 0) out.push('ops 为空：只有原始记录，知识图为空');
  if (typeof now !== 'number' || !Number.isFinite(now)) out.push('未传 now：stale（很久没碰）不计算');
  return out;
}

function rebuild(args) {
  const material = loadMaterial(args.dir);
  const { state } = rebuildState(material, args.now);
  const ids = Object.keys(state.graph).sort();
  const limit = clampLimit(args.limit);
  const rows = ids.slice(0, limit).map((id) => {
    const n = state.graph[id];
    return {
      id,
      kind: n.kind,
      name: n.name,
      level: n.level,
      levelName: n.levelName,
      wrong: !!n.wrong,
      stale: !!n.stale,
      claims: (n.claims || []).length,
      needs: (n.needs || []).length,
    };
  });
  let edges = 0;
  for (const id of ids) edges += (state.graph[id].needs || []).length;

  const limitations = baseLimitations(material, args.now);
  if (state.bad > 0) limitations.push('有 ' + state.bad + ' 条操作被拒（见 facts.problems），其余照算');

  return {
    ok: true,
    source: { dir: material.dir, files: material.files, raw: material.raw.length, ops: material.ops.length },
    facts: {
      version: state.version,
      counts: { nodes: ids.length, edges, claims: countClaims(state), bad: state.bad },
      problems: (state.problems || []).slice(0, MAX_PROBLEMS),
      problemsTotal: (state.problems || []).length,
      alias: state.alias,
      splits: state.splits,
      graph: rows,
      graphTotal: ids.length,
      truncated: ids.length > rows.length,
    },
    limitations,
  };
}

function normalizeKnown(known) {
  if (known === undefined || known === null) return [];
  const list = Array.isArray(known) ? known : [known];
  const out = [];
  for (const item of list) {
    if (typeof item !== 'string') continue;
    for (const part of item.split(/[,，、;；\n]+/)) {
      const s = part.trim();
      if (s) out.push(s);
    }
  }
  return out;
}

function ways(args) {
  if (typeof args.goal !== 'string' || !args.goal.trim()) {
    throw new ToolError(
      'starry-goal',
      '需要 goal：想得到的结论（文字、节点 id 或定理名）',
      '例如 goal:"可逐项积分"'
    );
  }
  const material = loadMaterial(args.dir);
  const { core, state } = rebuildState(material);
  const known = normalizeKnown(args.known);
  const opts = typeof args.limit === 'number' && Number.isFinite(args.limit) && args.limit > 0
    ? { limit: Math.floor(args.limit) }
    : undefined;
  let routes;
  try {
    routes = core.ways(state, args.goal.trim(), known, opts);
  } catch (e) {
    throw new ToolError('starry-ways', 'ways 查询失败：' + (e && e.message ? e.message : String(e)), '检查 goal 与资料里的命题结论文字');
  }
  const limitations = [
    '只读：不修改资料目录',
    'ways 只用命题节点的 conds → concl；规则来自资料里的命题，不代表内容正确',
  ];
  if (!routes.length) {
    limitations.push('没有可走的定理：确认资料里有该结论的命题，或 goal 与命题 concl 文字一致');
  }
  return {
    ok: true,
    source: { dir: material.dir, files: material.files, raw: material.raw.length, ops: material.ops.length },
    facts: { goal: args.goal.trim(), known, routes, total: routes.length },
    limitations,
  };
}

function remember(args) {
  if (typeof args.node !== 'string' || !args.node.trim()) {
    throw new ToolError(
      'starry-node',
      '需要 node：节点 id 或名称',
      '例如 node:"p-int" 或 node:"逐项积分定理"'
    );
  }
  const material = loadMaterial(args.dir);
  const { core, state } = rebuildState(material);
  const mem = core.remember(state, args.node.trim());
  if (!mem) {
    throw new ToolError(
      'starry-node-missing',
      '资料里没有这个节点：' + args.node,
      '先用 starry_rebuild 看 facts.graph 里的 id / name'
    );
  }
  return {
    ok: true,
    source: { dir: material.dir, files: material.files, raw: material.raw.length, ops: material.ops.length },
    facts: {
      id: mem.id,
      name: mem.name,
      kind: mem.kind,
      text: mem.text,
      claims: mem.claims,
      evidence: mem.evidence,
      needs: mem.needs,
    },
    limitations: [
      '只读：不修改资料目录',
      '只有 live 的说法与使用者证据（ev !== ai）；AI 说的不算事实',
    ],
  };
}

module.exports = {
  rebuild,
  ways,
  remember,
  // 供测试与排查
  loadMaterial,
  loadCore,
  normalizeKnown,
  REPO_STARRY_JS,
};
