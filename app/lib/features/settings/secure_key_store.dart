import 'package:flutter_secure_storage/flutter_secure_storage.dart';

/// Stores the AI key in the platform keystore (Android Keystore / DPAPI).
///
/// The key is never written to the vault, to SharedPreferences, to logs or to
/// settings exports. Callers receive it only when building a request.
class SecureKeyStore {
  SecureKeyStore({FlutterSecureStorage? storage})
    : _storage =
          storage ?? const FlutterSecureStorage(aOptions: AndroidOptions());

  final FlutterSecureStorage _storage;
  static const _keyName = 'sgline.ai.key';

  Future<String?> read() async {
    try {
      return await _storage.read(key: _keyName);
    } on Exception {
      // A locked/rotated keystore must degrade to "no key", never crash.
      return null;
    }
  }

  Future<void> write(String value) async {
    if (value.trim().isEmpty) {
      await clear();
      return;
    }
    await _storage.write(key: _keyName, value: value.trim());
  }

  Future<void> clear() async {
    try {
      await _storage.delete(key: _keyName);
    } on Exception {
      // ignore
    }
  }

  Future<bool> hasKey() async {
    final value = await read();
    return value != null && value.isNotEmpty;
  }
}
