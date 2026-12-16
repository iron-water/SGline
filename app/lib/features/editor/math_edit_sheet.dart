import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../l10n/app_localizations.dart';
import '../../core/math/math_templates.dart';
import '../../ui/components/ink_icons.dart';
import 'math_block_view.dart';

/// Symbol palette: compact, grouped for math writing, inserts at the cursor.
/// A [MathTemplateStore] adds a user-extendable Templates tab.
class SymbolPalette extends StatelessWidget {
  const SymbolPalette({super.key, required this.onInsert, this.templates});

  final void Function(String snippet) onInsert;
  final MathTemplateStore? templates;

  static const _groups = <String, List<String>>{
    'Greek': [
      r'\alpha',
      r'\beta',
      r'\gamma',
      r'\delta',
      r'\epsilon',
      r'\varepsilon',
      r'\zeta',
      r'\eta',
      r'\theta',
      r'\lambda',
      r'\mu',
      r'\nu',
      r'\xi',
      r'\pi',
      r'\rho',
      r'\sigma',
      r'\tau',
      r'\phi',
      r'\varphi',
      r'\chi',
      r'\psi',
      r'\omega',
      r'\Gamma',
      r'\Delta',
      r'\Theta',
      r'\Lambda',
      r'\Pi',
      r'\Sigma',
      r'\Phi',
      r'\Omega',
    ],
    'Relations': [
      r'=',
      r'\neq',
      r'\leq',
      r'\geq',
      r'\approx',
      r'\equiv',
      r'\sim',
      r'\propto',
      r'\in',
      r'\notin',
      r'\subset',
      r'\subseteq',
      r'\supset',
      r'\cup',
      r'\cap',
      r'\emptyset',
      r'\forall',
      r'\exists',
      r'\mid',
      r'\perp',
      r'\parallel',
    ],
    'Operators': [
      r'\times',
      r'\cdot',
      r'\div',
      r'\pm',
      r'\mp',
      r'\circ',
      r'\ast',
      r'\otimes',
      r'\oplus',
      r'\sum',
      r'\prod',
      r'\int',
      r'\iint',
      r'\oint',
      r'\nabla',
      r'\partial',
      r'\sqrt{}',
      r'\frac{}{}',
      r'\binom{}{}',
      r'^{}',
      r'_{}',
    ],
    'Structures': [
      r'\begin{matrix}  \end{matrix}',
      r'\begin{pmatrix}  \end{pmatrix}',
      r'\begin{bmatrix}  \end{bmatrix}',
      r'\begin{cases}  \end{cases}',
      r'\begin{aligned}  \end{aligned}',
      r'\left( \right)',
      r'\left[ \right]',
      r'\left\{ \right\}',
      r'\left| \right|',
      r'\overline{}',
      r'\underline{}',
      r'\hat{}',
      r'\vec{}',
      r'\dot{}',
      r'\mathbb{R}',
      r'\mathbb{Z}',
      r'\mathbb{N}',
      r'\mathcal{}',
    ],
    'Calculus': [
      r'\lim_{x \to 0}',
      r'\frac{d}{dx}',
      r'\frac{\partial}{\partial x}',
      r'\int_{a}^{b}',
      r'\sum_{n=1}^{\infty}',
      r'\to',
      r'\infty',
      r'\mapsto',
      r'\Rightarrow',
      r'\Leftrightarrow',
      r'\iff',
      r'\implies',
      r'\cdots',
      r'\ldots',
    ],
    'Accents': [
      r"\hat{a}",
      r"\tilde{a}",
      r"\bar{a}",
      r"\vec{a}",
      r"\widehat{abc}",
      r"\ddot{a}",
      r"\acute{a}",
      r"\grave{a}",
    ],
  };

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final groupNames = [..._groups.keys, if (templates != null) 'Templates'];
    return DefaultTabController(
      length: groupNames.length,
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          TabBar(
            isScrollable: true,
            tabAlignment: TabAlignment.start,
            dividerColor: Colors.transparent,
            labelStyle: const TextStyle(
              fontSize: 13,
              fontWeight: FontWeight.w600,
            ),
            tabs: [for (final name in groupNames) Tab(text: name, height: 36)],
          ),
          SizedBox(
            height: 112,
            child: TabBarView(
              children: [
                for (final name in groupNames)
                  if (name == 'Templates' && templates != null)
                    _TemplateTab(store: templates!, onInsert: onInsert)
                  else
                    SingleChildScrollView(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 12,
                        vertical: 8,
                      ),
                      child: Wrap(
                        spacing: 6,
                        runSpacing: 6,
                        children: [
                          for (final symbol
                              in _groups[name] ?? const <String>[])
                            Material(
                              color: scheme.surfaceContainerHighest.withValues(
                                alpha: 0.6,
                              ),
                              borderRadius: BorderRadius.circular(7),
                              child: InkWell(
                                borderRadius: BorderRadius.circular(7),
                                onTap: () => onInsert(symbol),
                                child: Padding(
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 9,
                                    vertical: 7,
                                  ),
                                  child: Text(
                                    _display(symbol),
                                    style: const TextStyle(
                                      fontFamily: 'JetBrainsMono',
                                      fontSize: 13,
                                    ),
                                  ),
                                ),
                              ),
                            ),
                        ],
                      ),
                    ),
              ],
            ),
          ),
        ],
      ),
    );
  }

  /// Show the glyph-ish tail of a macro instead of the full backslash form.
  static String _display(String symbol) =>
      symbol.replaceFirst(r'\', '').replaceAll('{}', '·');
}

