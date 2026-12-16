import 'package:flutter/material.dart';

import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import 'math_block_view.dart';

/// Text/markdown editor with inline-math preview and insertion helpers.
class TextEditSheet extends StatefulWidget {
  const TextEditSheet({super.key, required this.initialMarkdown});

  final String initialMarkdown;

  static Future<String?> show(
    BuildContext context, {
    required String initialMarkdown,
  }) => showModalBottomSheet<String>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    builder: (_) => TextEditSheet(initialMarkdown: initialMarkdown),
  );

  @override
  State<TextEditSheet> createState() => _TextEditSheetState();
}

class _TextEditSheetState extends State<TextEditSheet> {
  late final TextEditingController _controller = TextEditingController(
    text: widget.initialMarkdown,
  );
  final FocusNode _focus = FocusNode();
  bool _preview = false;

  @override
  void initState() {
    super.initState();
    _controller.addListener(_onChanged);
    WidgetsBinding.instance.addPostFrameCallback((_) => _focus.requestFocus());
  }

  @override
  void dispose() {
    _controller.removeListener(_onChanged);
    _controller.dispose();
    _focus.dispose();
    super.dispose();
  }

  void _onChanged() => setState(() {});

  void _wrapSelection(String left, String right) {
    final selection = _controller.selection;
    final text = _controller.text;
    final start = selection.isValid ? selection.start : text.length;
    final end = selection.isValid ? selection.end : text.length;
    final chosen = text.substring(start, end);
    final next = text.replaceRange(start, end, '$left$chosen$right');
    _controller.value = TextEditingValue(
      text: next,
      selection: TextSelection.collapsed(
        offset: start + left.length + chosen.length + right.length,
      ),
    );
    _focus.requestFocus();
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final scheme = Theme.of(context).colorScheme;
    final bottomInset = MediaQuery.viewInsetsOf(context).bottom;
    return Padding(
      padding: EdgeInsets.only(bottom: bottomInset),
      child: DraggableScrollableSheet(
        expand: false,
        initialChildSize: 0.66,
        minChildSize: 0.4,
        maxChildSize: 0.95,
        builder: (context, scrollController) => Column(
          children: [
            const SizedBox(height: 10),
            Container(
              width: 36,
              height: 4,
              decoration: BoxDecoration(
                color: scheme.outlineVariant,
                borderRadius: BorderRadius.circular(2),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 12, 12, 4),
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      l10n.textTool,
                      style: Theme.of(context).textTheme.titleMedium,
                    ),
                  ),
                  IconButton(
                    tooltip: l10n.preview,
                    icon: Icon(_preview ? InkIcons.eye : InkIcons.eyeClosed),
                    onPressed: () => setState(() => _preview = !_preview),
                  ),
                  TextButton(
                    onPressed: () => Navigator.pop(context),
                    child: Text(l10n.cancel),
                  ),
                  const SizedBox(width: 4),
                  FilledButton(
                    onPressed: () =>
                        Navigator.pop(context, _controller.text.trimRight()),
                    child: Text(l10n.done),
                  ),
                ],
              ),
            ),
            Expanded(
              child: SingleChildScrollView(
                controller: scrollController,
                padding: const EdgeInsets.fromLTRB(20, 4, 20, 12),
                child: _preview
                    ? Container(
                        width: double.infinity,
                        constraints: const BoxConstraints(minHeight: 140),
                        padding: const EdgeInsets.all(14),
                        decoration: BoxDecoration(
                          color: scheme.surfaceContainerHighest.withValues(
                            alpha: 0.35,
                          ),
                          borderRadius: BorderRadius.circular(12),
                        ),
                        child: RichNoteText(
                          markdown: _controller.text,
                          fontSize: 16,
                          onEditMath: (latex) async {
                            final edited = await _editInline(latex);
                            if (edited != null) {
                              final text = _controller.text;
                              final index = text.indexOf('\$$latex\$');
                              if (index >= 0) {
                                _controller.text = text.replaceRange(
                                  index,
                                  index + latex.length + 2,
                                  '\$$edited\$',
                                );
                              }
                            }
                          },
                        ),
                      )
                    : TextField(
                        controller: _controller,
                        focusNode: _focus,
                        maxLines: null,
                        minLines: 8,
                        keyboardType: TextInputType.multiline,
                        style: const TextStyle(fontSize: 16, height: 1.5),
                        decoration: InputDecoration(hintText: l10n.textHint),
                      ),
              ),
            ),
            const Divider(height: 1),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
              child: Row(
                children: [
                  _tool('B', () => _wrapSelection('**', '**'), bold: true),
                  _tool('I', () => _wrapSelection('*', '*'), italic: true),
                  _tool('# ', () => _wrapSelection('\n# ', '')),
                  _tool('• ', () => _wrapSelection('\n- ', '')),
                  _tool(r'$x$', () => _wrapSelection(r'$', r'$')),
                  _tool(r'$$', () => _wrapSelection('\n\$\$\n', '\n\$\$\n')),
                  const SizedBox(width: 8),
                  Text(
                    l10n.textHint,
                    style: TextStyle(
                      fontSize: 12,
                      color: scheme.onSurfaceVariant,
                    ),
                  ),
                ],
              ),
            ),
            SizedBox(height: MediaQuery.paddingOf(context).bottom + 6),
          ],
        ),
      ),
    );
  }

  Widget _tool(
    String label,
    VoidCallback onTap, {
    bool bold = false,
    bool italic = false,
  }) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.only(right: 6),
      child: Material(
        color: scheme.surfaceContainerHighest.withValues(alpha: 0.6),
        borderRadius: BorderRadius.circular(7),
        child: InkWell(
          borderRadius: BorderRadius.circular(7),
          onTap: onTap,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 8),
            child: Text(
              label,
              style: TextStyle(
                fontFamily: 'JetBrainsMono',
                fontSize: 13,
                fontWeight: bold ? FontWeight.w700 : FontWeight.w500,
                fontStyle: italic ? FontStyle.italic : FontStyle.normal,
              ),
            ),
          ),
        ),
      ),
    );
  }

  Future<String?> _editInline(String latex) async {
    // Kept simple: reuse the formula sheet through the caller.
    return null;
  }
}
