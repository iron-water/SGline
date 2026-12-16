import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../../core/ai/ai_config.dart';
import '../../core/ai/pen_talk.dart';
import '../../core/model/page.dart';
import '../../core/vault/vault.dart';
import 'app_settings.dart';
import 'secure_key_store.dart';

const _prefsKey = 'sgline.settings.v1';

final prefsProvider = FutureProvider<SharedPreferences>((ref) async {
  return SharedPreferences.getInstance();
});

final settingsProvider = AsyncNotifierProvider<SettingsController, AppSettings>(
  SettingsController.new,
);

class SettingsController extends AsyncNotifier<AppSettings> {
  SharedPreferences? _prefs;

  @override
  Future<AppSettings> build() async {
    _prefs = await ref.watch(prefsProvider.future);
    return AppSettings.decode(_prefs!.getString(_prefsKey));
  }

  AppSettings get _current => state.value ?? const AppSettings();

  Future<void> _update(AppSettings next) async {
    state = AsyncData(next);
    await _prefs?.setString(_prefsKey, next.encode());
  }

  Future<void> setThemeMode(ThemeMode mode) =>
      _update(_current.copyWith(themeMode: mode));

  Future<void> setPenOnly(bool value) =>
      _update(_current.copyWith(penOnly: value));

  Future<void> setPaper(PaperKind paper) =>
      _update(_current.copyWith(defaultPaper: paper));

  Future<void> setPaperTone(String tone) =>
      _update(_current.copyWith(paperTone: tone));

  Future<void> setReduceMotion(bool value) =>
      _update(_current.copyWith(reduceMotion: value));

  Future<void> setShowCanvasGuides(bool value) =>
      _update(_current.copyWith(showCanvasGuides: value));

  Future<void> setDockPosition(String position) =>
      _update(_current.copyWith(dockPosition: position));

  Future<void> setDockCollapsed(bool collapsed) =>
      _update(_current.copyWith(dockCollapsed: collapsed));

  Future<void> completeOnboarding() =>
      _update(_current.copyWith(onboardingDone: true));

  Future<void> setLastNote(String? path) => _update(
    path == null
        ? _current.copyWith(clearLastNote: true)
        : _current.copyWith(lastNotePath: path),
  );

  Future<void> updateAi(AiConfig config) =>
      _update(_current.copyWith(ai: config));

  Future<void> setPenTalkMode(PenTalkMode mode) =>
      _update(_current.copyWith(penTalkMode: mode));

  Future<void> setPenTalkDetail(PenTalkDetail detail) =>
      _update(_current.copyWith(penTalkDetail: detail));

  Future<void> setPenTalkLanguage(PenTalkLanguage language) =>
      _update(_current.copyWith(penTalkLanguage: language));

  Future<void> setVault(String path) => _update(
    _current.copyWith(vaultPath: path).copyWith(onboardingDone: true),
  );

  /// Default vault lives under app documents so no storage permission is needed.
  Future<String> ensureVault({String name = 'SGline'}) async {
    final existing = _current.vaultPath;
    if (existing != null && await Directory(existing).exists()) return existing;
    final docs = await getApplicationDocumentsDirectory();
    final root = Directory(p.join(docs.path, name));
    await Vault.create(root, name: name);
    await setVault(root.path);
    return root.path;
  }
}

/// The open vault, derived from settings.
final vaultProvider = FutureProvider<Vault?>((ref) async {
  final settings = await ref.watch(settingsProvider.future);
  final path = settings.vaultPath;
  if (path == null || path.isEmpty) return null;
  final dir = Directory(path);
  if (!await dir.exists()) return null;
  return Vault(dir);
});

final secureKeyStoreProvider = Provider<SecureKeyStore>(
  (ref) => SecureKeyStore(),
);

/// Whether an API key is present, without exposing it.
final apiKeyPresentProvider = FutureProvider<bool>((ref) async {
  final store = ref.watch(secureKeyStoreProvider);
  final key = await store.read();
  return key != null && key.isNotEmpty;
});