/// Formula editor: source + live preview + palette. Works for display and
/// inline math (`inline` toggles the chrome only).
class MathEditSheet extends StatefulWidget {
  const MathEditSheet({
    super.key,
    required this.initialLatex,
    this.inline = false,
    this.title,
    this.templates,
  });

  final String initialLatex;
  final bool inline;
  final String? title;
  final MathTemplateStore? templates;

  /// Returns the edited LaTeX, or null when dismissed.
  static Future<String?> show(
    BuildContext context, {
    required String initialLatex,
    bool inline = false,
    String? title,
    MathTemplateStore? templates,
  }) {
    return showModalBottomSheet<String>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      builder: (context) => MathEditSheet(
        initialLatex: initialLatex,
        inline: inline,
        title: title,
        templates: templates,
      ),
    );
  }

  @override
  State<MathEditSheet> createState() => _MathEditSheetState();
}

class _MathEditSheetState extends State<MathEditSheet> {
  late final TextEditingController _source = TextEditingController(
    text: widget.initialLatex,
  );
  final FocusNode _focus = FocusNode();
  Timer? _debounce;
  String _preview = '';
  List<String> _issues = const [];

  @override
  void initState() {
    super.initState();
    _preview = widget.initialLatex;
    _scheduleValidation(widget.initialLatex);
    WidgetsBinding.instance.addPostFrameCallback((_) => _focus.requestFocus());
  }

  @override
  void dispose() {
    _debounce?.cancel();
    _source.dispose();
    _focus.dispose();
    super.dispose();
  }

  void _scheduleValidation(String value) {
    _debounce?.cancel();
    _debounce = Timer(const Duration(milliseconds: 120), () {
      if (!mounted) return;
      setState(() {
        _preview = value;
        _issues = validateLatex(value);
      });
    });
  }

  void _insert(String snippet) {
    final selection = _source.selection;
    final text = _source.text;
    final start = selection.isValid ? selection.start : text.length;
    final end = selection.isValid ? selection.end : text.length;
    final next = text.replaceRange(start, end, snippet);
    _source.value = TextEditingValue(
      text: next,
      selection: TextSelection.collapsed(offset: start + snippet.length),
    );
    _scheduleValidation(next);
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
        initialChildSize: 0.62,
        minChildSize: 0.35,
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
                      widget.title ??
                          (widget.inline ? l10n.textTool : l10n.editFormula),
                      style: Theme.of(context).textTheme.titleMedium,
                    ),
                  ),
                  TextButton(
                    onPressed: () => Navigator.pop(context),
                    child: Text(l10n.cancel),
                  ),
                  const SizedBox(width: 4),
                  FilledButton(
                    onPressed: () =>
                        Navigator.pop(context, _source.text.trim()),
                    child: Text(l10n.done),
                  ),
                ],
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 4, 20, 8),
              child: Container(
                width: double.infinity,
                constraints: const BoxConstraints(minHeight: 64),
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(
                  color: scheme.surfaceContainerHighest.withValues(alpha: 0.35),
                  borderRadius: BorderRadius.circular(12),
                ),
                child: _preview.trim().isEmpty
                    ? Text(
                        l10n.mathHint,
                        style: TextStyle(
                          fontFamily: 'JetBrainsMono',
                          color: scheme.onSurfaceVariant.withValues(alpha: 0.6),
                        ),
                      )
                    : MathRender(latex: _preview, display: true, fontSize: 20),
              ),
            ),
            if (_issues.isNotEmpty)
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 20),
                child: LatexIssues(issues: _issues),
              ),
            Expanded(
              child: SingleChildScrollView(
                controller: scrollController,
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(20, 8, 20, 8),
                  child: TextField(
                    controller: _source,
                    focusNode: _focus,
                    maxLines: null,
                    minLines: 3,
                    style: const TextStyle(
                      fontFamily: 'JetBrainsMono',
                      fontSize: 15,
                      height: 1.5,
                    ),
                    decoration: InputDecoration(
                      hintText: l10n.mathHint,
                      hintStyle: const TextStyle(fontFamily: 'JetBrainsMono'),
                      suffixIcon: IconButton(
                        tooltip: l10n.copy,
                        icon: const Icon(InkIcons.copy, size: 18),
                        onPressed: () => Clipboard.setData(
                          ClipboardData(text: _source.text),
                        ),
                      ),
                    ),
                    onChanged: _scheduleValidation,
                  ),
                ),
              ),
            ),
            const Divider(height: 1),
            SymbolPalette(onInsert: _insert, templates: widget.templates),
            SizedBox(height: MediaQuery.paddingOf(context).bottom + 6),
          ],
        ),
      ),
    );
  }
}

