import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/compute/js_sandbox.dart';

// Needs the native engine: Android builds it, Windows host tests need
// `tool\build_js_sandbox_host.cmd` (or SG_JS_LIB pointing at a build).
final _skip = JsSandbox.isAvailable
    ? false
    : 'QuickJS sandbox library not built; run tool\\build_js_sandbox_host.cmd';

JsResult run(String body, [Map<String, Object?> inputs = const {}]) =>
    JsSandbox.runSync(body, inputs: inputs);

void main() {
  group('QuickJS sandbox', skip: _skip, () {
    test('returns plot data computed from named inputs', () {
      final result = run('''
        const pts = [];
        for (let i = 0; i <= 4; i++) { const x = i - 2; pts.push([x, a * x * x]); }
        return { points: pts, vertex: [0, 0] };
      ''', {'a': 2});
      expect(result.ok, isTrue, reason: '$result');
      expect((result.value! as Map)['points'], [
        [-2, 8],
        [-1, 2],
        [0, 0],
        [1, 2],
        [2, 8],
      ]);
      expect(JsSandbox.engineVersion, isNotEmpty);
    });

    test('enumerates subgroups of Z12 by brute force', () {
      final result = run('''
        const subs = [];
        for (let mask = 1; mask < (1 << n); mask++) {
          if (!(mask & 1)) continue;
          let closed = true;
          for (let a = 0; a < n && closed; a++) if (mask >> a & 1)
            for (let b = 0; b < n; b++) if (mask >> b & 1 && !(mask >> ((a + b) % n) & 1)) { closed = false; break; }
          if (closed) subs.push([...Array(n).keys()].filter(i => mask >> i & 1));
        }
        return subs.map(s => s.length);
      ''', {'n': 12});
      expect(result.ok, isTrue, reason: '$result');
      expect(result.value, unorderedEquals([1, 2, 3, 4, 6, 12]));
    });

    test('script errors and syntax errors are reported, not thrown', () {
      final thrown = run('throw new Error("bad step")');
      expect(thrown.error, JsErrorKind.error);
      expect(thrown.message, contains('bad step'));
      final syntax = run('return (1 + ;');
      expect(syntax.error, JsErrorKind.error);
      expect(syntax.message, contains('SyntaxError'));
      final nothing = run('const x = 1;');
      expect(nothing.error, JsErrorKind.error);
    });

    test('an infinite loop stops at the deadline', () {
      final watch = Stopwatch()..start();
      final result = run('while (true) {}');
      expect(result.error, JsErrorKind.timeout);
      expect(watch.elapsedMilliseconds, lessThan(1000));
    });

    test('catastrophic regex backtracking stops at the deadline', () {
      final result = run(r"return /(a+)+$/.test('a'.repeat(40) + 'b');");
      expect(result.error, JsErrorKind.timeout);
    });

    test('memory bombs hit the memory cap', () {
      expect(
        run('const a = []; while (true) a.push(new Array(1e5).fill(1));').error,
        JsErrorKind.memory,
      );
      expect(run("return 'x'.repeat(1 << 28).length;").error, JsErrorKind.memory);
    });

    test('deep recursion hits the stack cap', () {
      expect(
        run('function f(n) { return f(n + 1) + 1; } return f(0);').error,
        JsErrorKind.stack,
      );
    });

    test('oversized results are rejected', () {
      final result = run("return 'y'.repeat(300 * 1024);");
      expect(result.error, JsErrorKind.output);
    });

    test('no host APIs exist and runs share no state', () {
      final result = run('''
        return ['require', 'process', 'fetch', 'XMLHttpRequest', 'std', 'os',
          'setTimeout', 'setInterval', 'Date', 'Promise', 'Proxy', 'WeakRef',
          'Atomics', 'SharedArrayBuffer', 'print', 'console', 'scriptArgs',
          'import'].filter(n => typeof globalThis[n] !== 'undefined');
      ''');
      expect(result.value, isEmpty, reason: '$result');
      expect(run('globalThis.leak = 1; return 1;').ok, isTrue);
      expect(run('return typeof leak;').value, 'undefined');
    });

    test('a body cannot close the wrapper and run outside it', () {
      final result = run('}); globalThis.escaped = 1; (function() {');
      expect(result.error, JsErrorKind.error);
      expect(run('return typeof escaped;').value, 'undefined');
    });

    test('bad inputs are rejected before anything runs', () {
      expect(run('return 1', {'not valid': 1}).error, JsErrorKind.invalid);
      expect(run('return 1', {'this': 1}).error, JsErrorKind.invalid);
      expect(run('return 1', {'x': Object()}).error, JsErrorKind.invalid);
      expect(run('x' * (40 << 10)).error, JsErrorKind.invalid);
    });

    test('unicode survives the round trip', () {
      final result = run(r"return label + ' → ∑ ' + '群';", {'label': 'Z₆'});
      expect(result.value, 'Z₆ → ∑ 群');
    });
  });

  group('background worker', skip: _skip, () {
    test('runs off the calling isolate and caches identical requests', () async {
      final sandbox = JsSandbox();
      addTearDown(sandbox.dispose);
      // The UI isolate keeps ticking while a script spins for its full budget.
      var ticks = 0;
      final timer = Timer.periodic(
        const Duration(milliseconds: 10),
        (_) => ticks++,
      );
      final spin = await sandbox.run('while (true) {}');
      timer.cancel();
      expect(spin.error, JsErrorKind.timeout);
      expect(ticks, greaterThan(5));

      final first = await sandbox.run('return a * 2;', inputs: {'a': 21});
      final again = await sandbox.run('return a * 2;', inputs: {'a': 21});
      final other = await sandbox.run('return a * 2;', inputs: {'a': 4});
      expect([first.value, again.value, other.value], [42, 42, 8]);
      expect(sandbox.executions, 3); // spin, a=21, a=4
    });

    test('requests are answered in order with their own results', () async {
      final sandbox = JsSandbox();
      addTearDown(sandbox.dispose);
      final results = await Future.wait([
        for (var i = 0; i < 20; i++)
          sandbox.run('return i * i;', inputs: {'i': i}),
      ]);
      expect([for (final r in results) r.value], [
        for (var i = 0; i < 20; i++) i * i,
      ]);
    });
  });
}
