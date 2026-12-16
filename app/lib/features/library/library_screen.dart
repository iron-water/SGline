import 'dart:io';
import 'dart:typed_data';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:intl/intl.dart';

import '../../core/vault/vault_index.dart';
import '../../l10n/app_localizations.dart';
import '../../ui/components/ink_icons.dart';
import '../../ui/theme/palette.dart';
import '../settings/settings_controller.dart';
import 'library_controller.dart';

/// Opens the bookshelf over whatever you were doing. Picking a note closes the
/// sheet and swaps the paper under the canvas — never a separate note window.
Future<void> showLibrarySheet(BuildContext context) {
  return showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    useSafeArea: true,
    showDragHandle: true,
    backgroundColor: Theme.of(context).colorScheme.surface,
    builder: (sheetContext) => FractionallySizedBox(
      heightFactor: 0.94,
      child: LibraryScreen(
        onPicked: () => Navigator.of(sheetContext).maybePop(),
      ),
    ),
  );
}

class LibraryScreen extends ConsumerStatefulWidget {
  const LibraryScreen({super.key, this.onPicked, this.scrollController});

  /// Called after a note is chosen (or created) so a sheet can close itself.
  final VoidCallback? onPicked;
  final ScrollController? scrollController;

  @override
  ConsumerState<LibraryScreen> createState() => _LibraryScreenState();
}

class _LibraryScreenState extends ConsumerState<LibraryScreen> {
  final _searchController = TextEditingController();
  bool _searching = false;

  @override
  void dispose() {
    _searchController.dispose();
    super.dispose();
  }

  Future<void> _open(String path) async {
    await ref.read(settingsProvider.notifier).setLastNote(path);
    if (!mounted) return;
    widget.onPicked?.call();
  }

