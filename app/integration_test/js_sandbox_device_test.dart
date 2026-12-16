// On-device check of the QuickJS sandbox: the host suite, plus latency.
// flutter test integration_test/js_sandbox_device_test.dart -d <serial>
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:sgline/core/compute/js_sandbox.dart';

import '../test/js_sandbox_test.dart' as host_suite;

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  test('native engine loads from the APK', () {
    expect(JsSandbox.isAvailable, isTrue);
    // ignore: avoid_print
    print('SG_JS engine ${JsSandbox.engineVersion}');
  });

  host_suite.main();

  test('slider-sized runs stay well inside one 90 Hz frame', () async {
    final sandbox = JsSandbox(cacheSize: 0);
    addTearDown(sandbox.dispose);
    const body = '''
      const pts = [];
      for (let x = -3; x <= 3; x += 0.01) pts.push([x, a * x * x]);
      return pts;
    ''';
    await sandbox.run(body, inputs: {'a': 0}); // worker start-up
    final times = <int>[];
    for (var i = 1; i <= 60; i++) {
      final watch = Stopwatch()..start();
      final result = await sandbox.run(body, inputs: {'a': i / 20});
      times.add(watch.elapsedMicroseconds);
      expect(result.ok, isTrue);
    }
    times.sort();
    final p50 = times[30] / 1000, p90 = times[54] / 1000;
    // ignore: avoid_print
    print('SG_JS 601-point plot round trip p50=${p50}ms p90=${p90}ms');
    expect(p90, lessThan(11));
  });
}
