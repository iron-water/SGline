import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/model/block.dart';
import 'package:sgline/features/editor/canvas_block_overlay.dart';
import 'package:sgline/l10n/app_localizations.dart';

void main() {
  for (final (metadata, label) in [
    ({'stopped': true}, 'Last reply stopped'),
    ({'interrupted': true}, 'Reply interrupted; the partial answer was saved.'),
    (<String, Object?>{}, null),
  ]) {
    testWidgets('persisted answer status $metadata', (tester) async {
      final block = TextBlock(
        id: 'answer',
        page: 1,
        rect: const BlockRect(0, 0, 400, 80),
        markdown: 'Partial answer',
        extra: {
          'role': 'assistant',
          'source': 'pen-talk',
          'turnStart': true,
          ...metadata,
        },
      );
      await tester.pumpWidget(
        MaterialApp(
          locale: const Locale('en'),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: Scaffold(
            body: BlockOverlay(block: block, isDark: false, onTap: () {}),
          ),
        ),
      );
      expect(
        find.text('Last reply stopped'),
        label == 'Last reply stopped' ? findsOneWidget : findsNothing,
      );
      expect(
        find.text('Reply interrupted; the partial answer was saved.'),
        label == 'Reply interrupted; the partial answer was saved.'
            ? findsOneWidget
            : findsNothing,
      );
    });
  }
}
