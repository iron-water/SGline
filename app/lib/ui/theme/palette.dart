import 'package:flutter/material.dart';

/// "Ink & Vellum": warm paper, near-black ink, vermilion accent, deep teal
/// secondary. Deliberately not Material blue.
abstract final class Palette {
  static const paper = Color(0xFFF6F1E7);
  static const paperRaised = Color(0xFFFBF8F1);
  static const ink = Color(0xFF1B1A17);
  static const inkSoft = Color(0xFF5A564D);
  static const vermilion = Color(0xFFC4553B);
  static const teal = Color(0xFF2F5D62);
  static const amber = Color(0xFFF2C14E);
  static const hairline = Color(0xFFDED6C6);

  static const night = Color(0xFF121316);
  static const nightRaised = Color(0xFF1B1C21);
  static const nightInk = Color(0xFFE8E2D6);
  static const nightInkSoft = Color(0xFFA29C90);
  static const nightHairline = Color(0xFF2C2D33);
  static const nightVermilion = Color(0xFFE07A5F);
  static const nightTeal = Color(0xFF7FB0B4);

  /// Paper tones, independent of the app theme so a note keeps its look.
  static const paperTones = <String, Color>{
    'white': Color(0xFFFFFFFF),
    'cream': Color(0xFFFBF8F1),
    'slate': Color(0xFF1E2024),
  };

  static const paperGridColors = <String, Color>{
    'white': Color(0xFFDCDCE0),
    'cream': Color(0xFFE2DAC9),
    'slate': Color(0xFF33363C),
  };
}

ThemeData buildLightTheme() {
  const scheme = ColorScheme(
    brightness: Brightness.light,
    primary: Palette.vermilion,
    onPrimary: Colors.white,
    primaryContainer: Color(0xFFF6DDD5),
    onPrimaryContainer: Color(0xFF4A1B10),
    secondary: Palette.teal,
    onSecondary: Colors.white,
    secondaryContainer: Color(0xFFD8E6E4),
    onSecondaryContainer: Color(0xFF133033),
    tertiary: Color(0xFF8A6A18),
    onTertiary: Colors.white,
    error: Color(0xFFB3261E),
    onError: Colors.white,
    surface: Palette.paper,
    onSurface: Palette.ink,
    surfaceContainerHighest: Color(0xFFEDE5D8),
    onSurfaceVariant: Palette.inkSoft,
    outline: Color(0xFFB8AE9C),
    outlineVariant: Palette.hairline,
    shadow: Color(0x33120F0A),
    scrim: Color(0x66000000),
    inverseSurface: Palette.ink,
    onInverseSurface: Palette.paper,
    inversePrimary: Color(0xFFF0A18C),
  );
  return _theme(scheme, Palette.paperRaised);
}

ThemeData buildDarkTheme() {
  const scheme = ColorScheme(
    brightness: Brightness.dark,
    primary: Palette.nightVermilion,
    onPrimary: Color(0xFF3A1006),
    primaryContainer: Color(0xFF52251A),
    onPrimaryContainer: Color(0xFFFFDAD0),
    secondary: Palette.nightTeal,
    onSecondary: Color(0xFF08292C),
    secondaryContainer: Color(0xFF1D4043),
    onSecondaryContainer: Color(0xFFCDE9EA),
    tertiary: Color(0xFFE3C878),
    onTertiary: Color(0xFF3B2E00),
    error: Color(0xFFFFB4AB),
    onError: Color(0xFF690005),
    surface: Palette.night,
    onSurface: Palette.nightInk,
    surfaceContainerHighest: Color(0xFF26272D),
    onSurfaceVariant: Palette.nightInkSoft,
    outline: Color(0xFF5A5B61),
    outlineVariant: Palette.nightHairline,
    shadow: Color(0xCC000000),
    scrim: Color(0x99000000),
    inverseSurface: Palette.nightInk,
    onInverseSurface: Palette.night,
    inversePrimary: Palette.vermilion,
  );
  return _theme(scheme, Palette.nightRaised);
}

