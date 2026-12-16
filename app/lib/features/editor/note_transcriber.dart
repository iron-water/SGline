import 'dart:async';
import 'dart:typed_data';
import 'dart:ui' show ImageByteFormat, Rect;

import '../../core/ai/ai_config.dart';
import '../../core/ai/transcriber.dart';
import '../../core/ai/transcript.dart';
import '../../core/model/block.dart';
import '../../core/model/note.dart';
import '../../core/model/page.dart';
import '../../ink/render/ink_painter.dart';

/// One page's outcome in a whole-note transcription.
class PageTranscript {
  const PageTranscript({
    required this.pageNumber,
    required this.result,
    this.error,
    this.skipped = false,
  });

  final int pageNumber;
  final TranscriptionResult? result;
  final String? error;

  /// True when the page had no ink, so no request was made.
  final bool skipped;

  bool get ok => result != null && error == null;
}

class NoteTranscriptionProgress {
  const NoteTranscriptionProgress({
    required this.completed,
    required this.total,
    required this.pageNumber,
    this.partialText = '',
  });

  final int completed;
  final int total;
  final int pageNumber;
  final String partialText;

  double get fraction => total == 0 ? 0 : completed / total;
}

/// Transcribes every inked page of a note, one request per page, and merges the
/// results into a single Markdown document.
///
/// Cancelling stops after the page in flight; pages already done are returned
/// so the caller can still offer a partial export. Nothing is written to the
/// note itself — this is a read-only export path.
class NoteTranscriber {
  NoteTranscriber({required this.transcriber});

  final Transcriber transcriber;
  bool _cancelled = false;

  bool get isCancelled => _cancelled;

  void cancel() => _cancelled = true;

  /// Runs the export. [onProgress] fires when a page starts and on every stream
  /// chunk, so the UI can show a live draft.
  Future<List<PageTranscript>> run({
    required NoteDoc doc,
    required AiConfig config,
    required String apiKey,
    required String prompt,
    void Function(NoteTranscriptionProgress)? onProgress,
  }) async {
    final outcomes = <PageTranscript>[];
    final total = doc.pages.length;
    var completed = 0;

    for (var i = 0; i < doc.pages.length; i++) {
      if (_cancelled) break;
      final page = doc.pages[i];
      final pageNumber = i + 1;
      if (page.strokes.isEmpty) {
        outcomes.add(
          PageTranscript(pageNumber: pageNumber, result: null, skipped: true),
        );
        completed++;
        onProgress?.call(
          NoteTranscriptionProgress(
            completed: completed,
            total: total,
            pageNumber: pageNumber,
          ),
        );
        continue;
      }

      onProgress?.call(
        NoteTranscriptionProgress(
          completed: completed,
          total: total,
          pageNumber: pageNumber,
        ),
      );

      try {
        final png = await _render(page);
        final buffer = StringBuffer();
        await for (final delta in transcriber.stream(
          config: config,
          apiKey: apiKey,
          png: png,
          prompt: prompt,
        )) {
          if (_cancelled) break;
          buffer.write(delta);
          onProgress?.call(
            NoteTranscriptionProgress(
              completed: completed,
              total: total,
              pageNumber: pageNumber,
              partialText: buffer.toString(),
            ),
          );
        }
        if (_cancelled) {
          // Keep what arrived; the page is reported as partial by the caller
          // because the note export will be marked incomplete.
          final cleaned = TranscriptNormalizer.clean(buffer.toString());
          outcomes.add(
            PageTranscript(
              pageNumber: pageNumber,
              result: TranscriptionResult(
                raw: buffer.toString(),
                cleaned: cleaned,
                chunks: TranscriptNormalizer.split(cleaned),
                issues: const [],
                repaired: false,
                model: config.effectiveModel,
              ),
            ),
          );
          break;
        }
        final cleaned = TranscriptNormalizer.clean(buffer.toString());
        outcomes.add(
          PageTranscript(
            pageNumber: pageNumber,
            result: TranscriptionResult(
              raw: buffer.toString(),
              cleaned: cleaned,
              chunks: TranscriptNormalizer.split(cleaned),
              issues: [
                if (cleaned.trim().isEmpty)
                  'The model returned nothing for this page.',
                for (final chunk in TranscriptNormalizer.split(cleaned))
                  if (chunk.kind == TranscriptChunkKind.math)
                    ...LatexSanity.problems(chunk.content),
              ],
              repaired: false,
              model: config.effectiveModel,
            ),
          ),
        );
      } on AiFailure catch (e) {
        outcomes.add(
          PageTranscript(
            pageNumber: pageNumber,
            result: null,
            error: e.message,
          ),
        );
      } on Exception catch (e) {
        outcomes.add(
          PageTranscript(pageNumber: pageNumber, result: null, error: '$e'),
        );
      }
      completed++;
      onProgress?.call(
        NoteTranscriptionProgress(
          completed: completed,
          total: total,
          pageNumber: pageNumber,
        ),
      );
    }
    return outcomes;
  }

  Future<Uint8List> _render(NotePage page) async {
    final image = await InkRasterizer.renderRegion(
      page,
      Rect.fromLTWH(0, 0, page.width, page.height),
      scale: 2,
    );
    final data = await image.toByteData(format: ImageByteFormat.png);
    image.dispose();
    return data!.buffer.asUint8List();
  }
}

/// Merges per-page transcripts into one document.
///
/// Failed or skipped pages leave a short HTML comment so the reader knows the
/// page exists and why it is missing, instead of silently losing content.
String mergeNoteMarkdown({
  required NoteDoc doc,
  required List<PageTranscript> pages,
  bool includeExistingBlocks = true,
}) {
  final out = StringBuffer('# ${doc.title}\n\n');
  final byPage = {for (final p in pages) p.pageNumber: p};

  for (var i = 0; i < doc.pages.length; i++) {
    final pageNumber = i + 1;
    final entry = byPage[pageNumber];
    final hasBlocks = doc.blocksOn(pageNumber).isNotEmpty;

    if (doc.pages.length > 1) out.writeln('## Page $pageNumber\n');

    if (entry == null) {
      out
        ..writeln('<!-- page $pageNumber: not transcribed -->')
        ..writeln();
    } else if (entry.error != null) {
      out
        ..writeln(
          '<!-- page $pageNumber: transcription failed — ${entry.error} -->',
        )
        ..writeln();
    } else if (entry.skipped) {
      if (!hasBlocks || !includeExistingBlocks) {
        out
          ..writeln('<!-- page $pageNumber: blank -->')
          ..writeln();
      }
    } else if (entry.result != null) {
      final text = entry.result!.cleaned.trim();
      if (text.isNotEmpty) {
        out
          ..writeln(text)
          ..writeln();
      }
    }

    // Typed/formula blocks the user already created are still part of the note.
    if (includeExistingBlocks && hasBlocks) {
      for (final block in doc.blocksOn(pageNumber)) {
        switch (block) {
          case MathBlock(:final latex):
            out
              ..writeln('\$\$')
              ..writeln(latex)
              ..writeln('\$\$')
              ..writeln();
          case TextBlock(:final markdown):
            out
              ..writeln(markdown)
              ..writeln();
          case ConceptBlock(:final label, :final conceptId):
            out.writeln('- Concept: ${label.isEmpty ? conceptId : label}');
        }
      }
    }
  }

  if (doc.looseMarkdown.trim().isNotEmpty) {
    out
      ..writeln()
      ..writeln(doc.looseMarkdown.trim());
  }
  return out.toString();
}
