import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/stream_preview_buffer.dart';
import 'package:sgline/core/ai/transcript.dart';

void main() {
  testWidgets('identical paced stream reduces parsing work and keeps final text', (tester) async {
    final source = List.generate(120, (i) => 'Step $i: explanation.\n\n\$\$x=$i\$\$\n\n').join();
    var immediateUpdates = 0;
    var bufferedUpdates = 0;
    var immediateUs = 0;
    var bufferedUs = 0;
    var finalText = '';
    void parse(String text, bool buffered) {
      final watch = Stopwatch()..start();
      TranscriptNormalizer.split(TranscriptNormalizer.clean(text, preserveProse: true));
      watch.stop();
      if (buffered) { bufferedUpdates++; bufferedUs += watch.elapsedMicroseconds; finalText = text; }
      else { immediateUpdates++; immediateUs += watch.elapsedMicroseconds; }
    }
    final buffer = StreamPreviewBuffer((text) => parse(text, true));
    for (var end = 12; end < source.length; end += 12) {
      final text = source.substring(0, end);
      parse(text, false); buffer.add(text);
      await tester.pump(const Duration(milliseconds: 2));
    }
    parse(source, false); buffer.add(source); buffer.flush(); buffer.dispose();
    expect(finalText, source);
    expect(bufferedUpdates, lessThan(immediateUpdates ~/ 10));
    // ignore: avoid_print
    print('STREAM_PARSE immediateUpdates=$immediateUpdates bufferedUpdates=$bufferedUpdates immediateUs=$immediateUs bufferedUs=$bufferedUs');
    // Wall-clock timings are evidence, not a flaky performance pass criterion or device-frame claim.
  });
}
