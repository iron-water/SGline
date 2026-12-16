import 'dart:convert';
import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/services.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';
import 'package:pdf/pdf.dart';
import 'package:pdf/widgets.dart' as pw;
import 'package:share_plus/share_plus.dart';

import '../../core/model/block.dart';
import '../../core/model/note.dart';
import '../../core/model/page.dart';
import '../../core/vault/vault_paths.dart';
import '../../ink/export/svg_exporter.dart';
import '../../ink/render/ink_painter.dart';

/// Writes exports to a temp folder and opens the share sheet.
class ExportService {
  const ExportService._();

  static Future<Directory> _outDir() async {
    final base = await getTemporaryDirectory();
    final dir = Directory(p.join(base.path, 'sgline_export'));
    await dir.create(recursive: true);
    return dir;
  }

  static String _safeName(String title) {
    final cleaned = VaultPaths.folderNameFor(title);
    return cleaned.isEmpty ? 'note' : cleaned;
  }

  /// Returns the file path, or null for clipboard-only exports.
  static Future<String?> export({
    required String kind,
    required NoteDoc doc,
    required NotePage page,
    required int pageNumber,
  }) async {
    if (kind == 'markdown' && !hasMarkdownContent(doc)) {
      throw StateError('No Markdown or LaTeX content has been recognized yet.');
    }
    final dir = await _outDir();
    final base = _safeName(doc.title);
    switch (kind) {
      case 'svg':
        final file = File(p.join(dir.path, '$base-p$pageNumber.svg'));
        await file.writeAsString(
          SvgExporter.page(page, blocks: doc.blocksOn(pageNumber)),
          flush: true,
        );
        await SharePlus.instance.share(ShareParams(files: [XFile(file.path)]));
        return file.path;
      case 'png':
        final image = await InkRasterizer.renderPage(page, scale: 2);
        final bytes = await imageToPng(image);
        image.dispose();
        final file = File(p.join(dir.path, '$base-p$pageNumber.png'));
        await file.writeAsBytes(bytes, flush: true);
        await SharePlus.instance.share(ShareParams(files: [XFile(file.path)]));
        return file.path;
      case 'pdf':
        final file = File(p.join(dir.path, '$base.pdf'));
        await file.writeAsBytes(await renderPdf(doc), flush: true);
        await SharePlus.instance.share(ShareParams(files: [XFile(file.path)]));
        return file.path;
      case 'markdown':
        final markdown = toMarkdown(doc);
        await Clipboard.setData(ClipboardData(text: markdown));
        return 'Copied ${markdown.length} characters';
      case 'html':
        final file = File(p.join(dir.path, '$base.html'));
        await file.writeAsString(await toHtml(doc), flush: true);
        await SharePlus.instance.share(ShareParams(files: [XFile(file.path)]));
        return file.path;
      default:
        return null;
    }
  }

  static Future<Uint8List> imageToPng(ui.Image image) async {
    final data = await image.toByteData(format: ui.ImageByteFormat.png);
    return data!.buffer.asUint8List();
  }

  /// Writes a standalone Markdown file and opens the share sheet.
  ///
  /// Used by the transcription sheet so one tap turns a whole handwritten page
  /// into a `.md` file with `$$…$$` math, without creating note blocks.
  static Future<String> saveMarkdownFile({
    required String title,
    required String markdown,
  }) async {
    final dir = await _outDir();
    final file = File(p.join(dir.path, '${_safeName(title)}.md'));
    await file.writeAsString(markdown, flush: true);
    await SharePlus.instance.share(ShareParams(files: [XFile(file.path)]));
    return file.path;
  }

  static bool hasMarkdownContent(NoteDoc doc) {
    if (doc.looseMarkdown.trim().isNotEmpty) return true;
    return doc.blocks.any(
      (block) => switch (block) {
        TextBlock(:final markdown) => markdown.trim().isNotEmpty,
        MathBlock(:final latex) => latex.trim().isNotEmpty,
        ConceptBlock(:final conceptId) => conceptId.trim().isNotEmpty,
      },
    );
  }

