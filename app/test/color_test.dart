import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/ink/geometry/stroke_outline.dart';

void main() {
  test('dark paper lightens near-black ink', () {
    final light = parseColor('#1B1A17');
    final dark = parseColor('#1B1A17', paperLuminance: 0.1);
    expect(light.computeLuminance(), lessThan(0.1));
    expect(dark.computeLuminance(), greaterThan(0.6));
  });
}
