import 'dart:async';
import 'dart:convert';
import 'dart:ffi';
import 'dart:io';
import 'dart:isolate';
import 'dart:typed_data';

/// Hard limits for one script run.
class JsLimits {
  const JsLimits({
    this.memoryBytes = 16 << 20,
    this.timeout = const Duration(milliseconds: 200),
    this.stackBytes = 256 << 10,
    this.maxOutputBytes = 256 << 10,
    this.maxSourceBytes = 32 << 10,
    this.maxInputBytes = 64 << 10,
  });

  final int memoryBytes;
  final Duration timeout;
  final int stackBytes;
  final int maxOutputBytes;
  final int maxSourceBytes;
  final int maxInputBytes;

  String get _key =>
      '$memoryBytes/${timeout.inMicroseconds}/$stackBytes/$maxOutputBytes';
}

/// Why a run produced no value.
enum JsErrorKind {
  /// The script threw, failed to parse, or returned nothing JSON-encodable.
  error,

  /// The wall-clock limit was hit (loop or regex backtracking).
  timeout,

  /// The memory limit was hit.
  memory,

  /// Recursion exceeded the stack limit.
  stack,

  /// The JSON result was larger than [JsLimits.maxOutputBytes].
  output,

  /// Rejected before running: bad input names, oversized source or inputs.
  invalid,

  /// The native engine is not available on this platform/build.
  unavailable,
}

/// The outcome of one run: a JSON value, or an error.
class JsResult {
  const JsResult.ok(this.value) : error = null, message = null;
  const JsResult.failed(JsErrorKind this.error, String this.message)
    : value = null;

  /// Decoded JSON returned by the script (null when [ok] is false).
  final Object? value;
  final JsErrorKind? error;
  final String? message;

  bool get ok => error == null;

  @override
  String toString() => ok ? 'JsResult.ok($value)' : 'JsResult.$error($message)';
}

/// Runs short, AI-written calculation scripts in QuickJS.
///
/// The script is a function body: inputs arrive as named parameters and it
/// must `return` JSON-encodable data. It never builds UI; the declarative
/// components render what it returns. The engine has no file, network, timer
/// or note access, and each run gets a fresh runtime, so nothing survives from
/// one run to the next. Runs happen one at a time on a long-lived background
/// isolate so the pen never waits for a script; identical requests are served
/// from a small cache.
class JsSandbox {
  JsSandbox({this.limits = const JsLimits(), this.cacheSize = 64});

  final JsLimits limits;
  final int cacheSize;

  final _cache = <String, JsResult>{}; // insertion-ordered: LRU
  final _pending = <int, Completer<JsResult>>{};
  var _nextId = 0;
  Future<SendPort>? _worker;
  Isolate? _isolate;
  ReceivePort? _replies;

  /// Native engine executions performed (cache hits excluded).
  int executions = 0;

  /// Whether the native library can be loaded on this platform.
  static bool get isAvailable {
    try {
      _Native.open();
      return true;
    } on Object {
      return false;
    }
  }

  /// QuickJS-ng version string, or null when unavailable.
  static String? get engineVersion {
    try {
      return _Native.open().version();
    } on Object {
      return null;
    }
  }

  static final _identifier = RegExp(r'^[A-Za-z_$][A-Za-z0-9_$]{0,31}$');
  static const _reserved = {
    'arguments', 'await', 'break', 'case', 'catch', 'class', 'const', //
    'continue', 'debugger', 'default', 'delete', 'do', 'else', 'enum',
    'eval', 'export', 'extends', 'false', 'finally', 'for', 'function', 'if',
    'implements', 'import', 'in', 'instanceof', 'interface', 'let', 'new',
    'null', 'package', 'private', 'protected', 'public', 'return', 'static',
    'super', 'switch', 'this', 'throw', 'true', 'try', 'typeof', 'var',
    'void', 'while', 'with', 'yield',
  };

  /// Whether [name] can be an input parameter (identifier, not reserved).
  static bool isValidInputName(String name) =>
      _identifier.hasMatch(name) && !_reserved.contains(name);

