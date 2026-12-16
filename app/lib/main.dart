import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter/services.dart';

import 'app.dart';
import 'core/diagnostics/frame_probe.dart';
import 'features/settings/settings_controller.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  startFrameProbe();
  await SystemChrome.setPreferredOrientations([
    DeviceOrientation.portraitUp,
    DeviceOrientation.landscapeLeft,
    DeviceOrientation.landscapeRight,
  ]);
  await SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
  runApp(const ProviderScope(child: SglineBootstrap()));
}

/// Creates the default vault on first launch so the library is never empty and
/// settings can be edited before a folder is chosen.
class SglineBootstrap extends ConsumerWidget {
  const SglineBootstrap({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return const _VaultBootstrap(child: SglineApp());
  }
}

class _VaultBootstrap extends ConsumerStatefulWidget {
  const _VaultBootstrap({required this.child});

  final Widget child;

  @override
  ConsumerState<_VaultBootstrap> createState() => _VaultBootstrapState();
}

class _VaultBootstrapState extends ConsumerState<_VaultBootstrap> {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      try {
        await ref.read(settingsProvider.notifier).ensureVault();
      } on Exception {
        // The library screen surfaces the failure with an actionable message.
      }
    });
  }

  @override
  Widget build(BuildContext context) => widget.child;
}
