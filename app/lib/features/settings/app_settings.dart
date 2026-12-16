import 'dart:convert';

import 'package:flutter/material.dart';

import '../../core/ai/ai_config.dart';
import '../../core/ai/pen_talk.dart';
import '../../core/model/page.dart';

/// Persisted app preferences (non-secret). The API key lives in the keystore.
class AppSettings {
  const AppSettings({
    this.themeMode = ThemeMode.system,
    this.penOnly = true,
    this.vaultPath,
    this.defaultPaper = PaperKind.dot,
    this.paperTone = 'cream',
    this.ai = const AiConfig(),
    this.penTalkMode = PenTalkMode.solve,
    this.penTalkDetail = PenTalkDetail.concise,
    this.penTalkLanguage = PenTalkLanguage.auto,
    this.lastNotePath,
    this.reduceMotion = false,
    this.onboardingDone = false,
    this.preferSvgExport = false,
    this.showCanvasGuides = true,
    this.dockPosition = 'bottomRight',
    this.dockCollapsed = false,
  });

  final ThemeMode themeMode;
  final bool penOnly;

  /// Absolute path of the vault folder; null until chosen.
  final String? vaultPath;
  final PaperKind defaultPaper;
  final String paperTone;
  final AiConfig ai;

  /// Default reply style for live pen talk; explicit asks pick per turn.
  final PenTalkMode penTalkMode;
  final PenTalkDetail penTalkDetail;
  final PenTalkLanguage penTalkLanguage;
  final String? lastNotePath;
  final bool reduceMotion;
  final bool onboardingDone;
  final bool preferSvgExport;

  /// Faint A4 frames on the continuous canvas. Purely a reading aid.
  final bool showCanvasGuides;

  /// Where the primary dock floats: 'bottomRight' or 'topRight'.
  final String dockPosition;

  /// The dock can be folded to a small handle.
  final bool dockCollapsed;

  AppSettings copyWith({
    ThemeMode? themeMode,
    bool? penOnly,
    String? vaultPath,
    PaperKind? defaultPaper,
    String? paperTone,
    AiConfig? ai,
    PenTalkMode? penTalkMode,
    PenTalkDetail? penTalkDetail,
    PenTalkLanguage? penTalkLanguage,
    String? lastNotePath,
    bool? reduceMotion,
    bool? onboardingDone,
    bool? preferSvgExport,
    bool? showCanvasGuides,
    String? dockPosition,
    bool? dockCollapsed,
    bool clearLastNote = false,
  }) => AppSettings(
    themeMode: themeMode ?? this.themeMode,
    penOnly: penOnly ?? this.penOnly,
    vaultPath: vaultPath ?? this.vaultPath,
    defaultPaper: defaultPaper ?? this.defaultPaper,
    paperTone: paperTone ?? this.paperTone,
    ai: ai ?? this.ai,
    penTalkMode: penTalkMode ?? this.penTalkMode,
    penTalkDetail: penTalkDetail ?? this.penTalkDetail,
    penTalkLanguage: penTalkLanguage ?? this.penTalkLanguage,
    lastNotePath: clearLastNote ? null : (lastNotePath ?? this.lastNotePath),
    reduceMotion: reduceMotion ?? this.reduceMotion,
    onboardingDone: onboardingDone ?? this.onboardingDone,
    preferSvgExport: preferSvgExport ?? this.preferSvgExport,
    showCanvasGuides: showCanvasGuides ?? this.showCanvasGuides,
    dockPosition: dockPosition ?? this.dockPosition,
    dockCollapsed: dockCollapsed ?? this.dockCollapsed,
  );

  Map<String, Object?> toJson() => {
    'theme': themeMode.name,
    'penOnly': penOnly,
    'vault': vaultPath,
    'paper': defaultPaper.name,
    'tone': paperTone,
    'ai': ai.toJson(),
    'penTalkMode': penTalkMode.name,
    'penTalkDetail': penTalkDetail.name,
    'penTalkLanguage': penTalkLanguage.name,
    'lastNote': lastNotePath,
    'reduceMotion': reduceMotion,
    'onboarding': onboardingDone,
    'svg': preferSvgExport,
    'guides': showCanvasGuides,
    'dockPosition': dockPosition,
    'dockCollapsed': dockCollapsed,
  };

  static AppSettings fromJson(Map<String, Object?> json) {
    ThemeMode mode = ThemeMode.system;
    for (final m in ThemeMode.values) {
      if (m.name == json['theme']) mode = m;
    }
    PaperKind paper = PaperKind.dot;
    for (final p in PaperKind.values) {
      if (p.name == json['paper']) paper = p;
    }
    return AppSettings(
      themeMode: mode,
      penOnly: json['penOnly'] as bool? ?? true,
      vaultPath: json['vault'] as String?,
      defaultPaper: paper,
      paperTone: json['tone'] as String? ?? 'cream',
      ai: AiConfig.fromJson(json['ai']),
      penTalkMode: PenTalkMode.fromName(json['penTalkMode']),
      penTalkDetail: PenTalkDetail.fromName(json['penTalkDetail']),
      penTalkLanguage: PenTalkLanguage.fromName(json['penTalkLanguage']),
      lastNotePath: json['lastNote'] as String?,
      reduceMotion: json['reduceMotion'] as bool? ?? false,
      onboardingDone: json['onboarding'] as bool? ?? false,
      preferSvgExport: json['svg'] as bool? ?? false,
      showCanvasGuides: json['guides'] as bool? ?? true,
      dockPosition: json['dockPosition'] as String? ?? 'bottomRight',
      dockCollapsed: json['dockCollapsed'] as bool? ?? false,
    );
  }

  String encode() => jsonEncode(toJson());

  static AppSettings decode(String? raw) {
    if (raw == null || raw.isEmpty) return const AppSettings();
    try {
      final json = jsonDecode(raw);
      if (json is Map) return fromJson(json.cast<String, Object?>());
    } on FormatException {
      // fall through to defaults
    } on TypeError {
      // A malformed or old preference value must not prevent startup.
    }
    return const AppSettings();
  }
}
