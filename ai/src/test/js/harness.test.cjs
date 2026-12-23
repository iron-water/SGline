const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { test } = require('node:test');
const vm = require('node:vm');

const assets = path.resolve(__dirname, '../../main/assets/harness');
const read = (name) => fs.readFileSync(path.join(assets, name), 'utf8');
const reducer = vm.runInThisContext(read('harness.js'));
const tools = JSON.parse(read('tools.json'));
const config = { auto: false, every: 40, pause: 600, roundsAsk: 6, roundsAuto: 2, rebaseAt: 60000, talk: 'quiet', length: 'short' };
const types = (effects) => effects.map(({ type }) => type);
const op = { target: 'L17', style: 'circle' };

function session(preferences = {}) {
  let state = null;
  const step = (type, data = {}) => {
    const output = reducer({ state, event: { type, ...data }, config: { ...config, ...preferences }, tools });
    state = JSON.parse(JSON.stringify(output.state));
    return output.effects;
  };
  return { step, state: () => state };
}

function call(step, req, id, name, args) {
  return step('call', { req, id, name, arguments: args });
}

function complete(step, req, id, data = {}) {
  return step('result', { req, id, ok: true, ...data });
}

test('passive ink stays local and stale timers cannot open a request', () => {
  const { step } = session();
  assert.deepEqual(step('ink', { strokes: 80, lines: ['L17'] }), []);
  assert.deepEqual(step('timer', { id: 1 }), []);
  const ask = step('ask', { verb: 'check', target: 'L17' });
  assert.deepEqual(types(ask), ['append', 'model']);
  assert.deepEqual(ask[0].body.new, ['L17']);
  assert.equal(ask[1].id, 1);
});

test('active mode starts after the latest timer and allows at most two rounds', () => {
  const { step } = session({ auto: true });
  const first = step('ink', { strokes: 40, lines: ['L17'] })[0];
  const second = step('ink', { strokes: 1, lines: ['L18'] })[0];
  assert.equal(second.ms, 600);
  assert.deepEqual(step('timer', { id: first.id }), []);
  assert.deepEqual(step('timer', { id: second.id })[0].body.new, ['L17', 'L18']);
  for (let req = 1; req <= 2; req++) {
    assert.equal(call(step, req, `c${req}`, 'look', op)[0].type, 'query');
    assert.deepEqual(step('end', { req }), []);
    assert.deepEqual(types(complete(step, req, `c${req}`, { value: 'line' })), req === 1 ? ['append', 'model'] : ['append']);
  }
});

test('flat page input survives ink and ask and resets pending ink when the page changes', () => {
  const { step } = session();
  step('ink', { strokes: 1, lines: ['L1'] });
  const first = step('ask', { page: 2, target: 'L1' });
  assert.equal(first[1].page, 2);
  assert.deepEqual(first[0].body.new, ['L1']);
  step('ink', { page: 2, strokes: 1, lines: ['L2'] });
  step('ink', { page: 3, strokes: 1, lines: ['L3'] });
  const next = step('ask', { page: 3, target: 'L3' });
  assert.equal(next.at(-1).page, 3);
  assert.deepEqual(next.at(-2).body.new, ['L3']);
});

test('complete tools dispatch immediately with one receipt per call and no extra drawing round', () => {
  const { step } = session();
  step('ask');
  assert.deepEqual(call(step, 1, 'a', 'mark', op), [{ type: 'apply', req: 1, id: 'a', name: 'mark', arguments: op, page: null }]);
  assert.deepEqual(call(step, 1, 'a', 'mark', op), []);
  assert.deepEqual(types(call(step, 1, 'b', 'plot', { near: 'L17', expr: 'x^2', x: [0, 1] })), ['apply']);
  assert.deepEqual(types(complete(step, 1, 'b')), []);
  assert.deepEqual(types(step('end', { req: 1 })), []);
  const end = complete(step, 1, 'a');
  assert.deepEqual(types(end), ['append']);
  assert.deepEqual(end[0].calls.map(({ id, result }) => [id, result.ok]), [['a', true], ['b', true]]);
  assert.deepEqual(complete(step, 1, 'a'), []);
});

test('unknown and malformed tools become errors without aborting a valid call', () => {
  const { step } = session();
  step('ask');
  assert.deepEqual(call(step, 1, 'u', 'nonexistent', {}), []);
  assert.deepEqual(call(step, 1, 'm', 'mark', '{'), []);
  assert.deepEqual(call(step, 1, 't', 'mark', { target: 17 }), []);
  assert.deepEqual(types(call(step, 1, 'ok', 'mark', op)), ['apply']);
  complete(step, 1, 'ok');
  const end = step('end', { req: 1 });
  assert.deepEqual(types(end), ['append', 'model']);
  assert.equal(end[0].calls[1].argumentsText, '{}');
  assert.deepEqual(end[0].calls.map(({ result }) => result.error ?? result.ok), [
    'unknown tool nonexistent', 'arguments must be a JSON object', 'invalid argument target', true,
  ]);
});

test('unsupported drawing tools get explicit errors and never reach the paper', () => {
  for (const name of ['draw_magic', 'bad tool name!']) {
    const { step } = session();
    step('ask');
    assert.deepEqual(call(step, 1, 'x', name, { target: 'L17' }), []);
    const effects = step('end', { req: 1 });
    assert.deepEqual(types(effects), ['append', 'model']);
    const receipt = effects[0].calls[0].result;
    assert.equal(receipt.ok, false);
    assert.equal(receipt.error, `unknown tool ${name}`);
  }
});