  /// Runs [body] with [inputs] bound as parameters of the same names.
  Future<JsResult> run(String body, {Map<String, Object?> inputs = const {}}) {
    final request = _prepare(body, inputs, limits);
    if (request is JsResult) return Future.value(request);
    final r = request as _Request;
    final cached = _cache.remove(r.key);
    if (cached != null) {
      _cache[r.key] = cached; // most recently used
      return Future.value(cached);
    }
    final id = _nextId++;
    final completer = _pending[id] = Completer<JsResult>();
    executions++;
    _ensureWorker().then(
      (port) => port.send([id, r.names, r.body, r.args, ...r.limits]),
      onError: (Object e) => _complete(
        id,
        JsResult.failed(JsErrorKind.unavailable, '$e'),
        null,
      ),
    );
    return completer.future.then((result) {
      if (result.error != JsErrorKind.unavailable) _remember(r.key, result);
      return result;
    });
  }

  /// Runs on the calling thread. Only for tests and tools; blocks until done.
  static JsResult runSync(
    String body, {
    Map<String, Object?> inputs = const {},
    JsLimits limits = const JsLimits(),
  }) {
    final request = _prepare(body, inputs, limits);
    if (request is JsResult) return request;
    final r = request as _Request;
    try {
      return _decode(_Native.open().run(r.names, r.body, r.args, r.limits));
    } on Object catch (e) {
      return JsResult.failed(JsErrorKind.unavailable, '$e');
    }
  }

  void dispose() {
    _isolate?.kill(priority: Isolate.immediate);
    _isolate = null;
    _replies?.close();
    _replies = null;
    _worker = null;
    for (final completer in _pending.values) {
      completer.complete(
        const JsResult.failed(JsErrorKind.unavailable, 'sandbox disposed'),
      );
    }
    _pending.clear();
  }

  void _remember(String key, JsResult result) {
    _cache[key] = result;
    while (_cache.length > cacheSize) {
      _cache.remove(_cache.keys.first);
    }
  }

  void _complete(int id, JsResult result, Object? _) =>
      _pending.remove(id)?.complete(result);

  Future<SendPort> _ensureWorker() {
    final existing = _worker;
    if (existing != null) return existing;
    final future = () async {
      final replies = _replies = ReceivePort();
      final ready = Completer<SendPort>();
      replies.listen((message) {
        if (message is SendPort) {
          if (!ready.isCompleted) ready.complete(message);
        } else if (message is List && message.length == 2) {
          final id = message[0] as int;
          try {
            _complete(id, _decode(message[1] as String), null);
          } on Object catch (e) {
            _complete(
              id,
              JsResult.failed(JsErrorKind.error, 'invalid sandbox reply: $e'),
              null,
            );
          }
        }
      });
      try {
        _isolate = await Isolate.spawn(
          _workerMain,
          replies.sendPort,
          debugName: 'sgline-js-sandbox',
        );
      } on Object {
        replies.close();
        if (identical(_replies, replies)) _replies = null;
        _worker = null;
        rethrow;
      }
      return ready.future;
    }();
    return _worker = future;
  }

  static Object _prepare(
    String body,
    Map<String, Object?> inputs,
    JsLimits limits,
  ) {
    if (utf8.encode(body).length > limits.maxSourceBytes) {
      return const JsResult.failed(JsErrorKind.invalid, 'script too long');
    }
    if (inputs.length > 32) {
      return const JsResult.failed(JsErrorKind.invalid, 'too many inputs');
    }
    for (final name in inputs.keys) {
      if (!isValidInputName(name)) {
        return JsResult.failed(JsErrorKind.invalid, 'bad input name: $name');
      }
    }
    final String names, args;
    try {
      names = jsonEncode(inputs.keys.toList());
      args = jsonEncode(inputs.values.toList());
    } on JsonUnsupportedObjectError {
      return const JsResult.failed(
        JsErrorKind.invalid,
        'inputs must be JSON values',
      );
    }
    if (utf8.encode(args).length > limits.maxInputBytes) {
      return const JsResult.failed(JsErrorKind.invalid, 'inputs too large');
    }
    return _Request(names, body, args, [
      limits.memoryBytes,
      limits.timeout.inMilliseconds,
      limits.stackBytes,
      limits.maxOutputBytes,
    ], '${limits._key}\u0000$names\u0000$args\u0000$body');
  }