  Future<void> _createNote() async {
    final l10n = AppLocalizations.of(context);
    final folder = ref.read(libraryProvider).value?.folder ?? '';
    try {
      final path = await ref
          .read(libraryProvider.notifier)
          .createNote(title: l10n.untitled, parent: folder);
      if (!mounted) return;
      await _open(path);
    } on Exception catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('$e')));
    }
  }

  Future<void> _createShelf() async {
    final controller = TextEditingController();
    final name = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(AppLocalizations.of(dialogContext).newShelf),
        content: TextField(
          controller: controller,
          autofocus: true,
          decoration: InputDecoration(
            hintText: AppLocalizations.of(dialogContext).newShelfHint,
          ),
          onSubmitted: (v) => Navigator.pop(dialogContext, v),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext),
            child: Text(AppLocalizations.of(dialogContext).cancel),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, controller.text),
            child: Text(AppLocalizations.of(dialogContext).done),
          ),
        ],
      ),
    );
    final trimmed = name?.trim();
    if (trimmed == null || trimmed.isEmpty) return;
    if (!mounted) return;
    try {
      await ref.read(libraryProvider.notifier).createShelf(trimmed);
    } on Exception catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('$e')));
    }
  }

  @override
  Widget build(BuildContext context) {
    final l10n = AppLocalizations.of(context);
    final async = ref.watch(libraryProvider);
    final vault = ref.watch(vaultProvider).value;

    return Material(
      color: Theme.of(context).colorScheme.surface,
      child: SafeArea(
        top: false,
        child: async.when(
          loading: () => const Center(child: CircularProgressIndicator()),
          error: (error, _) => _CenteredMessage(
            icon: InkIcons.warning,
            title: l10n.settings,
            body: '$error',
          ),
          data: (state) {
            final notes = ref.read(libraryProvider.notifier).visible();
            final shelves = state.query.isEmpty
                ? ref.read(libraryProvider.notifier).subShelves()
                : const <String>[];
            return CustomScrollView(
              controller: widget.scrollController,
              slivers: [
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.fromLTRB(8, 20, 16, 8),
                    child: Row(
                      crossAxisAlignment: CrossAxisAlignment.end,
                      children: [
                        IconButton(
                          tooltip: l10n.close,
                          icon: const Icon(InkIcons.close),
                          onPressed: () => Navigator.of(context).maybePop(),
                        ),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                l10n.libraryTitle,
                                style: Theme.of(context).textTheme.displaySmall,
                              ),
                              const SizedBox(height: 4),
                              Text(
                                vault == null
                                    ? ''
                                    : _shortenPath(vault.root.path),
                                style: Theme.of(context).textTheme.bodySmall
                                    ?.copyWith(
                                      color: Theme.of(context)
                                          .colorScheme
                                          .onSurfaceVariant,
                                    ),
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.fromLTRB(24, 0, 24, 4),
                    child: _Breadcrumb(folder: state.folder),
                  ),
                ),
                SliverToBoxAdapter(
                  child: Padding(
                    padding: const EdgeInsets.fromLTRB(24, 8, 24, 16),
                    child: AnimatedSwitcher(
                      duration: const Duration(milliseconds: 180),
                      child: _searching
                          ? TextField(
                              key: const ValueKey('search'),
                              controller: _searchController,
                              autofocus: true,
                              decoration: InputDecoration(
                                hintText: l10n.searchNotes,
                                prefixIcon: const Icon(InkIcons.search),
                                suffixIcon: IconButton(
                                  icon: const Icon(InkIcons.close),
                                  onPressed: () {
                                    setState(() => _searching = false);
                                    _searchController.clear();
                                    ref
                                        .read(libraryProvider.notifier)
                                        .search('');
                                  },
                                ),
                              ),
                              onChanged: (v) =>
                                  ref.read(libraryProvider.notifier).search(v),
                            )
                          : Row(
                              key: const ValueKey('actions'),
                              children: [
                                Expanded(
                                  child: InkWell(
                                    borderRadius: BorderRadius.circular(12),
                                    onTap: () =>
                                        setState(() => _searching = true),
                                    child: Container(
                                      height: 46,
                                      padding: const EdgeInsets.symmetric(
                                        horizontal: 14,
                                      ),
                                      decoration: BoxDecoration(
                                        color: Theme.of(context)
                                            .colorScheme
                                            .surfaceContainerHighest
                                            .withValues(alpha: 0.55),
                                        borderRadius: BorderRadius.circular(12),
                                      ),
                                      child: Row(
                                        children: [
                                          Icon(
                                            InkIcons.search,
                                            size: 18,
                                            color: Theme.of(context)
                                                .colorScheme
                                                .onSurfaceVariant,
                                          ),
                                          const SizedBox(width: 10),
                                          Text(
                                            l10n.searchNotes,
                                            style: TextStyle(
                                              color: Theme.of(context)
                                                  .colorScheme
                                                  .onSurfaceVariant,
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                  ),
                                ),
                                const SizedBox(width: 12),
                                OutlinedButton.icon(
                                  onPressed: _createShelf,
                                  icon: const Icon(InkIcons.folder, size: 16),
                                  label: Text(l10n.newShelf),
                                ),
                                const SizedBox(width: 12),
                                FilledButton.icon(
                                  onPressed: _createNote,
                                  icon: const Icon(InkIcons.add, size: 18),
                                  label: Text(l10n.newNote),
                                ),
                              ],
                            ),
                    ),
                  ),
                ),
                if (notes.isEmpty && shelves.isEmpty)
                  SliverFillRemaining(
                    hasScrollBody: false,
                    child: _EmptyLibrary(
                      title: state.query.isEmpty
                          ? l10n.noNotesTitle
                          : l10n.noResults(state.query),
                      body: state.query.isEmpty ? l10n.noNotesBody : null,
                      actionLabel: state.query.isEmpty
                          ? l10n.createFirstNote
                          : null,
                      onAction: state.query.isEmpty ? _createNote : null,
                    ),
                  )
                else ...[
                  if (shelves.isNotEmpty)
                    SliverToBoxAdapter(
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(24, 0, 24, 8),
                        child: Wrap(
                          spacing: 8,
                          runSpacing: 8,
                          children: [
                            for (final shelf in shelves)
                              ActionChip(
                                avatar: const Icon(InkIcons.folder, size: 16),
                                label: Text(shelf),
                                onPressed: () {
                                  final current = state.folder;
                                  ref
                                      .read(libraryProvider.notifier)
                                      .openShelf(
                                        current.isEmpty
                                            ? shelf
                                            : '$current/$shelf',
                                      );
                                },
                              ),
                          ],
                        ),
                      ),
                    ),
                  if (notes.isNotEmpty) _NoteGrid(notes: notes, onOpen: _open),
                ],
                const SliverToBoxAdapter(child: SizedBox(height: 96)),
              ],
            );
          },
        ),
      ),
    );
  }

  static String _shortenPath(String path) {
    if (path.length <= 52) return path;
    return '…${path.substring(path.length - 50)}';
  }
}

class _NoteGrid extends ConsumerWidget {
  const _NoteGrid({required this.notes, required this.onOpen});

  final List<NoteSummary> notes;
  final ValueChanged<String> onOpen;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final width = MediaQuery.sizeOf(context).width;
    final columns = width >= 1200
        ? 5
        : (width >= 900 ? 4 : (width >= 600 ? 3 : 2));
    return SliverPadding(
      padding: const EdgeInsets.symmetric(horizontal: 24),
      sliver: SliverGrid(
        gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
          crossAxisCount: columns,
          mainAxisSpacing: 18,
          crossAxisSpacing: 18,
          childAspectRatio: 0.72,
        ),
        delegate: SliverChildBuilderDelegate(
          (context, index) =>
              NoteCard(summary: notes[index], index: index, onOpen: onOpen),
          childCount: notes.length,
        ),
      ),
    );
  }
}

class NoteCard extends ConsumerWidget {
  const NoteCard({
    super.key,
    required this.summary,
    this.index = 0,
    this.onOpen,
  });

  final NoteSummary summary;
  final int index;
  final ValueChanged<String>? onOpen;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final scheme = Theme.of(context).colorScheme;
    final l10n = AppLocalizations.of(context);
    final date = DateFormat.yMMMd(
      Localizations.localeOf(context).toLanguageTag(),
    ).format(summary.updated.toLocal());

    return TweenAnimationBuilder<double>(
      tween: Tween(begin: 0, end: 1),
      duration: Duration(milliseconds: 220 + (index % 6) * 30),
      curve: Curves.easeOutCubic,
      builder: (context, t, child) => Opacity(
        opacity: t,
        child: Transform.translate(
          offset: Offset(0, (1 - t) * 10),
          child: child,
        ),
      ),
      child: Material(
        color: scheme.surfaceContainerHighest.withValues(alpha: 0.45),
        borderRadius: BorderRadius.circular(14),
        clipBehavior: Clip.antiAlias,
        child: InkWell(
          onTap: () => onOpen != null
              ? onOpen!(summary.relativePath)
              : Navigator.of(context).pop(summary.relativePath),
          onLongPress: () => _showActions(context, ref),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Expanded(
                child: Container(
                  decoration: BoxDecoration(
                    color: Palette.paperRaised,
                    border: Border(
                      bottom: BorderSide(color: scheme.outlineVariant),
                    ),
                  ),
                  child: _Thumbnail(summary: summary),
                ),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(12, 10, 10, 12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      summary.title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Theme.of(context).textTheme.titleSmall?.copyWith(
                        fontFamily: 'Fraunces',
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                    const SizedBox(height: 3),
                    if (summary.author != null &&
                        summary.author!.trim().isNotEmpty)
                      Text(
                        summary.author!.trim(),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: Theme.of(context).textTheme.bodySmall?.copyWith(
                          color: scheme.onSurfaceVariant,
                          fontStyle: FontStyle.italic,
                        ),
                      ),
                    Text(
                      '${l10n.notePages(summary.pageCount)} · $date',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: Theme.of(context).textTheme.bodySmall
                          ?.copyWith(color: scheme.onSurfaceVariant),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  /// Title / author / tags editor. Cover selection from `assets/` comes later;
  /// for now the cover frontmatter key is preserved but not user-editable here.
  Future<void> _editMetadata(BuildContext context, WidgetRef ref) async {
    final l10n = AppLocalizations.of(context);
    final title = TextEditingController(text: summary.title);
    final author = TextEditingController(text: summary.author ?? '');
    final tags = TextEditingController(text: summary.tags.join(', '));
    final saved = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text(l10n.editMetadata),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              TextField(
                controller: title,
                decoration: InputDecoration(labelText: l10n.renameNote),
              ),
              const SizedBox(height: 10),
              TextField(
                controller: author,
                decoration: InputDecoration(labelText: l10n.metadataAuthor),
              ),
              const SizedBox(height: 10),
              TextField(
                controller: tags,
                decoration: InputDecoration(labelText: l10n.metadataTagsHint),
              ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialogContext, false),
            child: Text(l10n.cancel),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialogContext, true),
            child: Text(l10n.done),
          ),
        ],
      ),
    );
    if (saved != true || !context.mounted) return;
    final library = ref.read(libraryProvider.notifier);
    final vault = await ref.read(vaultProvider.future);
    if (vault == null) return;
    final note = await vault.read(summary.relativePath);
    final newTags = [
      for (final t in tags.text.split(','))
        if (t.trim().isNotEmpty) t.trim(),
    ];
    await vault.write(
      note.copyWith(
        title: title.text.trim().isEmpty ? note.title : title.text.trim(),
        author: author.text.trim().isEmpty ? null : author.text.trim(),
        clearAuthor: author.text.trim().isEmpty,
        tags: newTags,
      ),
    );
    await library.refresh();
  }

  void _showActions(BuildContext context, WidgetRef ref) {
    final l10n = AppLocalizations.of(context);
    showModalBottomSheet<void>(
      context: context,
      builder: (sheetContext) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            ListTile(
              leading: const Icon(InkIcons.pen),
              title: Text(l10n.changeVault == '' ? '' : summary.title),
              subtitle: Text(summary.relativePath),
            ),
            ListTile(
              leading: const Icon(Icons.edit_outlined),
              title: Text(l10n.editMetadata),
              onTap: () async {
                Navigator.pop(sheetContext);
                await _editMetadata(context, ref);
              },
            ),
            ListTile(
              leading: const Icon(InkIcons.trash),
              title: Text(l10n.deleteNote),
              onTap: () async {
                Navigator.pop(sheetContext);
                final confirmed = await showDialog<bool>(
                  context: context,
                  builder: (dialogContext) => AlertDialog(
                    title: Text(l10n.deleteNote),
                    content: Text(l10n.deleteNoteConfirm(summary.title)),
                    actions: [
                      TextButton(
                        onPressed: () => Navigator.pop(dialogContext, false),
                        child: Text(l10n.cancel),
                      ),
                      FilledButton(
                        onPressed: () => Navigator.pop(dialogContext, true),
                        child: Text(l10n.delete),
                      ),
                    ],
                  ),
                );
                if (confirmed == true) {
                  await ref
                      .read(libraryProvider.notifier)
                      .deleteNote(summary.relativePath);
                }
              },
            ),
          ],
        ),
      ),
    );
  }
}