/// The Templates tab: built-in + user templates, with add/remove for the
/// user's own. Insert replaces the first `#` with the cursor position.
class _TemplateTab extends StatefulWidget {
  const _TemplateTab({required this.store, required this.onInsert});

  final MathTemplateStore store;
  final void Function(String snippet) onInsert;

  @override
  State<_TemplateTab> createState() => _TemplateTabState();
}

class _TemplateTabState extends State<_TemplateTab> {
  MathTemplateStore get store => widget.store;
  void Function(String) get onInsert => widget.onInsert;

  Future<void> _addDialog(BuildContext context) async {
    final nameController = TextEditingController();
    final latexController = TextEditingController(text: '#');
    final saved = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: const Text('添加模板'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              controller: nameController,
              autofocus: true,
              decoration: const InputDecoration(labelText: '名称'),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: latexController,
              maxLines: 3,
              decoration: const InputDecoration(labelText: 'LaTeX（# 为光标位置）'),
              style: const TextStyle(fontFamily: 'JetBrainsMono', fontSize: 13),
            ),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: Text(AppLocalizations.of(context).cancel),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: Text(AppLocalizations.of(context).done),
          ),
        ],
      ),
    );
    final name = nameController.text.trim();
    final latex = latexController.text.trim();
    if (saved == true && name.isNotEmpty && latex.isNotEmpty) {
      await store.add(name, latex);
      if (mounted) setState(() {});
    }
  }

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return SingleChildScrollView(
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
      child: Wrap(
        spacing: 6,
        runSpacing: 6,
        crossAxisAlignment: WrapCrossAlignment.center,
        children: [
          for (final template in store.all)
            GestureDetector(
              onLongPress: store.isCustom(template)
                  ? () async {
                      final removed = await showDialog<bool>(
                        context: context,
                        builder: (dialogContext) => AlertDialog(
                          content: Text('删除模板「${template.name}」？'),
                          actions: [
                            TextButton(
                              onPressed: () =>
                                  Navigator.pop(dialogContext, false),
                              child: Text(AppLocalizations.of(context).cancel),
                            ),
                            FilledButton(
                              onPressed: () =>
                                  Navigator.pop(dialogContext, true),
                              child: Text(AppLocalizations.of(context).done),
                            ),
                          ],
                        ),
                      );
                      if (removed == true) {
                        await store.remove(template.name);
                        if (mounted) setState(() {});
                      }
                    }
                  : null,
              child: Material(
                color: scheme.tertiaryContainer.withValues(alpha: 0.45),
                borderRadius: BorderRadius.circular(7),
                child: InkWell(
                  borderRadius: BorderRadius.circular(7),
                  onTap: () {
                    final (text, _) = templateInsertPosition(template.latex);
                    onInsert(text);
                  },
                  child: Padding(
                    padding: const EdgeInsets.symmetric(
                      horizontal: 9,
                      vertical: 7,
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(
                          store.isCustom(template)
                              ? Icons.bookmark
                              : Icons.dashboard_customize_outlined,
                          size: 13,
                          color: scheme.onTertiaryContainer,
                        ),
                        const SizedBox(width: 5),
                        Text(
                          template.name,
                          style: const TextStyle(fontSize: 13),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          IconButton(
            tooltip: '添加模板',
            icon: const Icon(Icons.add_circle_outline, size: 20),
            onPressed: () => _addDialog(context),
          ),
        ],
      ),
    );
  }
}
