import 'dart:async';
import 'dart:typed_data';

import '../model/block.dart';
import 'pen_talk_interaction.dart';
import 'ai_config.dart';
import 'sse.dart';
import 'transcriber.dart';
import 'transcript.dart';

/// What the AI should do with the handwriting it is shown.
enum PenTalkMode {
  solve,
  hint,
  check,
  explain;

  static PenTalkMode fromName(Object? name) {
    for (final mode in PenTalkMode.values) {
      if (mode.name == name) return mode;
    }
    return PenTalkMode.solve;
  }
}

/// How much detail a reply should carry.
enum PenTalkDetail {
  concise,
  detailed;

  static PenTalkDetail fromName(Object? name) {
    for (final detail in PenTalkDetail.values) {
      if (detail.name == name) return detail;
    }
    return PenTalkDetail.concise;
  }
}

/// Which language the AI should answer in.
enum PenTalkLanguage {
  auto,
  zh,
  en;

  static PenTalkLanguage fromName(Object? name) {
    for (final language in PenTalkLanguage.values) {
      if (language.name == name) return language;
    }
    return PenTalkLanguage.auto;
  }
}

/// One completed exchange on a page. A turn may be stored as several blocks
/// (text and display math), so [blockIds] can hold more than one id.
class PenTalkTurn {
  const PenTalkTurn({
    required this.index,
    required this.answer,
    required this.mode,
    this.stopped = false,
    this.blockIds = const {},
  });

  final int index;
  final String answer;
  final PenTalkMode mode;

  /// True when the user stopped the stream and only part of the answer exists.
  final bool stopped;
  final Set<String> blockIds;

  bool get isEmpty => answer.trim().isEmpty;
}

/// Reads and writes the pen-talk metadata that lives on ordinary note blocks.
///
/// The note format stays open: an AI answer is a normal text/math block whose
/// anchor carries `role: assistant`, `source: pen-talk`, `turn: N`, `mode: …`.
/// Any Markdown editor still sees the answer; the app can reconstruct the
/// conversation from those anchors.
abstract final class PenTalkHistory {
  static const source = 'pen-talk';
  static const roleAssistant = 'assistant';
  static const roleUser = 'user';

  /// The editor chrome needs two numbers, not a copy of every answer string.
  static ({int count, bool lastStopped}) status(
    Iterable<NoteBlock> blocks,
    int page,
  ) {
    final seen = <int>{};
    int? latest;
    var stopped = false;
    for (final block in blocks) {
      final meta = block.extra;
      if (block.page != page ||
          meta['source'] != source ||
          (meta['role'] != roleAssistant && meta['role'] != roleUser)) {
        continue;
      }
      final turn = _turnOf(meta['turn']);
      if (turn == null) continue;
      seen.add(turn);
      if (latest == null || turn > latest) {
        latest = turn;
        stopped = false;
      }
      if (turn == latest && meta['stopped'] == true) stopped = true;
    }
    return (count: seen.length, lastStopped: stopped);
  }

  /// Rebuilds the conversation stored on a page, oldest turn first.
  static List<PenTalkTurn> turnsFromBlocks(
    Iterable<NoteBlock> blocks, {
    required int page,
  }) {
    final grouped = <int, List<NoteBlock>>{};
    for (final block in blocks) {
      if (block.page != page) continue;
      if (block.extra['source'] != source) continue;
      if (block.extra['role'] != roleAssistant &&
          block.extra['role'] != roleUser) {
        continue;
      }
      final turn = _turnOf(block.extra['turn']);
      if (turn == null) continue;
      grouped.putIfAbsent(turn, () => []).add(block);
    }
    final indexes = grouped.keys.toList()..sort();
    return [
      for (final index in indexes)
        PenTalkTurn(
          index: index,
          answer:
              grouped[index]!
                  .map(
                    (block) => block.extra['role'] == roleUser
                        ? 'Text question: ${_blockText(block)}'
                        : _blockText(block),
                  )
                  .where((text) => text.trim().isNotEmpty)
                  .join('\n\n') +
              (grouped[index]!.any((b) => b.extra['role'] == roleAssistant)
                  ? ''
                  : '\n[No assistant answer was received for this question.]'),
          mode: PenTalkMode.fromName(grouped[index]!.first.extra['mode']),
          stopped: grouped[index]!.any(
            (block) => block.extra['stopped'] == true,
          ),
          blockIds: {for (final block in grouped[index]!) block.id},
        ),
    ];
  }

  /// The next turn number for a page (1 when the page has no pen talk yet).
  static int nextTurn(Iterable<NoteBlock> blocks, {required int page}) {
    var largest = 0;
    for (final block in blocks) {
      if (block.page != page) continue;
      if (block.extra['source'] != source) continue;
      if (block.extra['role'] != roleAssistant &&
          block.extra['role'] != roleUser) {
        continue;
      }
      final turn = _turnOf(block.extra['turn']);
      if (turn != null && turn > largest) largest = turn;
    }
    return largest + 1;
  }

