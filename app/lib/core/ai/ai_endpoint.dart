class EndpointError implements Exception {
  EndpointError(this.message);

  final String message;

  @override
  String toString() => message;
}

/// Resolves a user-entered base URL into a chat-completions URL.
///
/// Accepts `…/v1`, `…/v1/`, `https://host`, or a full `…/chat/completions`.
/// Rejects non-http(s) schemes so a pasted `file://` cannot be fetched.
class AiEndpoint {
  static String chatCompletions(String base) {
    final trimmed = base.trim();
    if (trimmed.isEmpty) throw EndpointError('No endpoint configured.');
    final uri = Uri.tryParse(trimmed);
    if (uri == null || !uri.hasScheme || !uri.hasAuthority) {
      throw EndpointError('Invalid endpoint URL: $trimmed');
    }
    if (uri.scheme != 'http' && uri.scheme != 'https') {
      throw EndpointError('Endpoint must use http or https.');
    }
    var path = uri.path.replaceAll(RegExp(r'/+$'), '');
    final lower = path.toLowerCase();
    if (lower.endsWith('/chat/completions')) {
      return _rebuild(uri, path);
    }
    // Mobile keyboards auto-capitalise the first letter, so `/V1` is common.
    if (!lower.endsWith('/v1') && !lower.contains('/v1/')) {
      path = '$path/v1';
    }
    return _rebuild(uri, '$path/chat/completions');
  }

  static String _rebuild(Uri uri, String path) => Uri(
    scheme: uri.scheme,
    userInfo: uri.userInfo,
    host: uri.host,
    port: uri.port,
    path: path,
  ).toString();

  /// Maps transport/HTTP failures to actionable, user-facing copy.
  static String describeError(int? status, String body) {
    switch (status) {
      case 400:
        return 'The request was rejected (400). Check the model name.\n${_snippet(body)}';
      case 401:
        return 'The API key was rejected (401). Open Settings → AI and check the key.';
      case 403:
        return 'This key is not allowed to use that model (403).\n${_snippet(body)}';
      case 404:
        return 'Endpoint or model not found (404). Check the base URL and model name.\n${_snippet(body)}';
      case 413:
        return 'The selected region is too large for the model (413). Select a smaller area.';
      case 429:
        return 'Rate limit or quota reached (429). Wait a moment and retry.';
      default:
        if (status != null && status >= 500) {
          return 'The provider had a server error ($status). Retry shortly.\n${_snippet(body)}';
        }
        return 'Request failed${status == null ? '' : ' ($status)'}.\n${_snippet(body)}';
    }
  }

  static String _snippet(String body) {
    final clean = body.replaceAll(RegExp(r'\s+'), ' ').trim();
    if (clean.isEmpty) return '';
    return clean.length > 220 ? '${clean.substring(0, 220)}…' : clean;
  }
}
