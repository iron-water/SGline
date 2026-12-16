/// Pure path helpers for the vault layout (no file IO).
class VaultPaths {
  static const noteFile = 'note.md';
  static const metaDir = '.sgline';
  static const indexFile = '.sgline/index.json';
  static const trashDir = '.sgline/trash';
  static const cacheDir = '.sgline/cache';
  static const vaultFile = 'sgline.vault.json';
  static const inkDir = 'ink';
  static const assetsDir = 'assets';
  static const previewFile = 'preview.jpg';

  /// `ink/page-001.ink.json` for page index 0.
  static String inkPathFor(int zeroBasedPage) =>
      '$inkDir/page-${(zeroBasedPage + 1).toString().padLeft(3, '0')}.ink.json';

  /// Rejects `..`, absolute paths and empty segments so a crafted note cannot
  /// escape the vault.
  static bool isSafeRelativePath(String path) {
    if (path.isEmpty) return false;
    if (path.startsWith('/') || path.startsWith(r'\')) return false;
    if (RegExp(r'^[A-Za-z]:').hasMatch(path)) return false;
    for (final segment in path.split(RegExp(r'[\\/]'))) {
      if (segment.isEmpty || segment == '.' || segment == '..') return false;
    }
    return true;
  }

  /// Turns a user-supplied title into a safe folder name.
  static String folderNameFor(String title) {
    final cleaned = title
        .replaceAll(RegExp(r'[\\/:*?"<>|\x00-\x1F]'), ' ')
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
    final trimmed = cleaned.length > 60
        ? cleaned.substring(0, 60).trim()
        : cleaned;
    return trimmed.isEmpty ? 'Untitled' : trimmed;
  }

  /// Collapses a vault-relative note folder for display: `Algebra/Groups`.
  static String displayPath(String relative) =>
      relative.replaceAll('\\', '/').replaceAll(RegExp(r'^/+|/+$'), '');
}
