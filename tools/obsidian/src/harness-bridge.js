'use strict';

// 桌面面板复用平板的同一份 harness.js（ai/src/main/assets/harness/harness.js，C-harness 版协议）。
// harness 是纯函数 (input) -> {state, effects}；effects 用 `type` 字段：
//   append / model / apply / script / query / cancel / timer / rebase
// 这里负责喂事件、跑模型（假模型或本地网关）、把 apply 回执并收集为面板回答（只显示，不改文章）。

const DEFAULT_CONFIG = {
  auto: false,
  every: 40,
  pause: 600,
  talk: 'quiet',
  length: 'short',
  roundsAuto: 2,
  roundsAsk: 6,
  rebaseAt: 60000,
};

function loadHarness(source) {
  const text = String(source == null ? '' : source);
  const fn = new Function('return (' + text + '\n);')();
  if (typeof fn !== 'function') throw new Error('harness source is not a function expression');
  return fn;
}

class PanelHarness {
  constructor(options = {}) {
    if (typeof options.harness !== 'function') throw new Error('harness function is required');
    this.harness = options.harness;
    this.tools = Array.isArray(options.tools) ? options.tools : [];
    this.prompt = typeof options.prompt === 'string' ? options.prompt : '';
    this.config = Object.assign({}, DEFAULT_CONFIG, options.config || {});
    this.state = null;
  }

  event(type, data = {}) {
    const out = this.harness({
      state: this.state,
      event: Object.assign({ type }, data),
      config: this.config,
      tools: this.tools,
    });
    if (!out || typeof out !== 'object' || !out.state) throw new Error('harness returned invalid output');
    this.state = out.state;
    return Array.isArray(out.effects) ? out.effects : [];
  }
}

function buildMessages(prompt, transcript) {
  const messages = [];
  if (prompt) messages.push({ role: 'system', content: prompt });
  for (const item of transcript) {
    if (item.role === 'user') messages.push({ role: 'user', content: JSON.stringify(item.body) });
    else if (item.role === 'assistant') {
      messages.push({
        role: 'assistant',
        content: null,
        tool_calls: (item.calls || []).map((call) => ({
          id: call.id,
          type: 'function',
          function: { name: call.name, arguments: call.argumentsText || '{}' },
        })),
      });
    }
  }
  return messages;
}

// 面板里问一段选中的文章：ask -> model -> call -> apply/query/script -> result -> end。
// model({req, round, page, prompt, tools, question, excerpt, article, transcript, messages})
//   -> {calls: [{id, name, arguments}], tokens}
// query({name, args}) -> {ok, value?, error?, more?}
async function askQuestion(harness, options) {
  const { excerpt = '', question = '', article = null, model, query = null, maxSteps = 256 } = options || {};
  if (typeof model !== 'function') throw new Error('model adapter is required');
  const transcript = [];
  const applies = [];
  const queue = [];
  let req = 0;
  let rounds = 0;
  let tokens = 0;
  let steps = 0;
  const push = (effects) => {
    for (const fx of effects) queue.push(fx);
  };

  const ask = { verb: 'ask', target: 'A1', page: 1 };
  if (String(question || '').trim()) ask.text = String(question).trim();
  push(harness.event('ask', ask));

  while (queue.length) {
    if (++steps > maxSteps) throw new Error('harness effect loop is too long');
    const fx = queue.shift();
    if (!fx || typeof fx.type !== 'string') continue;
    switch (fx.type) {
      case 'append':
        transcript.push({
          role: fx.role,
          body: fx.body,
          partial: !!fx.partial,
          calls: Array.isArray(fx.calls) ? fx.calls : null,
        });
        break;
      case 'model': {
        req = fx.id;
        rounds++;
        const answer =
          (await model({
            req,
            round: rounds,
            page: fx.page,
            prompt: harness.prompt,
            tools: harness.tools,
            question,
            excerpt,
            article,
            transcript: transcript.slice(),
            messages: buildMessages(harness.prompt, transcript),
          })) || {};
        if (Number.isFinite(answer.tokens)) tokens = answer.tokens;
        const calls = Array.isArray(answer.calls) ? answer.calls : [];
        for (let i = 0; i < calls.length; i++) {
          const call = calls[i] || {};
          const rawId = typeof call.id === 'string' && call.id && !call.id.startsWith('@') ? call.id : '';
          const id = rawId || 'call_' + rounds + '_' + i;
          let args = call.arguments;
          if (args === undefined || args === null) args = {};
          if (typeof args === 'string') {
            try {
              args = JSON.parse(args);
            } catch (_) {
              args = {};
            }
          }
          push(harness.event('call', { req, id, name: String(call.name || ''), arguments: args }));
        }
        push(harness.event('end', { req, tokens }));
        break;
      }
      case 'apply':
        applies.push(fx);
        // 面板的「落纸」就是显示在回答里：逐项回执，harness 才会收尾或续问。
        push(harness.event('result', { req: fx.req, id: fx.id, ok: true }));
        break;
      case 'query': {
        let result = { ok: false, error: 'no query handler' };
        if (query) {
          try {
            result = (await query({ name: fx.name, args: fx.arguments || {} })) || {
              ok: false,
              error: 'empty query result',
            };
          } catch (err) {
            result = { ok: false, error: String((err && err.message) || err) };
          }
        }
        const data = { req: fx.req, id: fx.id, ok: !!result.ok };
        if (result.ok) {
          if (Object.prototype.hasOwnProperty.call(result, 'value')) data.value = result.value;
        } else {
          data.error = String(result.error || 'failed');
        }
        if (result.more === false) data.more = false;
        push(harness.event('result', data));
        break;
      }
      case 'script':
        // 桌面面板不执行 sg 脚本（没有纸面可校验）：如实回失败，不假装执行。
        push(
          harness.event('result', {
            req: fx.req,
            id: fx.id,
            ok: false,
            error: 'script is not available in the desktop panel',
          })
        );
        break;
      case 'cancel':
      case 'timer':
      case 'rebase':
      default:
        break;
    }
  }
  return { applies, transcript, req, rounds, tokens, state: harness.state };
}

// 把 apply 操作整理成面板可显示的答案块。
function answerBlocks(applies) {
  const blocks = [];
  for (const op of Array.isArray(applies) ? applies : []) {
    if (!op || typeof op !== 'object') continue;
    const name = op.name || op.op;
    const args = op.arguments || {};
    if (name === 'write') {
      const text = typeof args.text === 'string' ? args.text : typeof args.latex === 'string' ? args.latex : '';
      blocks.push({
        type: 'write',
        near: args.near || '',
        text,
        latex: typeof args.latex === 'string' ? args.latex : null,
      });
    } else if (name === 'mark') {
      blocks.push({ type: 'mark', target: args.target || '', style: args.style || '' });
    } else if (name) {
      blocks.push({ type: name, args });
    }
  }
  return blocks;
}

function answerText(applies) {
  return answerBlocks(applies)
    .filter((b) => b.type === 'write' && b.text)
    .map((b) => b.text)
    .join('\n');
}

module.exports = { DEFAULT_CONFIG, loadHarness, PanelHarness, buildMessages, askQuestion, answerBlocks, answerText };