  static JsResult _decode(String envelope) {
    final map = jsonDecode(envelope) as Map<String, Object?>;
    if (map['ok'] == true) return JsResult.ok(map['value']);
    final kind = JsErrorKind.values.asNameMap()[map['kind']];
    return JsResult.failed(kind ?? JsErrorKind.error, '${map['message']}');
  }
}

class _Request {
  _Request(this.names, this.body, this.args, this.limits, this.key);
  final String names, body, args;
  final List<int> limits;
  final String key;
}

void _workerMain(SendPort replies) {
  final requests = ReceivePort();
  replies.send(requests.sendPort);
  _Native? native;
  requests.listen((message) {
    final m = message as List;
    String envelope;
    try {
      native ??= _Native.open();
      envelope = native!.run(
        m[1] as String,
        m[2] as String,
        m[3] as String,
        [m[4] as int, m[5] as int, m[6] as int, m[7] as int],
      );
    } on Object catch (e) {
      envelope = jsonEncode({
        'ok': false,
        'kind': 'unavailable',
        'message': '$e',
      });
    }
    replies.send([m[0], envelope]);
  });
}

typedef _RunC =
    Pointer<Uint8> Function(
      Pointer<Uint8>,
      Pointer<Uint8>,
      Pointer<Uint8>,
      Size,
      Int64,
      Size,
      Size,
    );
typedef _RunDart =
    Pointer<Uint8> Function(
      Pointer<Uint8>,
      Pointer<Uint8>,
      Pointer<Uint8>,
      int,
      int,
      int,
      int,
    );

/// FFI bindings to native/sg_js.c. One instance per isolate.
class _Native {
  _Native._(DynamicLibrary lib)
    : _run = lib.lookupFunction<_RunC, _RunDart>('sg_js_run'),
      _alloc = lib.lookupFunction<
        Pointer<Uint8> Function(Size),
        Pointer<Uint8> Function(int)
      >('sg_js_alloc'),
      _free = lib.lookupFunction<
        Void Function(Pointer<Uint8>),
        void Function(Pointer<Uint8>)
      >('sg_js_free'),
      _version = lib.lookupFunction<
        Pointer<Uint8> Function(),
        Pointer<Uint8> Function()
      >('sg_js_version');

  final _RunDart _run;
  final Pointer<Uint8> Function(int) _alloc;
  final void Function(Pointer<Uint8>) _free;
  final Pointer<Uint8> Function() _version;

  static _Native? _instance;

  /// Android ships libsg_js.so in the APK. Host tests load the DLL built by
  /// tool/build_js_sandbox_host.cmd, or the path in SG_JS_LIB.
  static _Native open() => _instance ??= _Native._(_library());

  static DynamicLibrary _library() {
    final override = Platform.environment['SG_JS_LIB'];
    if (override != null && override.isNotEmpty) {
      return DynamicLibrary.open(override);
    }
    if (Platform.isAndroid) return DynamicLibrary.open('libsg_js.so');
    final name = Platform.isWindows
        ? 'sg_js.dll'
        : Platform.isMacOS
        ? 'libsg_js.dylib'
        : 'libsg_js.so';
    final built = File('build/native/$name');
    return DynamicLibrary.open(built.existsSync() ? built.absolute.path : name);
  }

  String version() => _read(_version(), free: false);

  String run(String names, String body, String args, List<int> limits) {
    final n = _string(names), b = _string(body), a = _string(args);
    try {
      final out = _run(n, b, a, limits[0], limits[1], limits[2], limits[3]);
      if (out.address == 0) {
        return '{"ok":false,"kind":"memory","message":"no result"}';
      }
      return _read(out);
    } finally {
      _free(n);
      _free(b);
      _free(a);
    }
  }

  Pointer<Uint8> _string(String value) {
    final bytes = utf8.encode(value);
    final pointer = _alloc(bytes.length + 1);
    if (pointer.address == 0) throw StateError('native allocation failed');
    pointer.asTypedList(bytes.length + 1)
      ..setAll(0, bytes)
      ..[bytes.length] = 0;
    return pointer;
  }

  String _read(Pointer<Uint8> pointer, {bool free = true}) {
    var length = 0;
    while (pointer[length] != 0) {
      length++;
    }
    final text = utf8.decode(
      Uint8List.fromList(pointer.asTypedList(length)),
      allowMalformed: true,
    );
    if (free) _free(pointer);
    return text;
  }
}