test('stream errors keep observed writes and settle outstanding queries', () => {
  const { step } = session();
  step('ask');
  call(step, 1, 'draw', 'mark', op);
  call(step, 1, 'read', 'look', op);
  assert.deepEqual(step('error', { req: 1, error: 'truncated' }), []);
  const end = complete(step, 1, 'draw');
  assert.deepEqual(types(end), ['append']);
  assert.equal(end[0].partial, true);
  assert.deepEqual(end[0].calls.map(({ result }) => result.ok), [true, false]);
  assert.deepEqual(complete(step, 1, 'read'), []);
  assert.deepEqual(types(step('ask')).slice(-1), ['model']);
});

test('explicit asks cancel older streams and wait for previously dispatched paper writes', () => {
  const { step } = session();
  step('ask', { target: 'L17' });
  call(step, 1, 'draw', 'mark', op);
  assert.deepEqual(step('ask', { target: 'L18' }), [{ type: 'cancel', id: 1 }]);
  assert.deepEqual(call(step, 1, 'late', 'mark', op), []);
  const replacement = complete(step, 1, 'draw');
  assert.deepEqual(types(replacement), ['append', 'append', 'model']);
  assert.equal(replacement[0].partial, true);
  assert.equal(replacement[1].body.target, 'L18');
  assert.equal(replacement[2].id, 2);
});

test('restart reissues only unacknowledged paper writes with the same operation IDs', () => {
  const { step } = session();
  step('ask');
  const first = call(step, 1, 'a', 'mark', op);
  call(step, 1, 'b', 'mark', op);
  complete(step, 1, 'b');
  assert.deepEqual(step('restart'), first);
  const resume = complete(step, 1, 'a');
  assert.deepEqual(types(resume), ['append', 'model']);
  assert.equal(resume[1].id, 2);
});

test('restart waits for receipts without retrying an already ended drawing round', () => {
  const { step } = session();
  step('ask');
  const first = call(step, 1, 'a', 'mark', op);
  step('end', { req: 1 });
  assert.deepEqual(step('restart'), first);
  const settled = complete(step, 1, 'a');
  assert.deepEqual(types(settled), ['append']);
  assert.equal(settled[0].partial, false);
});

test('compaction waits until the tool continuation settles and remembers measured tokens', () => {
  const { step } = session();
  step('ask');
  call(step, 1, 'read', 'look', op);
  complete(step, 1, 'read', { value: 'line' });
  assert.deepEqual(types(step('end', { req: 1, tokens: 60001 })), ['append', 'model']);
  assert.deepEqual(types(step('end', { req: 2 })), ['append', 'rebase']);
});

test('manual tool continuation stops after six requests', () => {
  const { step } = session();
  step('ask');
  for (let req = 1; req <= 6; req++) {
    call(step, req, `q${req}`, 'look', op);
    complete(step, req, `q${req}`, { value: 'seen' });
    assert.deepEqual(types(step('end', { req })), req < 6 ? ['append', 'model'] : ['append']);
  }
});

test('a failed script retries once and a successful script records all operation receipts', () => {
  const { step } = session();
  step('ask');
  for (let req = 1; req <= 2; req++) {
    assert.deepEqual(types(call(step, req, 'script', 'run', { code: 'throw 1' })), ['script']);
    complete(step, req, 'script', { ok: false, error: 'script failed', line: 2, source: 'throw 1' });
    const end = step('end', { req });
    assert.deepEqual(types(end), req === 1 ? ['append', 'model'] : ['append']);
    assert.equal(end[0].calls[0].result.line, 2);
  }
  step('ask');
  call(step, 3, 'script', 'run', { code: 'sg.mark("L17")' });
  const result = complete(step, 3, 'script', { ops: [{ name: 'mark', arguments: op }] });
  assert.deepEqual(types(result), ['apply']);
  assert.equal(result[0].id, '@script/0');
  assert.equal(result[0].batch, 'script');
  assert.deepEqual(step('end', { req: 3 }), []);
  const end = complete(step, 3, '@script/0');
  assert.deepEqual(types(end), ['append']);
  assert.deepEqual(end[0].calls.map(({ id, result }) => [id, result.ok]), [['script', true]]);
});

test('an interrupted script batch retains its identity when only one apply still lacks a receipt', () => {
  const { step } = session();
  step('ask');
  call(step, 1, 'batch', 'run', { code: 'sg.mark("L17"); sg.mark("L18")' });
  const creates = complete(step, 1, 'batch', { ops: [
    { name: 'mark', arguments: op },
    { name: 'mark', arguments: { target: 'L18' } },
  ] });
  complete(step, 1, creates[0].id);
  assert.deepEqual(step('restart'), [creates[1]]);
  assert.equal(creates[1].batch, creates[0].batch);
});

test('script operations are discarded on exceptions and values use the QuickJS wire format', () => {
  const script = () => vm.runInNewContext(read('script.js'));
  const input = { page: { lines: [{ id: 'L17', tex: 'n' }] }, seed: 123 };
  const good = script()({ ...input, code: 'sg.mark("L17"); return [sg.tex("L17"), 7n, Infinity, sg.math.integrate(x => x*x, 0, 1)]' });
  assert.equal(good.ok, true);
  assert.equal(good.more, true);
  assert.equal(good.ops[0].name, 'mark');
  assert.equal(good.value[1].$int, '7');
  assert.equal(good.value[2].$num, 'Infinity');
  assert.ok(Math.abs(good.value[3] - 1 / 3) < 1e-12);
  const bad = script()({ ...input, code: 'sg.mark("L17");\nthrow new Error("bad")' });
  assert.equal(bad.ok, false);
  assert.equal(bad.error, 'bad');
  assert.equal(bad.line, 2);
  assert.equal(bad.ops, undefined);
  assert.equal(script()({ ...input, code: 'return Math.random()' }).value, script()({ ...input, code: 'return Math.random()' }).value);
});
