import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import 'features/editor/canvas_page.dart';
import 'features/settings/settings_controller.dart';
import 'features/settings/settings_screen.dart';
import 'l10n/app_localizations.dart';
import 'ui/theme/palette.dart';

/// Finite-A4 handwritten math notebook and pen-talk editor.
final _router = GoRouter(
  initialLocation: '/canvas',
  routes: [
    GoRoute(
      path: '/canvas',
      builder: (context, state) => const Scaffold(body: CanvasPage()),
    ),
    GoRoute(path: '/', redirect: (context, state) => '/canvas'),
    GoRoute(
      path: '/settings',
      builder: (context, state) => const SettingsScreen(),
    ),
  ],
);

class SglineApp extends ConsumerWidget {
  const SglineApp({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settings = ref.watch(settingsProvider).value;
    return MaterialApp.router(
      title: 'SGline',
      debugShowCheckedModeBanner: false,
      theme: buildLightTheme(),
      darkTheme: buildDarkTheme(),
      themeMode: settings?.themeMode ?? ThemeMode.system,
      routerConfig: _router,
      localizationsDelegates: const [
        AppLocalizations.delegate,
        GlobalMaterialLocalizations.delegate,
        GlobalWidgetsLocalizations.delegate,
        GlobalCupertinoLocalizations.delegate,
      ],
      supportedLocales: AppLocalizations.supportedLocales,
      builder: (context, child) {
        final reduce = settings?.reduceMotion ?? false;
        final media = MediaQuery.of(context);
        return MediaQuery(
          data: reduce ? media.copyWith(disableAnimations: true) : media,
          child: child ?? const SizedBox.shrink(),
        );
      },
    );
  }
}
