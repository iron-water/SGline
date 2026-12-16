import 'package:flutter/material.dart';

import 'dart:convert';

import '../../l10n/app_localizations.dart';
import '../../core/ai/pen_talk_interaction.dart';
import 'math_block_view.dart';

/// An explicit text-only request; opening it never sends a request.
Future<String?> showPenTalkTextFollowUpDialog(BuildContext context) =>
    showDialog<String>(
      context: context,
      builder: (_) => const _TextFollowUpDialog(),
    );

class _TextFollowUpDialog extends StatefulWidget {
  const _TextFollowUpDialog();
  @override
  State<_TextFollowUpDialog> createState() => _TextFollowUpDialogState();
}

class _TextFollowUpDialogState extends State<_TextFollowUpDialog> {
  final input = TextEditingController();
  @override
  void dispose() {
    input.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    return AlertDialog(
      title: Text(l10n.penTalkTextFollowUp),
      content: SizedBox(
        width: 440,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(l10n.penTalkTextOnly),
              const SizedBox(height: 16),
              TextField(
                key: const ValueKey('pen-talk-text-question'),
                controller: input,
                autofocus: true,
                minLines: 2,
                maxLines: 6,
                maxLength: 2000,
                decoration: InputDecoration(
                  labelText: l10n.penTalkTextQuestion,
                ),
                onChanged: (_) => setState(() {}),
              ),
            ],
          ),
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: Text(l10n.cancel),
        ),
        FilledButton(
          key: const ValueKey('pen-talk-text-send'),
          onPressed: input.text.trim().isEmpty
              ? null
              : () => Navigator.pop(context, input.text.trim()),
          child: Text(l10n.penTalkTextSend),
        ),
      ],
    );
  }
}

/// Local answer checking only; choosing an option does not send notes or spend tokens.
class PenTalkInteractionView extends StatefulWidget {
  const PenTalkInteractionView({
    super.key,
    required this.interaction,
    this.storageId,
  });
  final PenTalkInteraction interaction;

  /// Unique to the note, page and block. State is in-memory for this route
  /// only; it is never written to the note or sent to the model.
  final Object? storageId;
  @override
  State<PenTalkInteractionView> createState() => _PenTalkInteractionViewState();
}

class _PenTalkInteractionViewState extends State<PenTalkInteractionView> {
  int? selected;
  bool checked = false;
  bool _loaded = false;

  String get _fingerprint => jsonEncode(widget.interaction.toJson());

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    if (!_loaded) {
      _loaded = true;
      _restore();
    }
  }

  void _restore() {
    final id = widget.storageId;
    if (id == null) return;
    final saved = PageStorage.maybeOf(context)
        ?.readState(context, identifier: id);
    if (saved is! (String, int?, bool) || saved.$1 != _fingerprint) return;
    final choice = saved.$2;
    if (choice != null &&
        (choice < 0 || choice >= widget.interaction.choices.length)) {
      return;
    }
    selected = choice;
    checked = choice != null && saved.$3;
  }

  void _save() {
    final id = widget.storageId;
    if (id == null) return;
    PageStorage.maybeOf(
      context,
    )?.writeState(context, (_fingerprint, selected, checked), identifier: id);
  }

  @override
  void didUpdateWidget(covariant PenTalkInteractionView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.storageId != widget.storageId ||
        jsonEncode(oldWidget.interaction.toJson()) != _fingerprint) {
      selected = null;
      checked = false;
      if (oldWidget.storageId != widget.storageId) {
        _restore();
      } else {
        _save();
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final data = widget.interaction;
    final correct = selected == data.correctIndex;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      mainAxisSize: MainAxisSize.min,
      children: [
        RichNoteText(markdown: data.question, fontSize: 16),
        const SizedBox(height: 8),
        for (var i = 0; i < data.choices.length; i++)
          Padding(
            padding: const EdgeInsets.only(bottom: 6),
            child: OutlinedButton(
              key: ValueKey('self-test-choice-$i'),
              onPressed: checked
                  ? null
                  : () => setState(() {
                      selected = i;
                      _save();
                    }),
              style: OutlinedButton.styleFrom(
                alignment: Alignment.centerLeft,
                minimumSize: const Size(40, 44),
                backgroundColor: selected == i
                    ? Theme.of(context).colorScheme.secondaryContainer
                    : null,
              ),
              child: Row(
                children: [
                  Icon(
                    selected == i
                        ? Icons.radio_button_checked
                        : Icons.radio_button_unchecked,
                    size: 18,
                  ),
                  const SizedBox(width: 10),
                  Expanded(child: Text(data.choices[i])),
                ],
              ),
            ),
          ),
        if (!checked)
          Align(
            alignment: Alignment.centerLeft,
            child: TextButton(
              key: const ValueKey('self-test-check'),
              onPressed: selected == null
                  ? null
                  : () => setState(() {
                      checked = true;
                      _save();
                    }),
              child: Text(l10n.penInteractionCheck),
            ),
          ),
        if (checked) ...[
          Text(
            correct ? l10n.penInteractionMatch : l10n.penInteractionMismatch,
            style: Theme.of(context).textTheme.titleSmall,
          ),
          if (data.explanation.isNotEmpty)
            RichNoteText(markdown: data.explanation, fontSize: 15),
          TextButton(
            key: const ValueKey('self-test-retry'),
            onPressed: () => setState(() {
              selected = null;
              checked = false;
              _save();
            }),
            child: Text(l10n.penInteractionRetry),
          ),
        ],
      ],
    );
  }
}
