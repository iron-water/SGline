import 'dart:convert';
import 'dart:isolate';
import 'dart:typed_data';

import '../model/page.dart';
import '../model/stroke.dart';

class InkFormatException implements Exception {
  InkFormatException(this.message, [this.path]);

  final String message;
  final String? path;

  @override
  String toString() =>
      'InkFormatException${path == null ? '' : ' ($path)'}: $message';
}

/// Encodes/decodes the ink sidecar (see `docs/format.md`).
class InkCodec {
  static const int currentVersion = 1;

  // Keep tiny saves cheap, but never format a dense sheet's nested, indented
  // point arrays (or convert that string to UTF-8) on the Flutter UI isolate.
  static const _inlinePoints = 1536;
  static const _inlineChars = 64 * 1024;

  static Future<Uint8List> encodeForDisk(NotePage page) async {
    var points = 0;
    for (final stroke in page.strokes) {
      points += stroke.points.length;
      if (points >= _inlinePoints) return Isolate.run(() => _encodeBytes(page));
    }
    return _encodeBytes(page);
  }

  static Uint8List _encodeBytes(NotePage page) => utf8.encode(encode(page));

  static Future<NotePage> decodeForDisk(
    String text,
    NotePage page,
    String path,
  ) async {
    NotePage parse() => decode(
      text,
      pageId: page.id,
      width: page.width,
      height: page.height,
      path: path,
      paper: page.paper,
    );
    return text.length < _inlineChars ? parse() : Isolate.run(parse);
  }

  /// Library refresh only needs the top-level count, not InkPoint objects.
  static Future<int> storedStrokeCount(String text) async {
    int count() {
      final json = jsonDecode(text);
      return json is Map && json['strokes'] is List
          ? (json['strokes'] as List).length
          : 0;
    }

    return text.length < _inlineChars ? count() : Isolate.run(count);
  }

  /// Rounds to 2 decimals so files stay diff-friendly without visible loss.
  static double _r(double v) {
    final r = (v * 100).roundToDouble() / 100;
    return r == 0 ? 0 : r; // normalise -0
  }

  static String encode(NotePage page) {
    final json = <String, Object?>{
      'v': currentVersion,
      'page': page.id,
      'size': [_r(page.width), _r(page.height)],
      'strokes': [
        for (final s in page.strokes)
          {
            'id': s.id,
            'brush': s.brush.name,
            'color': s.color,
            'w': _r(s.style.size),
            'opts': s.style.toJson(),
            'pts': [
              for (final p in s.points)
                if (p.tilt >= 0)
                  [_r(p.x), _r(p.y), _r(p.pressure), _r(p.tilt)]
                else
                  [_r(p.x), _r(p.y), _r(p.pressure)],
            ],
          },
      ],
    };
    return const JsonEncoder.withIndent('  ').convert(json);
  }

  /// Decodes a sidecar. [pageId] and page size come from the note frontmatter,
  /// which is authoritative; a mismatch in the sidecar is tolerated.
  static NotePage decode(
    String source, {
    required String pageId,
    required double width,
    required double height,
    String? path,
    PaperKind paper = PaperKind.dot,
  }) {
    final Object? raw;
    try {
      raw = jsonDecode(source);
    } on FormatException catch (e) {
      throw InkFormatException('invalid JSON: ${e.message}', path);
    }
    if (raw is! Map) throw InkFormatException('root is not an object', path);
    final version = raw['v'];
    if (version is! int || version < 1) {
      throw InkFormatException('missing or invalid version', path);
    }
    if (version > currentVersion) {
      throw InkFormatException(
        'file was written by a newer app version (v$version > v$currentVersion)',
        path,
      );
    }
    final rawStrokes = raw['strokes'];
    if (rawStrokes is! List) {
      throw InkFormatException('strokes is not a list', path);
    }

    final strokes = <InkStroke>[];
    for (var i = 0; i < rawStrokes.length; i++) {
      final parsed = _stroke(rawStrokes[i], '$path:strokes[$i]');
      if (parsed != null) strokes.add(parsed);
    }
    return NotePage(
      id: pageId,
      strokes: strokes,
      paper: paper,
      width: width,
      height: height,
      inkPath: path,
    );
  }

  static InkStroke? _stroke(Object? json, String where) {
    if (json is! Map) {
      throw InkFormatException('stroke is not an object', where);
    }
    final id = json['id'];
    if (id is! String || id.isEmpty) {
      throw InkFormatException('stroke has no id', where);
    }
    final pts = json['pts'];
    if (pts is! List || pts.isEmpty) return null; // empty strokes are dropped
    final width = (json['w'] as num?)?.toDouble() ?? 3.2;
    final points = <InkPoint>[];
    for (final p in pts) {
      if (p is! List || p.length < 2) {
        throw InkFormatException('point is not [x, y, pressure]', where);
      }
      final x = (p[0] as num?)?.toDouble();
      final y = (p[1] as num?)?.toDouble();
      if (x == null || y == null) {
        throw InkFormatException('point has non-numeric x/y', where);
      }
      final pressure = p.length > 2
          ? ((p[2] as num?)?.toDouble() ?? -1.0)
          : -1.0;
      final tilt = p.length > 3 ? ((p[3] as num?)?.toDouble() ?? -1.0) : -1.0;
      points.add(InkPoint(x, y, pressure, tilt));
    }
    final opts = json['opts'];
    return InkStroke(
      id: id,
      brush: BrushKind.fromName(json['brush'] as String? ?? 'pen'),
      color: json['color'] as String? ?? '#1B1A17',
      style: StrokeStyle.fromJson(
        opts is Map ? opts.cast<String, Object?>() : null,
        size: width,
      ),
      points: points,
    );
  }
}