ThemeData _theme(ColorScheme scheme, Color raised) {
  final base = ThemeData(
    colorScheme: scheme,
    useMaterial3: true,
    brightness: scheme.brightness,
    visualDensity: VisualDensity.standard,
  );
  final text = base.textTheme.apply(
    fontFamily: 'Inter',
    bodyColor: scheme.onSurface,
    displayColor: scheme.onSurface,
  );
  return base.copyWith(
    scaffoldBackgroundColor: scheme.surface,
    canvasColor: scheme.surface,
    dividerColor: scheme.outlineVariant,
    textTheme: text.copyWith(
      displaySmall: text.displaySmall?.copyWith(
        fontFamily: 'Fraunces',
        fontWeight: FontWeight.w600,
        letterSpacing: -0.5,
      ),
      headlineMedium: text.headlineMedium?.copyWith(
        fontFamily: 'Fraunces',
        fontWeight: FontWeight.w600,
        letterSpacing: -0.3,
      ),
      headlineSmall: text.headlineSmall?.copyWith(
        fontFamily: 'Fraunces',
        fontWeight: FontWeight.w600,
      ),
      titleLarge: text.titleLarge?.copyWith(
        fontFamily: 'Fraunces',
        fontWeight: FontWeight.w600,
      ),
      titleMedium: text.titleMedium?.copyWith(fontWeight: FontWeight.w600),
      labelLarge: text.labelLarge?.copyWith(
        fontWeight: FontWeight.w600,
        letterSpacing: 0.1,
      ),
      bodyMedium: text.bodyMedium?.copyWith(height: 1.45),
    ),
    appBarTheme: AppBarTheme(
      backgroundColor: scheme.surface,
      surfaceTintColor: Colors.transparent,
      elevation: 0,
      scrolledUnderElevation: 0,
      centerTitle: false,
      titleTextStyle: TextStyle(
        fontFamily: 'Fraunces',
        fontWeight: FontWeight.w600,
        fontSize: 20,
        color: scheme.onSurface,
      ),
    ),
    cardTheme: CardThemeData(
      color: raised,
      elevation: 0,
      margin: EdgeInsets.zero,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(14),
        side: BorderSide(color: scheme.outlineVariant),
      ),
    ),
    inputDecorationTheme: InputDecorationTheme(
      filled: true,
      fillColor: raised,
      contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
      border: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: BorderSide(color: scheme.outlineVariant),
      ),
      enabledBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: BorderSide(color: scheme.outlineVariant),
      ),
      focusedBorder: OutlineInputBorder(
        borderRadius: BorderRadius.circular(12),
        borderSide: BorderSide(color: scheme.primary, width: 1.6),
      ),
      hintStyle: TextStyle(
        color: scheme.onSurfaceVariant.withValues(alpha: 0.7),
      ),
    ),
    filledButtonTheme: FilledButtonThemeData(
      style: FilledButton.styleFrom(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
        padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 14),
        textStyle: const TextStyle(fontWeight: FontWeight.w600),
      ),
    ),
    textButtonTheme: TextButtonThemeData(
      style: TextButton.styleFrom(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
      ),
    ),
    chipTheme: base.chipTheme.copyWith(
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(8)),
      side: BorderSide(color: scheme.outlineVariant),
      backgroundColor: raised,
    ),
    bottomSheetTheme: BottomSheetThemeData(
      backgroundColor: raised,
      surfaceTintColor: Colors.transparent,
      shape: const RoundedRectangleBorder(
        borderRadius: BorderRadius.vertical(top: Radius.circular(22)),
      ),
    ),
    dialogTheme: DialogThemeData(
      backgroundColor: raised,
      surfaceTintColor: Colors.transparent,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
    ),
    snackBarTheme: SnackBarThemeData(
      behavior: SnackBarBehavior.floating,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
    ),
    listTileTheme: ListTileThemeData(
      iconColor: scheme.onSurfaceVariant,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
    ),
    splashFactory: InkSparkle.splashFactory,
    pageTransitionsTheme: const PageTransitionsTheme(
      builders: {
        TargetPlatform.android: PredictiveBackPageTransitionsBuilder(),
      },
    ),
  );
}
