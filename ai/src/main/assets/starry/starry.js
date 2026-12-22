/*
 * SGline Starry core v1 — 知识由操作纪录算出（纯 JS，无宿主依赖）。
 *
 * 执行环境：SGline 的 QuickJS、Obsidian 外挂、MCP 服务、Node（回归测试）。
 * 暴露：globalThis.Starry = { version, rebuild, check, ways, remember, resolve, fold, vocab, hints }
 * 协议与 F 接入方式见同目录 PROTOCOL.md。
 *
 * 三条原则（蓝图）：
 *   1. 命题要写全条件（proposition 必须有 conds + concl，缺了就整批退回）
 *   2. 关系要有理由（rel 必须是六种之一，带 why 与出处，不用笼统的「相关」）
 *   3. 整批检查后才写入（check() 全过才 append 到操作纪录）
 * 四層资料：
 *   原始纪录（只增加，不改）→ 操作纪录（只追加，每条能撤回）→ 知识（这里算出来）→ 看法（用到时才产生）
 */
(function (root, factory) {
  'use strict';
  var api = factory();
  if (typeof module === 'object' && module && module.exports) module.exports = api;
  if (root) root.Starry = api;
})(typeof globalThis !== 'undefined' ? globalThis : (typeof self !== 'undefined' ? self : this), function () {
  'use strict';

  var version = 1;

  var KINDS = ['concept', 'proposition', 'method', 'question', 'chapter'];
  var RELS = ['def', 'cond', 'proof', 'case', 'counter', 'equiv'];
  var SPEAKERS = ['article', 'ai', 'me'];
  var NATURES = ['def', 'example', 'asked', 'wrong', 'fix', 'right', 'wrote'];
  var NEED_RELS = ['def', 'cond', 'proof', 'equiv'];
  var LEVEL_NAMES = ['没碰过', '读过', '问过', '自己写出来过', '独立做对过'];
  var DAY = 24 * 3600 * 1000;
  var DEFAULT_STALE_MS = 14 * DAY;

  var HINTS = {
    'op-id': '每条操作必须带唯一 id',
    'op-do': '未知的 do（支持 node/claim/rel/rename/merge/apart/split/spot/undo）',
    'by': 'by 只能是 article / ai / me',
    'src-empty': '没有出处就不收：src 必须是非空数组',
    'src-unknown': '出处指向不存在的原始纪录',
    'src-back': '背面不送出也不沉淀：出处不能是背面纪录',
    'node-kind': 'kind 只能是 concept / proposition / method / question / chapter',
    'node-name': '节点必须有非空 name（或 node id）',
    'node-exists': '这个节点 id 已被占用或已被合并／拆开（首个生效的定义胜出）',
    'node-absent': '引用的节点不存在',
    'concept-def': '概念必须有定义 def',
    'prop-rule': '命题要写全条件：conds 必须是数组（可为空＝公理），concl 与每个 cond.text 不能为空',
    'cond-of': '条件 of 必须指向已存在的概念节点',
    'method-how': '方法必须有 when（什么情况用）和 how（怎么做）',
    'question-ask': '问题必须有 ask（真正想问的）',
    'chapter-course': '章节必须有 course 和数字 order',
    'claim-text': '说法不能为空',
    'claim-node': '说法必须挂在一个存在的节点上',
    'fixes-missing': '推翻（fixes）指向的说法不存在',
    'rel-kind': '关系必须是六种之一：def / cond / proof / case / counter / equiv，不用笼统的「相关」',
    'rel-same': '关系的两端不能是同一个节点',
    'rel-why': '关系要有理由：why 不能为空',
    'rename-name': '改名要给出非空 name',
    'rename-pinned': '使用者定的名称，AI 改不动',
    'merge-same': '不能把节点并进它自己（或节点不存在）',
    'merge-apart': '使用者说过这两个不是一回事（apart），AI 不能合并',
    'merge-pinned': '合并會盖掉使用者的命名，AI 不能做',
    'merge-kind': '不同种类的节点不能合并',
    'merge-rule': '同名但规则不同（条件或结论不同）的命题不能合并',
    'split-parts': '拆开要给出至少两个新节点',
    'split-used': '拆出的节点 id 不能已存在、重复或等于原 id',
    'spot-nature': '落点性质只能是 def / example / asked / wrong / fix / right / wrote',
    'spot-node': '落点必须挂在一个存在的节点上',
    'spot-raw': '落点必须引用一条存在的原始纪录',
    'spot-cond': '命题没有这个条件（编号或文字对不上）',
    'undo-target': '撤回必须指向一条存在的操作',
    'undo-cycle': '撤回互相指向成环，已按保留处理'
  };

  // ---------- 小工具 ----------

  function has(o, k) { return Object.prototype.hasOwnProperty.call(o, k); }
  function txt(v) { return typeof v === 'string' ? v : ''; }
  function isNum(v) { return typeof v === 'number' && isFinite(v); }
  function speaker(v) { return SPEAKERS.indexOf(v) >= 0 ? v : null; }

  // 文字比对用：去空白、去标点、转小写（不做词干/后缀裁剪，避免 Abel 引理与 Abel 定理被当成同一个）
  function foldText(v) {
    return txt(v).toLowerCase()
      .replace(/\s+/g, '')
      .replace(/[，,。.、；;：:！!？?（）()\[\]【】「」『』"'“”‘’]/g, '');
  }

  function uniq(a) {
    var seen = {}, out = [];
    for (var i = 0; i < a.length; i++) if (!has(seen, a[i])) { seen[a[i]] = 1; out.push(a[i]); }
    return out;
  }

  function srcList(v) {
    if (!Array.isArray(v)) return null;
    var out = [];
    for (var i = 0; i < v.length; i++) {
      if (typeof v[i] !== 'string' || !v[i]) return null;
      out.push(v[i]);
    }
    return out.length ? uniq(out) : null;
  }

  function rawIndex(raw) {
    if (!raw) return null;
    var idx = {};
    if (Array.isArray(raw)) {
      for (var i = 0; i < raw.length; i++) {
        var r = raw[i];
        if (r && txt(r.id)) idx[txt(r.id)] = r;
      }
    } else if (typeof raw === 'object') {
      for (var k in raw) if (has(raw, k)) idx[k] = raw[k] || {};
    }
    return idx;
  }

  function srcProblem(src, rawIdx) {
    if (!src) return 'src-empty';
    if (rawIdx) {
      for (var i = 0; i < src.length; i++) {
        var r = rawIdx[src[i]];
        if (!r) return 'src-unknown';
        if (r.side === 'back') return 'src-back';
      }
    }
    return null;
  }

  function cmpOp(a, b) {
    var ta = isNum(a.t) ? a.t : 0, tb = isNum(b.t) ? b.t : 0;
    if (ta !== tb) return ta < tb ? -1 : 1;
    var da = txt(a.d), db = txt(b.d);
    if (da !== db) return da < db ? -1 : 1;
    var ia = txt(a.id), ib = txt(b.id);
    return ia < ib ? -1 : ia > ib ? 1 : 0;
  }

  // 排序 (t, d, id) 后按 id 去重：与到达顺序无关，各台算出的结果都一样
  function prepare(events) {
    if (events && !Array.isArray(events) && Array.isArray(events.events)) events = events.events;
    var list = [];
    if (events) for (var i = 0; i < events.length; i++) {
      if (events[i] && typeof events[i] === 'object') list.push(events[i]);
    }
    list.sort(cmpOp);
    var out = [], seen = {};
    for (var j = 0; j < list.length; j++) {
      var id = txt(list[j].id);
      if (!id) { out.push(list[j]); continue; }
      if (has(seen, id)) continue;
      seen[id] = 1;
      out.push(list[j]);
    }
    return out;
  }

  // 撤回语义：live(id) = 没有任何「仍生效的撤回」指向它；撤回一条撤回，被撤的重新生效
  function liveliness(ordered, rejectOp) {
    var byId = {}, undoers = {};
    for (var i = 0; i < ordered.length; i++) {
      var id = txt(ordered[i].id);
      if (id) byId[id] = ordered[i];
    }
    for (var j = 0; j < ordered.length; j++) {
      var o = ordered[j];
      if (txt(o.do) !== 'undo') continue;
      var uid = txt(o.id);
      if (!uid) continue; // 主循环會报 op-id
      var tgt = txt(o.undo);
      if (!tgt || !has(byId, tgt)) { rejectOp(o, 'undo-target'); continue; }
      if (!has(undoers, tgt)) undoers[tgt] = [];
      undoers[tgt].push(uid);
    }
    var memo = {}, visiting = {};
    function live(id) {
      if (has(memo, id)) return memo[id];
      if (visiting[id]) { rejectOp(byId[id], 'undo-cycle'); memo[id] = true; return true; }
      visiting[id] = 1;
      var ok = true;
      var us = undoers[id] || [];
      for (var k = 0; k < us.length; k++) if (live(us[k])) { ok = false; break; }
      delete visiting[id];
      memo[id] = ok;
      return ok;
    }
    // 先把每条都算一遍：撤回互相指向成环时在这里被报出来
    for (var did in byId) if (has(byId, did)) live(did);
    return live;
  }

  // ---------- 节点规格 ----------

  function nodeSpec(o, rootOf, nodes, rawIdx, reject) {
    var kind = txt(o.kind);
    if (KINDS.indexOf(kind) < 0) { reject('node-kind'); return null; }
    var name = txt(o.name).trim();
    if (!name) { reject('node-name'); return null; }
    var by = speaker(o.by);
    if (!by) { reject('by'); return null; }
    var src = srcList(o.src);
    var problem = srcProblem(src, rawIdx);
    if (problem) { reject(problem); return null; }
    var spec = { kind: kind, name: name, by: by, names: [name], src: src };
    if (kind === 'concept') {
      var def = txt(o.def).trim();
      if (!def) { reject('concept-def'); return null; }
      spec.def = def;
    } else if (kind === 'proposition') {
      var concl = txt(o.concl).trim();
      if (!concl || !Array.isArray(o.conds)) { reject('prop-rule'); return null; }
      var conds = [];
      for (var i = 0; i < o.conds.length; i++) {
        var c = o.conds[i];
        if (!c || typeof c !== 'object') { reject('prop-rule'); return null; }
        var t = txt(c.text).trim();
        if (!t) { reject('prop-rule'); return null; }
        var of = null;
        if (txt(c.of)) {
          of = rootOf(txt(c.of));
          if (!nodes[of]) { reject('cond-of'); return null; }
        }
        conds.push({ text: t, of: of });
      }
      spec.conds = conds;
      spec.concl = concl;
    } else if (kind === 'method') {
      var when = txt(o.when).trim(), how = txt(o.how).trim();
      if (!when || !how) { reject('method-how'); return null; }
      spec.when = when;
      spec.how = how;
    } else if (kind === 'question') {
      var ask = txt(o.ask).trim();
      if (!ask) { reject('question-ask'); return null; }
      spec.ask = ask;
      spec.plain = txt(o.plain).trim();
      spec.stuck = txt(o.stuck).trim();
      spec.solved = !!o.solved;
    } else if (kind === 'chapter') {
      var course = txt(o.course).trim();
      if (!course || !isNum(o.order)) { reject('chapter-course'); return null; }
      spec.course = course;
      spec.order = o.order;
    }
    return spec;
  }

  function ruleSig(n) {
    var conds = (n.conds || []).map(function (c) { return foldText(c.text); }).sort().join('|');
    return foldText(n.concl) + '::' + conds;
  }

  // ---------- rebuild：操作纪录 → 知识 ----------

  function rebuild(events, opts) {
    opts = opts || {};
    var rawIdx = rawIndex(opts.raw);
    var ordered = prepare(events);
    var problems = [];
    function rejectOp(o, code) {
      problems.push({ id: txt(o && o.id), code: code, hint: HINTS[code] || '' });
    }
    var live = liveliness(ordered, rejectOp);

    var nodes = {}, claims = {}, rels = {}, spotsInOrder = [];
    var go = {}, pin = {}, splits = {}, fixesOf = {};

    function rootOf(id) { var g = 0; while (has(go, id) && g++ < 64) id = go[id]; return id; }

    for (var oi = 0; oi < ordered.length; oi++) {
      var o = ordered[oi];
      var act = txt(o.do);
      if (act === 'undo') continue;
      var id = txt(o.id);
      if (!id) { rejectOp(o, 'op-id'); continue; }
      if (!live(id)) continue;

      if (act === 'node') {
        var nid = txt(o.node);
        if (!nid) { rejectOp(o, 'node-name'); continue; }
        if (has(nodes, nid) || has(go, nid)) { rejectOp(o, 'node-exists'); continue; }
        var spec = nodeSpec(o, rootOf, nodes, rawIdx, function (code) { rejectOp(o, code); });
        if (!spec) continue;
        spec.id = nid;
        nodes[nid] = spec;

      } else if (act === 'claim') {
        var cnode = rootOf(txt(o.node));
        if (!nodes[cnode]) { rejectOp(o, 'claim-node'); continue; }
        var text = txt(o.text).trim();
        if (!text) { rejectOp(o, 'claim-text'); continue; }
        var cby = speaker(o.by);
        if (!cby) { rejectOp(o, 'by'); continue; }
        var csrc = srcList(o.src);
        var cprob = srcProblem(csrc, rawIdx);
        if (cprob) { rejectOp(o, cprob); continue; }
        claims[id] = {
          id: id, node: cnode, by: cby, text: text, src: csrc,
          void: false, replacedBy: null
        };
        var fix = txt(o.fixes);
        if (fix) {
          if (!has(fixesOf, fix)) fixesOf[fix] = [];
          fixesOf[fix].push(id);
        }

      } else if (act === 'rel') {
        var relk = txt(o.rel);
        if (RELS.indexOf(relk) < 0) { rejectOp(o, 'rel-kind'); continue; }
        var from = rootOf(txt(o.from)), to = rootOf(txt(o.to));
        if (!nodes[from] || !nodes[to]) { rejectOp(o, 'node-absent'); continue; }
        if (from === to) { rejectOp(o, 'rel-same'); continue; }
        var why = txt(o.why).trim();
        if (!why) { rejectOp(o, 'rel-why'); continue; }
        var rby = speaker(o.by);
        if (!rby) { rejectOp(o, 'by'); continue; }
        var rsrc = srcList(o.src);
        var rprob = srcProblem(rsrc, rawIdx);
        if (rprob) { rejectOp(o, rprob); continue; }
        rels[id] = { id: id, from: from, to: to, rel: relk, why: why, by: rby, src: rsrc };

      } else if (act === 'rename') {
        var ri = rootOf(txt(o.node));
        var rt = nodes[ri];
        if (!rt) { rejectOp(o, 'node-absent'); continue; }
        var rname = txt(o.name).trim();
        if (!rname) { rejectOp(o, 'rename-name'); continue; }
        var rnby = speaker(o.by);
        if (!rnby) { rejectOp(o, 'by'); continue; }
        if (pin[ri + '/name'] && rnby !== 'me') { rejectOp(o, 'rename-pinned'); continue; }
        rt.name = rname;
        if (rt.names.indexOf(rname) < 0) rt.names.push(rname);
        if (rnby === 'me') pin[ri + '/name'] = 1;

      } else if (act === 'merge') {
        var a = rootOf(txt(o.from)), b = rootOf(txt(o.into));
        var mby = speaker(o.by);
        if (!mby) { rejectOp(o, 'by'); continue; }
        if (!nodes[a] || !nodes[b] || a === b) { rejectOp(o, 'merge-same'); continue; }
        if (mby !== 'me') {
          if (pin[a + '/split/' + b] || pin[b + '/split/' + a]) { rejectOp(o, 'merge-apart'); continue; }
          if (nodes[a].kind !== nodes[b].kind) { rejectOp(o, 'merge-kind'); continue; }
          if (pin[a + '/name']) { rejectOp(o, 'merge-pinned'); continue; }
          if (nodes[a].kind === 'proposition' && ruleSig(nodes[a]) !== ruleSig(nodes[b])) { rejectOp(o, 'merge-rule'); continue; }
        }
        for (var ni = 0; ni < nodes[a].names.length; ni++) {
          var nm = nodes[a].names[ni];
          if (nodes[b].names.indexOf(nm) < 0) nodes[b].names.push(nm);
        }
        if (pin[a + '/name']) { nodes[b].name = nodes[a].name; pin[b + '/name'] = 1; }
        go[a] = b;

      } else if (act === 'apart') {
        var aa = rootOf(txt(o.a)), ab = rootOf(txt(o.b));
        if (!speaker(o.by)) { rejectOp(o, 'by'); continue; }
        if (!nodes[aa] || !nodes[ab] || aa === ab) { rejectOp(o, 'node-absent'); continue; }
        pin[aa + '/split/' + ab] = 1;
        pin[ab + '/split/' + aa] = 1;

      } else if (act === 'split') {
        var old = rootOf(txt(o.node));
        if (!nodes[old]) { rejectOp(o, 'node-absent'); continue; }
        if (!speaker(o.by)) { rejectOp(o, 'by'); continue; }
        var parts = Array.isArray(o.parts) ? o.parts : null;
        if (!parts || parts.length < 2) { rejectOp(o, 'split-parts'); continue; }
        var built = [], seenPid = {}, bad = false;
        for (var pi = 0; pi < parts.length; pi++) {
          var p = parts[pi];
          var pid = txt(p && p.node);
          if (!pid || pid === old || has(nodes, pid) || has(go, pid) || has(seenPid, pid)) {
            rejectOp(o, 'split-used'); bad = true; break;
          }
          var pspec = nodeSpec(p, rootOf, nodes, rawIdx, (function (op) {
            return function (code) { rejectOp(op, code); };
          })(o));
          if (!pspec) { bad = true; break; }
          pspec.id = pid;
          seenPid[pid] = 1;
          built.push(pspec);
        }
        if (bad) continue;
        for (var bi = 0; bi < built.length; bi++) nodes[built[bi].id] = built[bi];
        var primary = built[0].id;
        var oldNames = nodes[old].names;
        for (var on = 0; on < oldNames.length; on++) {
          if (nodes[primary].names.indexOf(oldNames[on]) < 0) nodes[primary].names.push(oldNames[on]);
        }
        if (pin[old + '/name']) pin[primary + '/name'] = 1;
        go[old] = primary;
        splits[old] = built.map(function (s) { return s.id; });

      } else if (act === 'spot') {
        var snode = rootOf(txt(o.node));
        var st = nodes[snode];
        if (!st) { rejectOp(o, 'spot-node'); continue; }
        var nature = txt(o.nature);
        if (NATURES.indexOf(nature) < 0) { rejectOp(o, 'spot-nature'); continue; }
        var rawId = txt(o.raw);
        if (!rawId) { rejectOp(o, 'spot-raw'); continue; }
        var ev = speaker(o.ev);
        if (rawIdx) {
          var rr = rawIdx[rawId];
          if (!rr) { rejectOp(o, 'spot-raw'); continue; }
          if (rr.side === 'back') { rejectOp(o, 'src-back'); continue; }
          ev = speaker(rr.by) || ev;
        }
        if (!ev) ev = speaker(o.by) || 'ai';
        var condIdx = null;
        if (o.cond !== null && o.cond !== undefined) {
          if (st.kind !== 'proposition') { rejectOp(o, 'spot-cond'); continue; }
          if (isNum(o.cond) && o.cond >= 0 && o.cond < st.conds.length && Math.floor(o.cond) === o.cond) {
            condIdx = o.cond;
          } else if (typeof o.cond === 'string') {
            var fk = foldText(o.cond), found = -1;
            for (var ci = 0; ci < st.conds.length; ci++) {
              if (foldText(st.conds[ci].text) === fk) { found = ci; break; }
            }
            if (found < 0) { rejectOp(o, 'spot-cond'); continue; }
            condIdx = found;
          } else { rejectOp(o, 'spot-cond'); continue; }
        }
        spotsInOrder.push({
          id: id, node: snode, raw: rawId, nature: nature, ev: ev,
          by: speaker(o.by) || 'ai', cond: condIdx, ts: isNum(o.at) ? o.at : null
        });

      } else {
        rejectOp(o, 'op-do');
      }
    }

    // 推翻（fixes）：旧说法标成作废，连到新的；多台同时推翻时以序上最后一条为连结目标
    for (var oldC in fixesOf) {
      if (!has(fixesOf, oldC)) continue;
      var fixers = fixesOf[oldC];
      if (!has(claims, oldC)) {
        for (var f = 0; f < fixers.length; f++) {
          problems.push({ id: fixers[f], code: 'fixes-missing', hint: HINTS['fixes-missing'] });
        }
        continue;
      }
      claims[oldC].void = true;
      claims[oldC].replacedBy = fixers[fixers.length - 1];
    }

    // ---------- 输出 ----------
    var out = {};
    var ids = Object.keys(nodes).sort();
    for (var i1 = 0; i1 < ids.length; i1++) {
      var nid2 = ids[i1];
      if (has(go, nid2)) continue;
      var s = nodes[nid2];
      var node = {
        id: nid2, kind: s.kind, name: s.name, by: s.by,
        names: uniq(s.names).sort(),
        src: s.src ? s.src.slice() : [],
        claims: [], rels: [], needs: [], spots: [],
        level: 0, wrong: false, stale: false, levelName: LEVEL_NAMES[0]
      };
      if (s.kind === 'concept') {
        node.def = s.def;
      } else if (s.kind === 'proposition') {
        node.concl = s.concl;
        node.conds = s.conds.map(function (c) {
          var of = c.of ? rootOf(c.of) : null;
          return { text: c.text, of: (of && has(nodes, of) && !has(go, of)) ? of : null };
        });
      } else if (s.kind === 'method') {
        node.when = s.when;
        node.how = s.how;
      } else if (s.kind === 'question') {
        node.ask = s.ask;
        node.plain = s.plain;
        node.stuck = s.stuck;
        node.solved = s.solved;
      } else if (s.kind === 'chapter') {
        node.course = s.course;
        node.order = s.order;
      }
      out[nid2] = node;
    }

    var liveClaims = 0;
    var claimIds = Object.keys(claims).sort();
    for (var c1 = 0; c1 < claimIds.length; c1++) {
      var cl = claims[claimIds[c1]];
      var cr = rootOf(cl.node);
      var ct = out[cr];
      if (!ct) continue;
      ct.claims.push({
        id: cl.id, by: cl.by, text: cl.text, src: cl.src.slice(),
        fact: cl.by !== 'ai',
        status: cl.void ? 'void' : 'live',
        replacedBy: cl.replacedBy
      });
      if (!cl.void) liveClaims++;
    }

    var relIds = Object.keys(rels).sort();
    for (var r1 = 0; r1 < relIds.length; r1++) {
      var rl = rels[relIds[r1]];
      var ra = rootOf(rl.from), rb = rootOf(rl.to);
      if (!out[ra] || !out[rb] || ra === rb) continue;
      out[ra].rels.push({ id: rl.id, to: rb, rel: rl.rel, why: rl.why, by: rl.by, src: rl.src.slice() });
    }

    var outIds = Object.keys(out).sort();
    var edges = 0;
    for (var i2 = 0; i2 < outIds.length; i2++) {
      var tn = out[outIds[i2]];
      tn.rels.sort(function (x, y) {
        if (x.to !== y.to) return x.to < y.to ? -1 : 1;
        if (x.rel !== y.rel) return x.rel < y.rel ? -1 : 1;
        return x.id < y.id ? -1 : x.id > y.id ? 1 : 0;
      });
      var needs = [];
      for (var r2 = 0; r2 < tn.rels.length; r2++) {
        var rd = tn.rels[r2];
        if (NEED_RELS.indexOf(rd.rel) >= 0 && needs.indexOf(rd.to) < 0) needs.push(rd.to);
      }
      needs.sort();
      tn.needs = needs;
      edges += needs.length;
    }

    var spotsByRoot = {};
    for (var s1 = 0; s1 < spotsInOrder.length; s1++) {
      var sp = spotsInOrder[s1];
      var sr = rootOf(sp.node);
      if (!out[sr]) continue;
      if (!has(spotsByRoot, sr)) spotsByRoot[sr] = [];
      spotsByRoot[sr].push(sp);
    }
    for (var i3 = 0; i3 < outIds.length; i3++) {
      var nn = out[outIds[i3]];
      var list = spotsByRoot[outIds[i3]] || [];
      nn.spots = list.map(function (x) {
        return { id: x.id, raw: x.raw, nature: x.nature, by: x.by, ev: x.ev, cond: x.cond, ts: x.ts };
      });
      applySpots(nn, list, opts);
    }

    var alias = {};
    for (var aid in go) if (has(go, aid)) {
      var ar = rootOf(aid);
      if (has(out, ar)) alias[aid] = ar;
    }
    var splitOut = {};
    for (var sid in splits) if (has(splits, sid) && has(go, sid)) splitOut[sid] = splits[sid].slice();

    if (opts.brief) {
      return { version: version, nodes: outIds.length, edges: edges, claims: liveClaims, bad: problems.length };
    }
    return {
      version: version, graph: out, bad: problems.length, problems: problems,
      alias: alias, splits: splitOut
    };
  }

  // 掌握程度由落点推出，不打分数；关于使用者的，不拿 AI 说的话当依据（ev==='ai' 不计）
  function gainOf(nature) {
    switch (nature) {
      case 'def': case 'example': return { level: 1 };
      case 'asked': return { level: 2 };
      case 'wrote': return { level: 3 };
      case 'wrong': return { level: 3, wrong: true };
      case 'fix': return { level: 3 };
      case 'right': return { level: 4, wrong: false };
      default: return null;
    }
  }

  function applySpots(node, list, opts) {
    var own = { level: 0, wrong: false };
    var conds = node.kind === 'proposition' ? node.conds.map(function (c) {
      return { text: c.text, of: c.of, level: 0, wrong: false };
    }) : null;
    var ts = null;
    for (var i = 0; i < list.length; i++) {
      var s = list[i];
      if (isNum(s.ts) && (ts === null || s.ts > ts)) ts = s.ts;
      if (s.ev === 'ai') continue;
      var g = gainOf(s.nature);
      if (!g) continue;
      var target = (conds && s.cond !== null && conds[s.cond]) ? conds[s.cond] : own;
      if (g.level > target.level) target.level = g.level;
      if (g.wrong === true) target.wrong = true;
      else if (g.wrong === false) target.wrong = false;
    }
    node.level = own.level;
    node.wrong = own.wrong;
    if (conds) {
      for (var c = 0; c < conds.length; c++) {
        if (conds[c].level > node.level) node.level = conds[c].level;
        if (conds[c].wrong) node.wrong = true;
      }
      node.conds = conds;
    }
    var staleMs = isNum(opts.staleMs) ? opts.staleMs : DEFAULT_STALE_MS;
    node.stale = (isNum(opts.now) && ts !== null) ? (opts.now - ts > staleMs) : false;
    node.levelName = LEVEL_NAMES[node.level] || LEVEL_NAMES[0];
  }

  // ---------- check：整批检查后才写入 ----------

  function check(events, opts) {
    opts = opts || {};
    var batch = prepare(events);
    var batchIds = {};
    for (var i = 0; i < batch.length; i++) {
      var id = txt(batch[i].id);
      if (id) batchIds[id] = 1;
    }
    var base = opts.base || [];
    var res = rebuild(base.concat(batch), opts);
    var problems = [];
    for (var p = 0; p < res.problems.length; p++) {
      var pr = res.problems[p];
      if (!pr.id || has(batchIds, pr.id)) problems.push(pr);
    }
    return { ok: problems.length === 0, problems: problems };
  }

  // ---------- resolve：旧编号仍指得到新的 ----------

  function resolve(state, id) {
    if (!state) return null;
    var target = txt(id);
    if (state.splits && has(state.splits, target)) return { id: state.splits[target][0], parts: state.splits[target].slice() };
    if (state.alias && has(state.alias, target)) return { id: state.alias[target], parts: [state.alias[target]] };
    if (state.graph && has(state.graph, target)) return { id: target, parts: [target] };
    return null;
  }

  // ---------- ways：倒著查定理 ----------

  function ways(state, goal, known, opts) {
    var graph = (state && state.graph) ? state.graph : (state || {});
    var limit = (opts && isNum(opts.limit) && opts.limit > 0) ? opts.limit : 8;
    var goalStr = txt(goal).trim();
    if (!goalStr) return [];

    var rules = [];
    var ids = Object.keys(graph).sort();
    for (var i = 0; i < ids.length; i++) {
      var n = graph[ids[i]];
      if (!n || n.kind !== 'proposition' || !n.concl) continue;
      rules.push({
        id: ids[i], name: n.name, concl: n.concl,
        conds: (n.conds || []).map(function (c) {
          return { text: c.text, of: c.of || null };
        })
      });
    }

    var have = {};
    function addHave(str) { var k = foldText(str); if (k) have[k] = 1; }
    if (known) {
      if (Array.isArray(known) || typeof known[Symbol.iterator] === 'function') {
        for (var k1 of known) {
          if (typeof k1 !== 'string') continue;
          addHave(k1);
          if (has(graph, k1)) addHave(graph[k1].name);
        }
      }
    }

    function condSatisfied(c) {
      if (have[foldText(c.text)]) return true;
      if (c.of && has(graph, c.of) && have[foldText(graph[c.of].name)]) return true;
      return false;
    }

    function keysFor(text) {
      var keys = {};
      var k = foldText(text);
      if (k) keys[k] = 1;
      if (has(graph, text)) {
        var gn = graph[text];
        if (gn.name) { var a = foldText(gn.name); if (a) keys[a] = 1; }
        if (gn.concl) { var b = foldText(gn.concl); if (b) keys[b] = 1; }
      }
      return keys;
    }

    function anyHave(keys) {
      for (var k in keys) if (have[k]) return true;
      return false;
    }

    function rulesFor(keys) {
      var out = [];
      for (var i2 = 0; i2 < rules.length; i2++) {
        var r = rules[i2];
        if (keys[foldText(r.concl)] || keys[foldText(r.name)]) out.push(r);
      }
      return out;
    }

    function uniqNeed(a) {
      var seen = {}, out = [];
      for (var i3 = 0; i3 < a.length; i3++) if (!has(seen, foldText(a[i3]))) { seen[foldText(a[i3])] = 1; out.push(a[i3]); }
      return out;
    }

    function cmpWay(a, b) {
      if (a.need.length !== b.need.length) return a.need.length - b.need.length;
      if (a.via.length !== b.via.length) return a.via.length - b.via.length;
      var an = a.need.join('|'), bn = b.need.join('|');
      if (an !== bn) return an < bn ? -1 : 1;
      var av = a.via.join('|'), bv = b.via.join('|');
      return av < bv ? -1 : av > bv ? 1 : 0;
    }

    function plan(text, seen) {
      var keys = keysFor(text);
      var key = Object.keys(keys).sort().join('|');
      if (seen[key]) return [];
      if (anyHave(keys)) return [{ need: [], via: [] }];
      var nextSeen = {};
      for (var sk in seen) if (has(seen, sk)) nextSeen[sk] = 1;
      nextSeen[key] = 1;
      var out = [];
      var rs = rulesFor(keys);
      for (var ri = 0; ri < rs.length; ri++) {
        var r = rs[ri];
        var combos = [{ need: [], via: [r.name] }];
        for (var ci = 0; ci < r.conds.length; ci++) {
          var c = r.conds[ci];
          if (condSatisfied(c)) continue;
          var opts2 = [{ need: [c.text], via: [] }].concat(plan(c.text, nextSeen));
          var next = [];
          for (var ai = 0; ai < combos.length; ai++) {
            for (var bi = 0; bi < opts2.length; bi++) {
              next.push({
                need: uniqNeed(combos[ai].need.concat(opts2[bi].need)),
                via: combos[ai].via.concat(opts2[bi].via)
              });
            }
          }
          next.sort(cmpWay);
          combos = next.slice(0, 32);
        }
        for (var oi = 0; oi < combos.length; oi++) out.push(combos[oi]);
      }
      // 自身依赖（为了得到 X 而列出的「还缺 X」）不是路，丢掉
      var filtered = [];
      for (var fi = 0; fi < out.length; fi++) {
        var cw = out[fi], self = false;
        for (var ni2 = 0; ni2 < cw.need.length; ni2++) {
          if (keys[foldText(cw.need[ni2])]) { self = true; break; }
        }
        if (!self) filtered.push(cw);
      }
      filtered.sort(cmpWay);
      return filtered.slice(0, 32);
    }

    var res = plan(goalStr, {});
    var sigSeen = {}, final = [];
    for (var i4 = 0; i4 < res.length; i4++) {
      var w = res[i4];
      var sig = w.need.map(foldText).sort().join('|') + '::' + w.via.join('|');
      if (has(sigSeen, sig)) continue;
      sigSeen[sig] = 1;
      final.push(w);
    }
    final.sort(cmpWay);
    return final.slice(0, limit);
  }

  // ---------- remember：给 AI 的背景（追加用，不改前缀） ----------

  function remember(state, idOrName) {
    var graph = (state && state.graph) ? state.graph : (state || {});
    var n = graph[idOrName] || null;
    if (!n) {
      var keys = Object.keys(graph).sort();
      for (var i = 0; i < keys.length; i++) {
        var cand = graph[keys[i]];
        if (cand.name === idOrName || foldText(cand.name) === foldText(idOrName)) { n = cand; break; }
      }
    }
    if (!n) return null;

    var liveClaims = [];
    for (var c = 0; c < (n.claims || []).length; c++) {
      var cl = n.claims[c];
      if (cl.status !== 'void') liveClaims.push(cl);
    }
    var evidence = [];
    for (var s = 0; s < (n.spots || []).length; s++) {
      var sp = n.spots[s];
      if (sp.ev === 'ai') continue; // 关于使用者的，不拿 AI 说的话当依据
      evidence.push(sp);
    }
    var needs = [];
    for (var k = 0; k < (n.needs || []).length; k++) {
      var nid = n.needs[k];
      if (!has(graph, nid)) continue;
      var relKind = '';
      for (var r = 0; r < (n.rels || []).length; r++) {
        if (n.rels[r].to === nid) { relKind = n.rels[r].rel; break; }
      }
      needs.push({ id: nid, name: graph[nid].name, rel: relKind });
    }

    var lines = [];
    var kindLabel = { concept: '概念', proposition: '命题', method: '方法', question: '问题', chapter: '章节' }[n.kind] || n.kind;
    if (n.kind === 'proposition') {
      var conds = (n.conds || []).map(function (x) {
        return x.text + '（' + (x.levelName || LEVEL_NAMES[x.level || 0]) + (x.wrong ? '，做错过还没做对' : '') + '）';
      });
      lines.push('【' + kindLabel + '】' + n.name + '：' + (conds.length ? conds.join('、') : '无条件') + ' ⊢ ' + n.concl);
    } else if (n.kind === 'concept') {
      lines.push('【' + kindLabel + '】' + n.name + '：' + (n.def || ''));
    } else if (n.kind === 'method') {
      lines.push('【' + kindLabel + '】' + n.name + '：' + (n.when || '') + ' → ' + (n.how || ''));
    } else if (n.kind === 'question') {
      lines.push('【' + kindLabel + '】' + n.ask + (n.plain ? '（' + n.plain + '）' : '') + (n.solved ? '（已解决）' : ''));
    } else {
      lines.push('【' + kindLabel + '】' + n.name);
    }
    var who = { article: '原文', ai: 'AI 说的（不算事实）', me: '使用者写的' };
    for (var c2 = 0; c2 < liveClaims.length; c2++) {
      var cm = liveClaims[c2];
      lines.push('· ' + (who[cm.by] || cm.by) + '：' + cm.text + '（出处 ' + cm.src.join('、') + '）');
    }
    for (var e = 0; e < evidence.length; e++) {
      var evs = evidence[e];
      lines.push('· 使用者纪录：' + evs.nature + '（原始纪录 ' + evs.raw + '）');
    }
    if (needs.length) {
      lines.push('前置：' + needs.map(function (x) { return x.name + '（' + x.rel + '）'; }).join('、'));
    }

    return {
      id: n.id, name: n.name, kind: n.kind,
      claims: liveClaims,
      evidence: evidence,
      needs: needs,
      text: lines.join('\n')
    };
  }

  return {
    version: version,
    rebuild: rebuild,
    check: check,
    ways: ways,
    remember: remember,
    resolve: resolve,
    fold: foldText,
    vocab: {
      KINDS: KINDS.slice(), RELS: RELS.slice(), SPEAKERS: SPEAKERS.slice(),
      NATURES: NATURES.slice(), NEED_RELS: NEED_RELS.slice(), LEVELS: LEVEL_NAMES.slice()
    },
    hints: HINTS
  };
});
