import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/stream_preview_buffer.dart';

void main() {
  testWidgets(
    '400 paced deltas require fewer visual rebuilds without changing the last value',
    (tester) async {
      final values = <String>[];
      final buffer = StreamPreviewBuffer(values.add);
      for (var i = 0; i < 400; i++) {
        buffer.add('prefix-$i');
        await tester.pump(const Duration(milliseconds: 2));
      }
      buffer.flush();
      expect(values.length, lessThanOrEqualTo(12));
      expect(values.last, 'prefix-399');
      buffer.dispose();
    },
  );
  testWidgets('coalesces updates and preserves the latest complete value', (
    tester,
  ) async {
    final values = <String>[];
    final buffer = StreamPreviewBuffer(values.add);
    for (var i = 1; i <= 100; i++) {
      buffer.add('answer $i');
    }
    expect(values, isEmpty);
    await tester.pump(const Duration(milliseconds: 80));
    expect(values, ['answer 100']);
    buffer.add('final answer');
    buffer.flush();
    expect(values.last, 'final answer');
    buffer.dispose();
  });
  testWidgets('clear and disposal cannot resurrect an old reply', (
    tester,
  ) async {
    final values = <String>[];
    final buffer = StreamPreviewBuffer(values.add);
    buffer.add('old');
    buffer.clear();
    await tester.pump(const Duration(milliseconds: 100));
    expect(values, isEmpty);
    buffer.add('new');
    buffer.dispose();
    await tester.pump(const Duration(milliseconds: 100));
    buffer.add('disposed');
    expect(values, isEmpty);
  });
}