  /// A compact text-only context for the next request.
  ///
  /// Earlier handwritten questions are visible in the page image, so only the
  /// answers need to be repeated. Old turns are trimmed by count and size so
  /// the conversation cannot grow without bound.
  static List<AiChatMessage> messages(
    List<PenTalkTurn> turns, {
    int maxTurns = 6,
    int maxChars = 6000,
  }) {
    if (turns.isEmpty) return const [];
    final chosen = <PenTalkTurn>[];
    var chars = 0;
    for (final turn in turns.reversed) {
      if (chosen.length >= maxTurns) break;
      final remaining = maxChars - chars;
      if (remaining <= 0) break;
      final answer = turn.answer;
      if (answer.length > remaining) {
        if (chosen.isNotEmpty) break;
        // Keep the most recent portion, without splitting a UTF-16 pair.
        var start = answer.length - remaining;
        if (start > 0 &&
            start < answer.length &&
            answer.codeUnitAt(start) >= 0xDC00 &&
            answer.codeUnitAt(start) <= 0xDFFF) {
          start++;
        }
        chosen.insert(
          0,
          PenTalkTurn(
            index: turn.index,
            answer: answer.substring(start),
            mode: turn.mode,
            stopped: turn.stopped,
            blockIds: turn.blockIds,
          ),
        );
        break;
      }
      chosen.insert(0, turn);
      chars += answer.length;
    }
    if (chosen.isEmpty) return const [];

    final buffer = StringBuffer()
      ..writeln(
        'Earlier pen-talk turns on this page. Use them only as context for the '
        'new handwriting; do not repeat or re-answer them.',
      )
      ..writeln();
    for (final turn in chosen) {
      buffer.writeln(
        'Turn ${turn.index} (${turn.mode.name}'
        '${turn.stopped ? ', stopped early' : ''}):',
      );
      buffer.writeln(turn.answer.trim());
      buffer.writeln();
    }
    return [
      AiChatMessage(role: 'user', content: buffer.toString().trim()),
      const AiChatMessage(
        role: 'assistant',
        content: 'Understood. I will continue from the newest handwriting on the page.',
      ),
    ];
  }

  static int? _turnOf(Object? raw) {
    if (raw is num) return raw.toInt();
    if (raw is String) return int.tryParse(raw);
    return null;
  }

  static String _blockText(NoteBlock block) => switch (block) {
    TextBlock(:final markdown) => markdown.trim(),
    MathBlock(:final latex) =>
      latex.trim().isEmpty ? '' : '\$\$\n${latex.trim()}\n\$\$',
    ConceptBlock() => '',
  };
}

/// Builds the instruction that accompanies the handwriting image.
///
/// The system prompt sets the pen-pal voice; this text carries the per-turn
/// choices (mode, length, language) and how to read the supplied images.
abstract final class PenTalkPrompt {
  static String textFollowUp(
    String question, {
    required PenTalkLanguage language,
    required PenTalkDetail detail,
  }) => [
    'This is a TEXT-ONLY follow-up. No handwriting or page image is attached. '
        'Use only the selected earlier turn provided as context and the question below. '
        'Do not claim to see handwriting or other page content. '
        'Return Markdown with display math in \$\$ and inline math in \$.',
    if (language == PenTalkLanguage.zh) 'Answer in Chinese.',
    if (language == PenTalkLanguage.en) 'Answer in English.',
    detail == PenTalkDetail.concise
        ? 'Keep the answer concise.'
        : 'Explain in detail.',
    'User question:\n$question',
  ].join('\n\n');

  static String instruction({
    required PenTalkMode mode,
    required PenTalkDetail detail,
    required PenTalkLanguage language,
    bool hasPageContext = false,
    bool isWholePage = false,
  }) {
    final buffer = StringBuffer()
      ..writeln(switch (mode) {
        PenTalkMode.solve =>
          'Answer the handwritten question. Solve it and show the key steps.',
        PenTalkMode.hint =>
          'Give a hint for the handwritten question. Do not reveal the final '
              'answer or the full solution.',
        PenTalkMode.check =>
          'Check the handwritten work. Point to the first incorrect step and '
              'say why; if everything is correct, say so and add the next step.',
        PenTalkMode.explain =>
          'Explain the idea or method behind the handwritten question, with '
              'one small example if it helps.',
      })
      ..writeln(switch (detail) {
        PenTalkDetail.concise =>
          'Keep the reply compact: at most a short paragraph or a few steps.',
        PenTalkDetail.detailed =>
          'Give a complete explanation with all important steps.',
      })
      ..writeln(switch (language) {
        PenTalkLanguage.auto =>
          'Reply in the same language as the handwriting.',
        PenTalkLanguage.zh => 'Reply in Simplified Chinese.',
        PenTalkLanguage.en => 'Reply in English.',
      })
      ..writeln(
        'Return Markdown. Wrap display math in \$\$...\$\$ and inline math in '
        '\$...\$; never use general code fences. The optional sgline-ui and '
        'sgline-compute fences described by the system prompt are the only '
        'exceptions. Do not mention the image or these instructions.',
      );
    if (hasPageContext) {
      buffer.writeln(
        'The first image is the newest handwriting to answer. The second image '
        'is the whole page for context; use it to follow earlier turns but do '
        'not answer it again.',
      );
    } else if (isWholePage) {
      buffer.writeln(
        'The image is the whole page. Answer the most recent handwritten '
        'question on it.',
      );
    } else {
      buffer.writeln('The image contains the handwriting to answer.');
    }
    return buffer.toString().trim();
  }
}