class _Thumbnail extends ConsumerWidget {
  const _Thumbnail({required this.summary});

  final NoteSummary summary;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return FutureBuilder<File?>(
      future: ref
          .read(vaultProvider.future)
          .then((v) => v?.previewFileFor(summary.relativePath)),
      builder: (context, snapshot) {
        final file = snapshot.data;
        if (file == null) {
          return Center(
            child: Icon(
              InkIcons.page,
              size: 34,
              color: Palette.inkSoft.withValues(alpha: 0.35),
            ),
          );
        }
        return FutureBuilder<Uint8List>(
          future: file.readAsBytes(),
          builder: (context, bytes) {
            if (!bytes.hasData) return const SizedBox.shrink();
            return Image.memory(
              bytes.data!,
              fit: BoxFit.cover,
              alignment: Alignment.topCenter,
              gaplessPlayback: true,
            );
          },
        );
      },
    );
  }
}

/// `Algebra / Groups` — tap a segment to jump back to that level.
class _Breadcrumb extends ConsumerWidget {
  const _Breadcrumb({required this.folder});

  final String folder;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final scheme = Theme.of(context).colorScheme;
    final segments = folder.split('/');
    Widget crumb(String label, String target, {required bool last}) {
      return Padding(
        padding: const EdgeInsets.symmetric(vertical: 2),
        child: InkWell(
          borderRadius: BorderRadius.circular(6),
          onTap: last
              ? null
              : () => ref.read(libraryProvider.notifier).openShelf(target),
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
            child: Text(
              label,
              style: TextStyle(
                fontSize: 13,
                fontWeight: last ? FontWeight.w600 : FontWeight.w500,
                color: last ? scheme.onSurface : scheme.primary,
              ),
            ),
          ),
        ),
      );
    }

    final crumbs = <Widget>[];
    var accumulated = '';
    for (var i = 0; i < segments.length; i++) {
      if (i > 0) {
        crumbs.add(
          Text(' / ', style: TextStyle(fontSize: 13, color: scheme.outline)),
        );
      }
      accumulated = accumulated.isEmpty
          ? segments[i]
          : '$accumulated/${segments[i]}';
      crumbs.add(
        crumb(segments[i], accumulated, last: i == segments.length - 1),
      );
    }
    return Wrap(
      crossAxisAlignment: WrapCrossAlignment.center,
      children: [
        InkWell(
          borderRadius: BorderRadius.circular(6),
          onTap: () => ref.read(libraryProvider.notifier).openShelf(''),
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(InkIcons.library, size: 14, color: scheme.primary),
                const SizedBox(width: 4),
                Text(
                  AppLocalizations.of(context).libraryTitle,
                  style: TextStyle(fontSize: 13, color: scheme.primary),
                ),
              ],
            ),
          ),
        ),
        Text(' / ', style: TextStyle(fontSize: 13, color: scheme.outline)),
        ...crumbs,
      ],
    );
  }
}

