import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/model/ids.dart';
import '../../core/model/note.dart';
import '../../core/model/page.dart';
import '../../core/vault/vault_index.dart';
import '../settings/settings_controller.dart';

/// Library index for the open vault.
final libraryIndexProvider = FutureProvider<VaultIndex?>((ref) async {
  final vault = await ref.watch(vaultProvider.future);
  if (vault == null) return null;
  final index = VaultIndex(vault);
  await index.loadCache();
  await index.refresh();
  return index;
});

class LibraryState {
  const LibraryState({
    required this.summaries,
    this.query = '',
    this.folder = '',
    this.loading = false,
    this.error,
  });

  final List<NoteSummary> summaries;

  /// Vault-relative shelf being browsed; '' is the root.
  final String folder;
  final String query;
  final bool loading;
  final String? error;

  LibraryState copyWith({
    List<NoteSummary>? summaries,
    String? query,
    String? folder,
    bool? loading,
    String? error,
    bool clearError = false,
  }) => LibraryState(
    summaries: summaries ?? this.summaries,
    query: query ?? this.query,
    folder: folder ?? this.folder,
    loading: loading ?? this.loading,
    error: clearError ? null : (error ?? this.error),
  );
}

final libraryProvider = AsyncNotifierProvider<LibraryController, LibraryState>(
  LibraryController.new,
);

class LibraryController extends AsyncNotifier<LibraryState> {
  String _parent(String relativePath) {
    // Paths in the vault are slash-separated even on Windows.
    final slash = relativePath.lastIndexOf('/');
    return slash < 0 ? '' : relativePath.substring(0, slash);
  }

  @override
  Future<LibraryState> build() async {
    final index = await ref.watch(libraryIndexProvider.future);
    return LibraryState(summaries: index?.notes ?? const []);
  }

  VaultIndex? get _index => ref.read(libraryIndexProvider).value;

  Future<void> refresh() async {
    final index = _index;
    if (index == null) return;
    final current = state.value;
    state = AsyncData(
      (current ?? const LibraryState(summaries: [])).copyWith(loading: true),
    );
    try {
      final notes = await index.refresh(force: true);
      final now = state.value ?? const LibraryState(summaries: []);
      state = AsyncData(
        now.copyWith(summaries: notes, loading: false, clearError: true),
      );
    } on Exception catch (e) {
      final now = state.value ?? const LibraryState(summaries: []);
      state = AsyncData(now.copyWith(loading: false, error: '$e'));
    }
  }

  void search(String query) {
    final current = state.value;
    if (current == null) return;
    state = AsyncData(current.copyWith(query: query));
  }

  List<NoteSummary> visible() {
    final current = state.value;
    if (current == null) return const [];
    final index = _index;
    if (index == null) return current.summaries;
    final q = current.query.trim();
    if (q.isNotEmpty) {
      return [for (final hit in index.search(q, limit: 200)) hit.summary];
    }
    // Shelf browsing: only items directly inside the current folder, plus the
    // sub-shelves (folders) as pseudo-entries.
    final folder = current.folder;
    final direct = [
      for (final n in current.summaries)
        if (_parent(n.relativePath) == folder) n,
    ];
    return direct;
  }

  /// Sub-shelves of the current folder that hold at least one note.
  List<String> subShelves() {
    final current = state.value;
    if (current == null) return const [];
    final folder = current.folder;
    final names = <String>{};
    for (final n in current.summaries) {
      final dir = _parent(n.relativePath);
      if (dir == folder || !dir.startsWith(folder.isEmpty ? '' : '$folder/')) {
        continue;
      }
      final rest = folder.isEmpty ? dir : dir.substring(folder.length + 1);
      names.add(rest.split('/').first);
    }
    return names.toList()..sort();
  }

  void openShelf(String folder) {
    final current = state.value;
    if (current == null) return;
    state = AsyncData(current.copyWith(folder: folder));
  }

  /// Creates a sub-shelf (a plain folder marker) by placing a note inside it:
  /// shelves exist only as paths, so an empty shelf is materialised with a
  /// placeholder note the user can immediately rename.
  Future<String> createShelf(String name) async {
    final current = state.value;
    final folder = current == null ? '' : current.folder;
    // Creating a note inside the new shelf gives the folder a stable
    // existence; the user renames it into their first real note.
    return createNote(title: name, parent: folder);
  }

  /// Creates a note folder and returns its vault-relative path.
  Future<String> createNote({
    String title = 'Untitled',
    String parent = '',
  }) async {
    final vault = await ref.read(vaultProvider.future);
    if (vault == null) throw StateError('No vault is open.');
    final settings = await ref.read(settingsProvider.future);
    final folder = await vault.allocateFolder(title, parent: parent);
    final now = DateTime.now();
    final note = NoteDoc(
      id: Ids.next(),
      title: title,
      pages: [
        NotePage(
          id: Ids.next(),
          strokes: const [],
          paper: settings.defaultPaper,
        ),
      ],
      blocks: const [],
      created: now,
      updated: now,
      relativePath: folder,
    );
    await vault.write(note);
    await refresh();
    return folder;
  }

  Future<void> deleteNote(String path) async {
    final vault = await ref.read(vaultProvider.future);
    if (vault == null) return;
    await vault.trash(path);
    _index?.remove(path);
    final current = state.value;
    if (current != null) {
      state = AsyncData(
        current.copyWith(
          summaries: [
            for (final n in current.summaries)
              if (n.relativePath != path) n,
          ],
        ),
      );
    }
  }

  Future<void> renameNote(String path, String title) async {
    final vault = await ref.read(vaultProvider.future);
    if (vault == null) return;
    final note = await vault.read(path);
    await vault.write(note.copyWith(title: title));
    await refresh();
  }

  Future<void> updatePreview(String path, List<int> bytes) async {
    final vault = await ref.read(vaultProvider.future);
    if (vault == null) return;
    await vault.writePreview(path, bytes);
    final current = state.value;
    if (current == null) return;
    state = AsyncData(
      current.copyWith(
        summaries: [
          for (final s in current.summaries)
            if (s.relativePath == path) s.copyWith(hasPreview: true) else s,
        ],
      ),
    );
  }
}

/// Note summary lookup by path, used by the editor's title bar.
final noteSummaryProvider = Provider.family<NoteSummary?, String>((ref, path) {
  final state = ref.watch(libraryProvider).value;
  if (state == null) return null;
  for (final s in state.summaries) {
    if (s.relativePath == path) return s;
  }
  return null;
});