  /// Markdown with anchored blocks flattened into reading order.
  static String toMarkdown(NoteDoc doc) {
    final out = StringBuffer('# ${doc.title}\n\n');
    for (var i = 0; i < doc.pages.length; i++) {
      if (doc.pages.length > 1) out.writeln('## Page ${i + 1}\n');
      for (final block in doc.blocksOn(i + 1)) {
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
    if (doc.looseMarkdown.trim().isNotEmpty) {
      out
        ..writeln()
        ..writeln(doc.looseMarkdown.trim());
    }
    return out.toString();
  }

  /// PDF export: one page per note page, each drawn as a full-bleed raster of
  /// the ink layer at 2x scale.
  ///
  /// Known limitation:
  /// `doc.blocks` (LaTeX/text/pen-talk cards) are not yet composited into PNG
  /// or PDF exports; use Markdown or HTML export for block text and math.
  static Future<Uint8List> renderPdf(NoteDoc doc) async {
    final document = pw.Document();
    for (var i = 0; i < doc.pages.length; i++) {
      final page = doc.pages[i];
      final image = await InkRasterizer.renderPage(page, scale: 2);
      final png = await imageToPng(image);
      image.dispose();
      final memory = pw.MemoryImage(png);
      document.addPage(
        pw.Page(
          pageFormat: PdfPageFormat(page.width, page.height, marginAll: 0),
          build: (context) => pw.FullPage(
            ignoreMargins: true,
            child: pw.Image(memory, fit: pw.BoxFit.fill),
          ),
        ),
      );
    }
    return document.save();
  }

  /// Standalone single-file HTML: each page's ink layer as an embedded PNG,
  /// text/math blocks as real HTML with KaTeX (CDN) typesetting `$$…$$`.
  static Future<String> toHtml(NoteDoc doc) async {
    final pages = <String>[];
    for (var i = 0; i < doc.pages.length; i++) {
      final page = doc.pages[i];
      // Ink layer raster.
      final image = await InkRasterizer.renderPage(page, scale: 2);
      final png = await imageToPng(image);
      image.dispose();
      final dataUri = 'data:image/png;base64,${base64Encode(png)}';

      // Typed blocks in reading order (top-to-bottom, left-to-right).
      final blocks = doc.blocksOn(i + 1).toList()
        ..sort((a, b) {
          final byY = a.rect.y.compareTo(b.rect.y);
          if (byY != 0) return byY;
          return a.rect.x.compareTo(b.rect.x);
        });
      final blockHtml = <String>[];
      for (final block in blocks) {
        switch (block) {
          case MathBlock(:final latex):
            blockHtml.add(
              '<div class="math">\$\$${_escapeHtml(latex)}\$\$</div>',
            );
          case TextBlock(:final markdown):
            blockHtml.add('<div class="text">${_mdLite(markdown)}</div>');
          case ConceptBlock(:final label, :final conceptId):
            blockHtml.add(
              '<div class="concept">⊕ ${_escapeHtml(label.isEmpty ? conceptId : label)}</div>',
            );
        }
      }
      pages.add('''
<section class="page">
  <h2>Page ${i + 1}</h2>
  ${blockHtml.join('\n')}
  <img class="ink" src="$dataUri" alt="handwritten ink page ${i + 1}">
</section>''');
    }
    return _htmlShell(doc.title, pages.join('\n'));
  }

  static String _escapeHtml(String s) => s
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');

  /// Minimal Markdown→HTML for text blocks: paragraphs, **bold**, *italic*,
  /// `code`. Enough for note prose; heavy Markdown belongs in the .md export.
  static String _mdLite(String markdown) {
    final escaped = _escapeHtml(markdown);
    final lines = escaped.split('\n');
    final out = <String>[];
    var inList = false;
    for (final line in lines) {
      final trimmed = line.trim();
      if (trimmed.isEmpty) {
        if (inList) {
          out.add('</ul>');
          inList = false;
        }
        continue;
      }
      if (trimmed.startsWith('- ')) {
        if (!inList) {
          out.add('<ul>');
          inList = true;
        }
        out.add('<li>${trimmed.substring(2)}</li>');
        continue;
      }
      if (inList) {
        out.add('</ul>');
        inList = false;
      }
      final heading = RegExp(r'^(#{1,4})\s+(.*)$').firstMatch(trimmed);
      if (heading != null) {
        final level = heading.group(1)!.length;
        out.add('<h$level>${heading.group(2)}</h$level>');
        continue;
      }
      out.add('<p>${_inlineMd(trimmed)}</p>');
    }
    if (inList) out.add('</ul>');
    return out.join('\n');
  }

  static String _inlineMd(String s) => s
      .replaceAllMapped(
        RegExp(r'\*\*(.+?)\*\*'),
        (m) => '<strong>${m.group(1)}</strong>',
      )
      .replaceAllMapped(RegExp(r'\*(.+?)\*'), (m) => '<em>${m.group(1)}</em>')
      .replaceAllMapped(
        RegExp(r'`(.+?)`'),
        (m) => '<code>${m.group(1)}</code>',
      );

  static String _htmlShell(String title, String body) =>
      '''<!DOCTYPE html>
<html lang="zh">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${_escapeHtml(title)}</title>
<link rel="stylesheet" href="https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/katex.min.css">
<script defer src="https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/katex.min.js"></script>
<script defer src="https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/contrib/auto-render.min.js"
  onload="renderMathInElement(document.body,{delimiters:[
    {left:'\$\$',right:'\$\$',display:true},
    {left:'\\\\(',right:'\\\\)',display:false}]});"></script>
<style>
  body{font-family:Georgia,'Noto Serif',serif;max-width:900px;margin:0 auto;
       padding:32px 20px;background:#faf7f2;color:#1b1a17;}
  h1{font-weight:600;letter-spacing:.5px;}
  .page{margin:40px 0;padding:24px;background:#fff;border-radius:12px;
        box-shadow:0 1px 4px rgba(0,0,0,.08);}
  .page h2{font-size:14px;color:#8a8578;font-weight:600;}
  .ink{width:100%;height:auto;border-radius:8px;margin-top:12px;
       border:1px solid #ece7dd;}
  .math{margin:14px 0;}
  .text{margin:10px 0;line-height:1.7;}
  .concept{margin:8px 0;font-size:14px;color:#5a6b8c;}
  code{background:#f1ede4;padding:1px 5px;border-radius:4px;}
</style>
</head>
<body>
<h1>${_escapeHtml(title)}</h1>
$body
</body>
</html>
''';
}
