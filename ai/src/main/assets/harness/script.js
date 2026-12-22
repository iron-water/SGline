(function (input) {
  'use strict';
  const { code, page, seed } = input;

  const lines = Array.isArray(page.lines) ? page.lines : [];
  const objects = Array.isArray(page.objects) ? page.objects : [];
  const byId = new Map([...lines, ...objects].map((item) => [item.id, item]));
  const ops = [];
  let randomState = seed >>> 0;

  function random() {
    randomState = (randomState + 0x6D2B79F5) >>> 0;
    let mixed = Math.imul(randomState ^ (randomState >>> 15), randomState | 1);
    mixed ^= mixed + Math.imul(mixed ^ (mixed >>> 7), mixed | 61);
    return ((mixed ^ (mixed >>> 14)) >>> 0) / 4294967296;
  }

  function target(id) {
    if (typeof id !== 'string' || !id || (!byId.has(id) && !byId.has(id.split('.')[0]))) {
      throw new RangeError(`unknown target ${id}`);
    }
    return id;
  }

  function apply(name, args) {
    if (ops.length >= 40) throw new RangeError('more than 40 operations');
    if (args?.near !== undefined) target(args.near);
    ops.push({ name, arguments: args });
  }

  const nodes = [0.991455371120813, 0.949107912342759, 0.864864423359769, 0.741531185599394,
    0.586087235467691, 0.405845151377397, 0.207784955007898, 0];
  const kronrodWeights = [0.022935322010529, 0.063092092629979, 0.104790010322250, 0.140653259715525,
    0.169004726639267, 0.190350578064785, 0.204432940075298, 0.209482141084728];
  const gaussWeights = [0.129484966168870, 0.279705391489277, 0.381830050505119, 0.417959183673469];

  function integrate(f, lo, hi, tolerance = 1e-9, depth = 40) {
    const center = (lo + hi) / 2;
    const halfWidth = (hi - lo) / 2;
    let kronrod = 0;
    let gauss = 0;
    for (let i = 0; i < nodes.length; i++) {
      const offset = nodes[i] * halfWidth;
      const value = offset === 0 ? f(center) : f(center - offset) + f(center + offset);
      kronrod += value * kronrodWeights[i];
      if (i % 2) gauss += value * gaussWeights[(i - 1) / 2];
    }
    const estimate = kronrod * halfWidth;
    if (!Number.isFinite(estimate) || depth === 0 || Math.abs((kronrod - gauss) * halfWidth) <= tolerance) {
      return estimate;
    }
    return integrate(f, lo, center, tolerance / 2, depth - 1) + integrate(f, center, hi, tolerance / 2, depth - 1);
  }

  function differs(f, g, domain, { tries = 200, tol = 1e-6 } = {}) {
    const keys = Object.keys(domain);
    let usable = 0;
    for (let i = 0; i < tries; i++) {
      const args = keys.map((key) => {
        const values = domain[key];
        return values.ints ? values.ints[i % values.ints.length]
          : values[0] + (values[1] - values[0]) * random();
      });
      const left = f(...args), right = g(...args);
      if (!Number.isFinite(left) || !Number.isFinite(right)) continue;
      usable++;
      if (Math.abs(left - right) > tol * Math.max(1, Math.abs(left), Math.abs(right))) {
        return { at: Object.fromEntries(keys.map((key, j) => [key, args[j]])), left, right };
      }
    }
    if (!usable) throw new Error('no usable sample');
    return null;
  }

  function solve(f, lo, hi) {
    let left = f(lo), right = f(hi);
    if (!Number.isFinite(left) || !Number.isFinite(right) || left * right > 0) return null;
    if (!left) return lo;
    if (!right) return hi;
    for (let i = 0; i < 200; i++) {
      const mid = (lo + hi) / 2;
      const value = f(mid);
      if (!Number.isFinite(value)) return null;
      if (value === 0 || Math.abs(hi - lo) < 1e-13) return mid;
      if (left * value < 0) hi = mid;
      else {
        lo = mid;
        left = value;
      }
    }
    return (lo + hi) / 2;
  }

  Math.random = random;
  const math = Object.freeze({
    integrate, differs, solve,
    ints: (a, b) => ({ ints: Array.from({ length: b - a + 1 }, (_, i) => a + i) }),
    sample: (f, a, b, n = 240) => Array.from({ length: n + 1 }, (_, i) => {
      const x = a + (b - a) * i / n;
      return [x, f(x)];
    }),
  });
  const sg = Object.freeze({
    lines: () => lines.map((line) => ({ ...line })),
    tex: (id) => (byId.get(target(id)) ?? byId.get(id.split('.')[0])).tex ?? null,
    mark: (id, style = 'circle') => apply('mark', { target: target(id), style }),
    write: (args) => apply('write', args),
    plot: (args) => apply('plot', args),
    figure: (args) => apply('figure', args),
    mindmap: (args) => apply('mindmap', args),
    choice: (args) => apply('choice', args),
    fill: (args) => apply('fill', args),
    steps: (args) => apply('steps', args),
    component: (args) => apply('component', args),
    math,
  });

  try {
    const value = Function('sg', '"use strict";\n' + code)(sg);
    // Serialize once before returning so a bad result cannot deliver any operations.
    return JSON.parse(JSON.stringify({ ok: true, more: value !== undefined, value, ops }, (_, item) => {
      if (typeof item === 'bigint') return { $int: String(item) };
      if (typeof item === 'number' && !Number.isFinite(item)) return { $num: String(item) };
      return item;
    }));
  } catch (error) {
    const stack = String(error?.stack ?? '');
    const match = /(?:^|[\s(])(?:<input>|<anonymous>|<eval>):(\d+)/m.exec(stack);
    const line = match ? Number(match[1]) - 3 : null;
    return {
      ok: false, error: String(error?.message ?? error),
      ...(line > 0 && line <= code.split('\n').length ? { line, source: code.split('\n')[line - 1] } : {}),
    };
  }
})
