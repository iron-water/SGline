(function (input) {
  'use strict';
  const { state, event, config, tools } = input;

  const s = state ?? {
    req: 0, round: null, held: null, timer: null, timerId: 0, page: null,
    strokes: 0, fresh: [], erased: [], touch: [],
  };
  const e = event;
  const effects = [];
  const emit = (type, fields = {}) => effects.push({ type, ...fields });
  const object = (value) => value !== null && typeof value === 'object' && !Array.isArray(value);
  const text = (value) => typeof value === 'string' && value.trim().length > 0;
  const ids = (value) => Array.isArray(value) ? value.filter(text) : [];
  const merge = (a, b) => [...new Set([...a, ...b])];
  const fail = (error) => ({ ok: false, error });
  const present = (value, key) => Object.prototype.hasOwnProperty.call(value, key);
  const active = () => s.round?.id === e.req;
  const due = () => config.auto && s.strokes >= config.every;
  const limit = (cause) => cause === 'auto' ? config.roundsAuto : config.roundsAsk;

  function schedule() {
    s.timer = null;
    if (s.round || !due()) return;
    s.timer = ++s.timerId;
    emit('timer', { id: s.timer, ms: config.pause });
  }

  function model(cause, count, page, scriptFailures = 0, tokens = 0) {
    s.round = {
      id: ++s.req, cause, count, page, scriptFailures, tokens,
      calls: [], more: false, finish: null,
    };
    emit('model', { id: s.req, page });
  }

  function send(cause, ask = {}) {
    const page = ask.page ?? s.page;
    const body = {
      event: 'ink', trigger: cause, page, new: s.fresh, erased: s.erased,
      touch: merge(s.touch, ids(ask.touch)), talk: config.talk, length: config.length,
    };
    if (config.talk === 'quiet') body.rule = '断言算错前，先用脚本找反例。证据不足时标问号。';
    for (const key of ['verb', 'target', 'text']) {
      if (text(ask[key])) body[key] = ask[key];
    }
    emit('append', { role: 'user', body });
    s.fresh = [];
    s.erased = [];
    s.touch = [];
    s.strokes = 0;
    s.timer = null;
    model(cause, 1, page);
  }

  function settle() {
    const round = s.round;
    if (!round?.finish || round.calls.some((call) => !call.result)) return;
    const partial = round.finish !== 'end';
    if (!partial || round.calls.length) {
      emit('append', { role: 'assistant', partial, calls: round.calls.map((call) => ({
        id: call.id, name: call.name, argumentsText: call.argumentsText, result: call.result,
      })) });
    }
    s.round = null;
    if (s.held) {
      const ask = s.held;
      s.held = null;
      if (round.tokens > config.rebaseAt) emit('rebase');
      return send('ask', ask);
    }
    const resume = round.finish === 'restart' || (round.finish === 'end' && round.more);
    if (resume && (round.cause !== 'auto' || config.auto) && round.count < limit(round.cause)) {
      return model(round.cause, round.count + 1, round.page, round.scriptFailures, round.tokens);
    }
    if (round.tokens > config.rebaseAt) emit('rebase');
    if (round.finish !== 'cancel') schedule();
  }

  function interrupt(reason) {
    const round = s.round;
    round.finish = reason;
    for (const call of round.calls) {
      if (!call.result && call.kind !== 'apply' && !call.ops) {
        if (reason === 'end' && call.kind === 'script') scriptFailure(call, fail('interrupted'));
        else {
          call.result = fail('interrupted');
          if (reason === 'end') round.more = true;
        }
      }
    }
  }

  function pageEffect(type, callId, name, args, batch) {
    emit(type, { req: s.round.id, id: callId, name, arguments: args, page: s.round.page, ...(batch ? { batch } : {}) });
  }

  function kind(name) {
    if (name === 'run') return 'script';
    return ['look', 'read_page', 'search_notes', 'ways'].includes(name) ? 'query' : 'apply';
  }

  function typeMatches(value, type) {
    if (Array.isArray(type)) return type.some((item) => typeMatches(value, item));
    if (type === 'object') return object(value);
    if (type === 'array') return Array.isArray(value);
    if (type === 'integer') return Number.isSafeInteger(value);
    if (type === 'number') return typeof value === 'number' && Number.isFinite(value);
    if (type === 'string') return text(value);
    return typeof value === type;
  }

  function argumentError(name, args) {
    const tool = tools.find((entry) => entry.function.name === name);
    if (!tool) return `unknown tool ${name}`;
    if (!object(args)) return 'arguments must be a JSON object';
    const values = Object.values(args);
    while (values.length) {
      const value = values.pop();
      if (typeof value === 'number' && !Number.isFinite(value)) return 'arguments contain a non-finite number';
      if (object(value) || Array.isArray(value)) {
        for (const item of Object.values(value)) values.push(item);
      }
    }
    const schema = tool.function.parameters;
    for (const key of schema.required ?? []) {
      if (!present(args, key)) return `missing argument ${key}`;
    }
    for (const [key, rules] of Object.entries(schema.properties)) {
      if (present(args, key) && !typeMatches(args[key], rules.type)) return `invalid argument ${key}`;
    }
    if (schema.anyOf && !schema.anyOf.some(({ required }) => required.every((key) => present(args, key)))) {
      return `provide ${schema.anyOf.map(({ required }) => required.join(', ')).join(' or ')}`;
    }
    return null;
  }

  function receiveCall() {
    if (!active() || s.round.finish || !text(e.id) || e.id.startsWith('@')) return;
    if (s.round.calls.some((call) => call.id === e.id)) return;
    const rawName = text(e.name) ? e.name : 'invalid_tool';
    const name = /^[A-Za-z0-9_-]{1,64}$/.test(rawName) ? rawName : 'invalid_tool';
    let args = present(e, 'arguments') ? e.arguments : e.args;
    const argumentsText = typeof args === 'string' ? args : JSON.stringify(args ?? {});
    if (e.invalidArguments) args = null;
    else if (typeof args === 'string') {
      try { args = JSON.parse(args); }
      catch (_) { args = null; }
    }
    const error = argumentError(rawName, args);
    const wireArguments = object(args) && error !== 'arguments contain a non-finite number' ? argumentsText : '{}';
    const call = { id: e.id, name, argumentsText: wireArguments, kind: kind(name), arguments: args, result: null };
    s.round.calls.push(call);
    if (error) {
      call.result = fail(error);
      s.round.more = true;
    } else {
      pageEffect(call.kind, call.id, name, args);
    }
  }

  function receipt() {
    if (e.ok !== true) {
      const result = fail(text(e.error) ? e.error : 'tool failed');
      if (Number.isSafeInteger(e.line) && e.line > 0) result.line = e.line;
      if (typeof e.source === 'string') result.source = e.source;
      return result;
    }
    return present(e, 'value') ? { ok: true, value: e.value } : { ok: true };
  }

  function scriptFailure(call, error) {
    call.result = error;
    if (++s.round.scriptFailures === 1) s.round.more = true;
  }

  function receiveScript(call, result) {
    if (!result.ok) return scriptFailure(call, result);
    const ops = e.ops ?? [];
    const valid = Array.isArray(ops) && ops.length <= 40 && ops.every((op) =>
      object(op) && kind(op.name) === 'apply' && !argumentError(op.name, op.arguments));
    if (!valid) return scriptFailure(call, fail('invalid script operations'));
    if (e.more === true || present(e, 'value')) s.round.more = true;
    if (!ops.length) {
      call.result = result;
      return;
    }
    call.output = result;
    call.ops = ops.map((op, index) => ({ ...op, id: `@${call.id}/${index}`, result: null }));
    for (const op of call.ops) pageEffect('apply', op.id, op.name, op.arguments, call.id);
  }

  function receiveResult() {
    if (!active()) return;
    const result = receipt();
    for (const call of s.round.calls) {
      if (call.result) continue;
      const op = call.ops?.find((item) => item.id === e.id);
      if (op && !op.result) {
        op.result = result;
        if (call.ops.every((item) => item.result)) {
          const rejected = call.ops.find((item) => !item.result.ok);
          call.result = rejected ? rejected.result : call.output;
          if (rejected && ++s.round.scriptFailures === 1) s.round.more = true;
        }
        break;
      }
      if (call.id !== e.id || call.ops) continue;
      if (call.kind === 'script') receiveScript(call, result);
      else {
        call.result = result;
        if (!result.ok || (call.kind === 'query' && e.more !== false)) s.round.more = true;
      }
      break;
    }
    settle();
  }

  function restore() {
    if (!s.round) return schedule();
    if (s.round.finish === 'end') interrupt('end');
    else if (!s.round.finish) interrupt('restart');
    for (const call of s.round.calls) {
      if (call.result) continue;
      if (call.kind === 'apply') pageEffect('apply', call.id, call.name, call.arguments);
      for (const op of call.ops ?? []) {
        if (!op.result) pageEffect('apply', op.id, op.name, op.arguments, call.id);
      }
    }
    settle();
  }

  if (present(e, 'page') && s.page !== e.page) {
    if (s.page != null) {
      s.strokes = 0;
      s.fresh = [];
      s.erased = [];
      s.touch = [];
      s.timer = null;
    }
    s.page = e.page;
  }

  switch (e.type) {
    case 'ink':
      s.strokes += Number.isSafeInteger(e.strokes) && e.strokes > 0 ? e.strokes : 0;
      s.fresh = merge(s.fresh, ids(e.lines));
      s.touch = merge(s.touch, ids(e.touch));
      if (due()) schedule();
      break;
    case 'erase': {
      const erased = ids(e.lines);
      s.erased = merge(s.erased, erased);
      s.fresh = s.fresh.filter((id) => !erased.includes(id));
      break;
    }
    case 'config':
      schedule();
      break;
    case 'timer':
      if (!s.round && s.timer !== null && s.timer === e.id) {
        s.timer = null;
        if (due()) send('auto');
      }
      break;
    case 'ask': {
      const ask = { ...e, page: e.page ?? s.page };
      if (!s.round) send('ask', ask);
      else {
        if (!s.round.finish) emit('cancel', { id: s.round.id });
        s.held = ask;
        interrupt('ask');
        settle();
      }
      break;
    }
    case 'cancel':
      s.held = null;
      s.timer = null;
      if (s.round) {
        if (!s.round.finish) emit('cancel', { id: s.round.id });
        interrupt('cancel');
        settle();
      }
      break;
    case 'call':
      receiveCall();
      break;
    case 'result':
      receiveResult();
      break;
    case 'end':
      if (active() && !s.round.finish) {
        s.round.finish = 'end';
        if (Number.isSafeInteger(e.tokens)) s.round.tokens = Math.max(s.round.tokens, e.tokens);
        settle();
      }
      break;
    case 'error':
      if (active() && !s.round.finish) {
        interrupt('error');
        settle();
      }
      break;
    case 'restart':
      restore();
      break;
  }
  return { state: s, effects };
})
