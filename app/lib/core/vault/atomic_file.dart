import 'dart:convert';
import 'dart:io';

/// Writes files so that a crash or power loss can never leave a truncated note:
/// write to a sibling temp file, flush it, then rename over the target.
///
/// [dart:io] is used here on purpose; this file is the only part of `lib/core`
/// that touches the filesystem (kept out of model/format so those stay pure).
class AtomicFile {
  const AtomicFile._();
  static int _serial = 0;

  static File _temporary(File target) =>
      File('${target.path}.$pid.${_serial++}.tmp');

  static Future<void> writeString(File target, String contents) async {
    await target.parent.create(recursive: true);
    final temp = _temporary(target);
    final raf = await temp.open(mode: FileMode.write);
    try {
      await raf.writeString(contents);
      await raf.flush();
    } finally {
      await raf.close();
    }
    try {
      await temp.rename(target.path);
    } on FileSystemException {
      // Preserve the existing target rather than truncate it on failure.
      if (await temp.exists()) await temp.delete();
      rethrow;
    }
  }

  static Future<void> writeBytes(File target, List<int> bytes) async {
    await target.parent.create(recursive: true);
    final temp = _temporary(target);
    final raf = await temp.open(mode: FileMode.write);
    try {
      await raf.writeFrom(bytes);
      await raf.flush();
    } finally {
      await raf.close();
    }
    try {
      await temp.rename(target.path);
    } on FileSystemException {
      if (await temp.exists()) await temp.delete();
      rethrow;
    }
  }

  static Future<void> writeJson(File target, Object? json) =>
      writeString(target, const JsonEncoder.withIndent('  ').convert(json));
}