/// The outcome of one streamed pen-talk request.
class PenTalkResult {
  const PenTalkResult({
    required this.raw,
    required this.cleaned,
    required this.chunks,
    required this.model,
    this.error,
    this.interaction,
    this.stopped = false,
  });

  final String raw;
  final String cleaned;
  final List<TranscriptChunk> chunks;
  final String model;
  final String? error;
  final PenTalkInteraction? interaction;

  /// True when [PenTalkSession.cancel] ended the stream early.
  final bool stopped;

  bool get failed => error != null;
  bool get isEmpty => cleaned.trim().isEmpty;
}

/// Owns one streamed request at a time and turns cancellation into a result.
///
/// Crop rendering, block insertion and UI state stay in the feature layer; this
/// class only knows about the transport, the streamed text and its lifecycle.
class PenTalkSession {
  PenTalkSession({Transcriber? transcriber})
    : _transcriber = transcriber ?? Transcriber();

  final Transcriber _transcriber;
  final StringBuffer _buffer = StringBuffer();
  StreamSubscription<String>? _subscription;
  Completer<PenTalkResult>? _completer;
  bool _cancelled = false;
  String _model = '';

  bool get busy => _completer != null && !_completer!.isCompleted;
  String get draft => _buffer.toString();

  Future<PenTalkResult> run({
    required AiConfig config,
    required String apiKey,
    required Uint8List png,
    Uint8List? pagePng,
    required String prompt,
    required String instruction,
    List<AiChatMessage> history = const [],
    void Function(String draft)? onDelta,
  }) {
    if (busy) {
      throw StateError('A pen-talk turn is already running.');
    }
    _buffer.clear();
    _cancelled = false;
    _model = config.effectiveModel;
    final completer = Completer<PenTalkResult>();
    _completer = completer;

    _subscription = _transcriber
        .stream(
          config: config,
          apiKey: apiKey,
          png: png,
          prompt: prompt,
          instruction: instruction,
          history: history,
          contextPng: pagePng,
        )
        .listen(
          (delta) {
            if (_cancelled) return;
            _buffer.write(delta);
            onDelta?.call(_buffer.toString());
          },
          onError: (Object error) {
            if (completer.isCompleted) return;
            _subscription = null;
            completer.complete(_result(error: _message(error)));
          },
          onDone: () {
            if (completer.isCompleted) return;
            _subscription = null;
            completer.complete(_result());
          },
          cancelOnError: true,
        );
    return completer.future;
  }

  /// Ends the current stream. The future returned by [run] completes with the
  /// text received so far and `stopped: true`.
  void cancel() {
    if (!busy) return;
    _cancelled = true;
    // An async* transport can finish its integrity check while cancellation
    // unwinds. Its cancellation future must not leak that expected tail error.
    unawaited(_subscription?.cancel().catchError((Object _) {}));
    _subscription = null;
    final completer = _completer;
    if (completer != null && !completer.isCompleted) {
      completer.complete(_result(stopped: true));
    }
  }

  PenTalkResult _result({String? error, bool stopped = false}) {
    final raw = _buffer.toString();
    final parsed = stopped || error != null
        ? PenTalkInteractiveReply(raw, null)
        : PenTalkInteractiveReply.parse(raw);
    final cleaned = TranscriptNormalizer.clean(
      parsed.body,
      preserveProse: true,
    );
    return PenTalkResult(
      raw: raw,
      cleaned: cleaned,
      chunks: TranscriptNormalizer.split(cleaned),
      model: _model,
      interaction: parsed.interaction,
      error: error,
      stopped: stopped,
    );
  }

  static String _message(Object error) => switch (error) {
    AiFailure(:final message) => message,
    StreamProviderError(:final message) => message,
    _ => '$error',
  };

  void dispose() {
    cancel();
    _cancelled = true;
    // An async* transport can finish its integrity check while cancellation
    // unwinds. Its cancellation future must not leak that expected tail error.
    unawaited(_subscription?.cancel().catchError((Object _) {}));
    _subscription = null;
    _transcriber.dispose();
  }
}
