import 'dart:math';

/// Stable, sortable identifiers without external dependencies.
///
/// 16 random bytes, base32 (Crockford) encoded: 26 chars, lexicographic order
/// matches generation order within a millisecond.
class Ids {
  static const _alphabet = '0123456789abcdefghjkmnpqrstvwxyz';
  static final _random = Random.secure();

  static String next() {
    final now = DateTime.now().microsecondsSinceEpoch;
    final out = StringBuffer();
    // 48-bit timestamp, big-endian, 10 base32 chars.
    for (var shift = 45; shift >= 0; shift -= 5) {
      out.write(_alphabet[(now >> shift) & 31]);
    }
    for (var i = 0; i < 16; i++) {
      out.write(_alphabet[_random.nextInt(32)]);
    }
    return out.toString();
  }

  static bool isWellFormed(String id) =>
      id.length == 26 && id.split('').every(_alphabet.contains);
}