class _EmptyLibrary extends StatelessWidget {
  const _EmptyLibrary({
    required this.title,
    this.body,
    this.actionLabel,
    this.onAction,
  });

  final String title;
  final String? body;
  final String? actionLabel;
  final VoidCallback? onAction;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 48, vertical: 24),
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          Container(
            width: 96,
            height: 96,
            decoration: BoxDecoration(
              color: scheme.primaryContainer.withValues(alpha: 0.5),
              shape: BoxShape.circle,
            ),
            child: Icon(InkIcons.library, size: 40, color: scheme.primary),
          ),
          const SizedBox(height: 22),
          Text(
            title,
            style: Theme.of(context).textTheme.titleLarge,
            textAlign: TextAlign.center,
          ),
          if (body != null) ...[
            const SizedBox(height: 10),
            ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 360),
              child: Text(
                body!,
                textAlign: TextAlign.center,
                style: TextStyle(color: scheme.onSurfaceVariant, height: 1.5),
              ),
            ),
          ],
          if (actionLabel != null) ...[
            const SizedBox(height: 24),
            FilledButton.icon(
              onPressed: onAction,
              icon: const Icon(InkIcons.add, size: 18),
              label: Text(actionLabel!),
            ),
          ],
        ],
      ),
    );
  }
}

class _CenteredMessage extends StatelessWidget {
  const _CenteredMessage({
    required this.icon,
    required this.title,
    required this.body,
  });

  final IconData icon;
  final String title;
  final String body;

  @override
  Widget build(BuildContext context) => Center(
    child: Padding(
      padding: const EdgeInsets.all(32),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 36),
          const SizedBox(height: 12),
          Text(title, style: Theme.of(context).textTheme.titleMedium),
          const SizedBox(height: 8),
          Text(body, textAlign: TextAlign.center),
        ],
      ),
    ),
  );
}
