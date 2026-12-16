import 'dart:convert';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../../core/compute/answer_ui.dart';
import '../../ink/input/pointer_claims.dart';
import 'compute_scope.dart';
import 'math_block_view.dart';
import 'note_markdown.dart';
import 'pen_talk_interaction_view.dart';

/// Renders a finished ```sgline-compute or ```sgline-ui fence.
///
/// Needs an [AnswerHost] above it for the scope its calculations and sliders
/// share. Every card repaints on its own: a slider drag or a new result never
/// rebuilds the surrounding paper.
class AnswerFence extends StatelessWidget {
  const AnswerFence({
    super.key,
    required this.lang,
    required this.content,
    this.fontSize = 15,
  });

  final String lang;
  final String content;
  final double fontSize;

  @override
  Widget build(BuildContext context) {
    final host = AnswerHost.maybeOf(context);
    if (host == null) {
      return NoteCodeBlock(code: content, label: lang, fontSize: fontSize);
    }
    if (lang == 'sgline-compute') {
      return RepaintBoundary(
        child: _ComputeCard(
          id: host.scope.computeIdFor(content) ?? computeIdOf(content) ?? 'c0',
          content: content,
          scope: host.scope,
          fontSize: fontSize,
        ),
      );
    }
    final (spec, error) = UiSpec.parse(
      content,
      sharedVariables: host.scope.variableNames,
    );
    if (spec == null) {
      return NoteCodeBlock(
        code: content,
        label: 'sgline-ui · $error',
        fontSize: fontSize,
      );
    }
    String? source(String named) =>
        named.isNotEmpty ? named : host.scope.defaultSourceFor(content);
    final child = switch (spec) {
      PlotSpec() => _PlotCard(
        spec: spec,
        scope: host.scope,
        resultId: spec.exprs.isNotEmpty
            ? ComputeScope.plotId(spec)
            : source(spec.source),
        fontSize: fontSize,
      ),
      SliderSpec() => _SliderControl(
        spec: spec,
        scope: host.scope,
        fontSize: fontSize,
      ),
      RevealSpec() => _RevealCard(spec: spec, fontSize: fontSize),
      ChoiceSpec(:final interaction) => ClaimsInkPointers(
        child: PenTalkInteractionView(interaction: interaction),
      ),
      ButtonsSpec() => _Buttons(spec: spec, onAsk: host.onAsk),
      ResultSpec() => _ResultCard(
        spec: spec,
        scope: host.scope,
        resultId: source(spec.source),
        fontSize: fontSize,
      ),
    };
    return RepaintBoundary(child: child);
  }
}

class _Card extends StatelessWidget {
  const _Card({required this.child});
  final Widget child;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: scheme.surfaceContainerHighest.withValues(alpha: 0.45),
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: scheme.outlineVariant.withValues(alpha: .6)),
      ),
      child: child,
    );
  }
}

class _ComputeCard extends StatefulWidget {
  const _ComputeCard({
    required this.id,
    required this.content,
    required this.scope,
    required this.fontSize,
  });
  final String id, content;
  final ComputeScope scope;
  final double fontSize;

  @override
  State<_ComputeCard> createState() => _ComputeCardState();
}

class _ComputeCardState extends State<_ComputeCard> {
  var _open = false;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final small = TextStyle(
      fontSize: widget.fontSize * .8,
      color: scheme.onSurfaceVariant,
    );
    return ValueListenableBuilder(
      valueListenable: widget.scope.result(widget.id),
      builder: (context, state, _) {
        final failed = state.status == ComputeStatus.failed;
        final status = switch (state.status) {
          ComputeStatus.waiting || ComputeStatus.running => '计算中…',
          ComputeStatus.done => '已计算',
          ComputeStatus.failed => state.message ?? '计算出错',
        };
        return Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          mainAxisSize: MainAxisSize.min,
          children: [
            ClaimsInkPointers(
              child: InkWell(
                borderRadius: BorderRadius.circular(6),
                onTap: () => setState(() => _open = !_open),
                child: Padding(
                  padding: const EdgeInsets.symmetric(vertical: 4),
                  child: Row(
                    children: [
                      Icon(
                        failed ? Icons.error_outline : Icons.functions,
                        size: widget.fontSize,
                        color: failed ? scheme.error : scheme.primary,
                      ),
                      const SizedBox(width: 6),
                      Expanded(
                        child: Text(
                          '计算 ${widget.id} · $status',
                          style: small.copyWith(
                            color: failed ? scheme.error : null,
                          ),
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                      Text(_open ? '收起代码' : '查看代码', style: small),
                    ],
                  ),
                ),
              ),
            ),
            if (_open || failed)
              NoteCodeBlock(
                code: widget.content,
                fontSize: widget.fontSize * .9,
              ),
          ],
        );
      },
    );
  }
}

class _SliderControl extends StatelessWidget {
  const _SliderControl({
    required this.spec,
    required this.scope,
    required this.fontSize,
  });
  final SliderSpec spec;
  final ComputeScope scope;
  final double fontSize;

  @override
  Widget build(BuildContext context) {
    final variable = scope.variable(spec.variable);
    if (variable == null) return const SizedBox.shrink();
    final divisions = spec.step > 0
        ? ((spec.max - spec.min) / spec.step).round().clamp(1, 1000)
        : null;
    final digits = spec.step >= 1 ? 0 : (spec.step >= .1 || spec.step == 0 ? 2 : 3);
    return ValueListenableBuilder(
      valueListenable: variable,
      builder: (context, value, _) => Row(
        children: [
          Text(
            '${spec.label.isEmpty ? spec.variable : spec.label} = '
            '${value.toStringAsFixed(digits)}',
            style: TextStyle(fontSize: fontSize * .9),
          ),
          Expanded(
            child: ClaimsInkPointers(
              child: Slider(
                value: value.clamp(spec.min, spec.max),
                min: spec.min,
                max: spec.max,
                divisions: divisions,
                onChanged: (v) => scope.setVariable(spec.variable, v),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

/// Normalised plot data: series of polylines with gaps.
class _Series {
  _Series(this.label, this.points);
  final String label;
  final List<Offset?> points;

  static List<_Series>? from(Object? value) {
    List<Offset?>? pts(Object? raw) {
      if (raw is! List) return null;
      return [
        for (final p in raw.take(5000))
          p is List &&
                  p.length >= 2 &&
                  p[0] is num &&
                  p[1] is num &&
                  (p[0] as num).isFinite &&
                  (p[1] as num).isFinite
              ? Offset((p[0] as num).toDouble(), (p[1] as num).toDouble())
              : null,
      ];
    }

    if (value is Map && value['series'] is List) {
      final out = <_Series>[];
      for (final s in (value['series'] as List).take(6)) {
        final p = s is Map ? pts(s['points']) : null;
        if (p != null) out.add(_Series('${(s as Map)['label'] ?? ''}', p));
      }
      return out;
    }
    final single = pts(value is Map ? value['points'] : value);
    return single == null ? null : [_Series('', single)];
  }
}

class _PlotCard extends StatelessWidget {
  const _PlotCard({
    required this.spec,
    required this.scope,
    required this.resultId,
    required this.fontSize,
  });
  final PlotSpec spec;
  final ComputeScope scope;
  final String? resultId;
  final double fontSize;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final id = resultId;
    return _Card(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        mainAxisSize: MainAxisSize.min,
        children: [
          if (spec.title.isNotEmpty)
            Padding(
              padding: const EdgeInsets.only(bottom: 6),
              child: RichNoteText(markdown: spec.title, fontSize: fontSize),
            ),
          LayoutBuilder(
            builder: (context, constraints) {
              final height = (constraints.maxWidth * .6).clamp(160.0, 300.0);
              if (id == null) {
                return SizedBox(
                  height: height,
                  child: const Center(child: Text('没有可绘制的数据')),
                );
              }
              return ValueListenableBuilder(
                valueListenable: scope.result(id),
                builder: (context, state, _) {
                  final series = state.status == ComputeStatus.done
                      ? _Series.from(state.value)
                      : null;
                  return SizedBox(
                    height: height,
                    width: double.infinity,
                    child: series != null
                        ? CustomPaint(
                            painter: _PlotPainter(
                              series: series,
                              spec: spec,
                              scheme: scheme,
                              fontSize: fontSize * .7,
                              fromFormulas: spec.exprs.isNotEmpty,
                            ),
                          )
                        : Center(
                            child: Text(
                              switch (state.status) {
                                ComputeStatus.failed =>
                                  state.message ?? '计算出错',
                                ComputeStatus.done => '数据格式无法绘制',
                                _ => '计算中…',
                              },
                              style: TextStyle(
                                fontSize: fontSize * .85,
                                color: state.status == ComputeStatus.failed
                                    ? scheme.error
                                    : scheme.onSurfaceVariant,
                              ),
                            ),
                          ),
                  );
                },
              );
            },
          ),
          for (final control in spec.controls)
            _SliderControl(spec: control, scope: scope, fontSize: fontSize),
        ],
      ),
    );
  }
}

class _PlotPainter extends CustomPainter {
  _PlotPainter({
    required this.series,
    required this.spec,
    required this.scheme,
    required this.fontSize,
    required this.fromFormulas,
  });

  final List<_Series> series;
  final PlotSpec spec;
  final ColorScheme scheme;
  final double fontSize;
  final bool fromFormulas;

  @override
  void paint(Canvas canvas, Size size) {
    final all = [for (final s in series) ...s.points.whereType<Offset>()];
    var (x0, x1) = spec.x;
    if (!fromFormulas && all.isNotEmpty) {
      x0 = all.map((p) => p.dx).reduce(math.min);
      x1 = all.map((p) => p.dx).reduce(math.max);
    }
    var (y0, y1) = spec.y ?? _yRange(all);
    if (x1 - x0 < 1e-9) (x0, x1) = (x0 - 1, x1 + 1);
    if (y1 - y0 < 1e-9) (y0, y1) = (y0 - 1, y1 + 1);
    const pad = 4.0;
    // The x range labels get their own strip under the plot so they never
    // sit on top of the y labels in the corner.
    final strip = fontSize * 1.5;
    final w = size.width - 2 * pad, h = size.height - 2 * pad - strip;
    Offset map(Offset p) => Offset(
      pad + (p.dx - x0) / (x1 - x0) * w,
      pad + (1 - (p.dy - y0) / (y1 - y0)) * h,
    );

    final grid = Paint()
      ..color = scheme.outlineVariant.withValues(alpha: .45)
      ..strokeWidth = .6;
    final axis = Paint()
      ..color = scheme.onSurfaceVariant
      ..strokeWidth = 1;
    final xs = _ticks(x0, x1), ys = _ticks(y0, y1);
    for (final x in xs) {
      final p = map(Offset(x, y0)).dx;
      canvas.drawLine(Offset(p, pad), Offset(p, pad + h), grid);
    }
    for (final y in ys) {
      final p = map(Offset(x0, y)).dy;
      canvas.drawLine(Offset(pad, p), Offset(pad + w, p), grid);
    }
    if (x0 <= 0 && 0 <= x1) {
      final p = map(Offset(0, y0)).dx;
      canvas.drawLine(Offset(p, pad), Offset(p, pad + h), axis);
    }
    if (y0 <= 0 && 0 <= y1) {
      final p = map(Offset(x0, 0)).dy;
      canvas.drawLine(Offset(pad, p), Offset(pad + w, p), axis);
    }
    final labelStyle = TextStyle(
      fontSize: fontSize,
      color: scheme.onSurfaceVariant,
    );
    void label(String text, Offset at, {bool right = false}) {
      final tp = TextPainter(
        text: TextSpan(text: text, style: labelStyle),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(canvas, right ? at - Offset(tp.width, 0) : at);
      tp.dispose();
    }

    label(_fmt(x0), Offset(pad, pad + h + 2));
    label(_fmt(x1), Offset(pad + w, pad + h + 2), right: true);
    label(_fmt(y1), Offset(pad + 2, pad + 2));
    label(_fmt(y0), Offset(pad + 2, pad + h - fontSize * 1.4));

    final colors = [
      scheme.primary,
      scheme.tertiary,
      scheme.secondary,
      scheme.error,
      scheme.primaryContainer,
      scheme.onSurface,
    ];
    canvas.save();
    canvas.clipRect(Rect.fromLTWH(pad, pad, w, h));
    for (var i = 0; i < series.length; i++) {
      final line = Paint()
        ..color = colors[i % colors.length]
        ..strokeWidth = 2
        ..style = PaintingStyle.stroke
        ..strokeJoin = StrokeJoin.round;
      final path = Path();
      var pen = false;
      for (final p in series[i].points) {
        // Gaps at undefined points and at jumps far outside the view (1/x).
        if (p == null || p.dy.abs() > 1e6) {
          pen = false;
          continue;
        }
        final q = map(p);
        pen ? path.lineTo(q.dx, q.dy) : path.moveTo(q.dx, q.dy);
        pen = true;
      }
      canvas.drawPath(path, line);
    }
    canvas.restore();
  }

  static (double, double) _yRange(List<Offset> points) {
    if (points.isEmpty) return (-1, 1);
    final ys = [for (final p in points) p.dy]..sort();
    // Ignore the extreme 2% so a pole does not flatten the rest.
    final cut = (ys.length * .02).floor();
    var lo = ys[cut], hi = ys[ys.length - 1 - cut];
    final span = hi - lo;
    return (lo - span * .08, hi + span * .08);
  }

  static List<double> _ticks(double a, double b) {
    final raw = (b - a) / 5;
    final mag = math.pow(10, (math.log(raw) / math.ln10).floor()).toDouble();
    final step = [1, 2, 5, 10].map((m) => m * mag).firstWhere((s) => s >= raw);
    return [
      for (var t = (a / step).ceil() * step; t <= b; t += step) t,
    ];
  }

  static String _fmt(double v) {
    if (v == v.roundToDouble() && v.abs() < 1e6) return v.toStringAsFixed(0);
    return v.toStringAsPrecision(3);
  }

  @override
  bool shouldRepaint(_PlotPainter old) =>
      old.series != series || old.scheme != scheme || old.spec != spec;
}

class _RevealCard extends StatefulWidget {
  const _RevealCard({required this.spec, required this.fontSize});
  final RevealSpec spec;
  final double fontSize;

  @override
  State<_RevealCard> createState() => _RevealCardState();
}

class _RevealCardState extends State<_RevealCard> {
  var _shown = 0;

  @override
  Widget build(BuildContext context) {
    final steps = widget.spec.steps;
    return _Card(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        mainAxisSize: MainAxisSize.min,
        children: [
          for (var i = 0; i < _shown; i++) ...[
            Text(
              steps[i].label,
              style: TextStyle(
                fontSize: widget.fontSize * .85,
                fontWeight: FontWeight.w700,
              ),
            ),
            const SizedBox(height: 2),
            RichNoteText(markdown: steps[i].body, fontSize: widget.fontSize),
            const SizedBox(height: 8),
          ],
          Align(
            alignment: Alignment.centerLeft,
            child: ClaimsInkPointers(
              child: TextButton.icon(
                icon: Icon(
                  _shown < steps.length ? Icons.expand_more : Icons.expand_less,
                ),
                label: Text(
                  _shown < steps.length ? steps[_shown].label : '收起',
                ),
                onPressed: () => setState(
                  () => _shown = _shown < steps.length ? _shown + 1 : 0,
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _Buttons extends StatelessWidget {
  const _Buttons({required this.spec, required this.onAsk});
  final ButtonsSpec spec;
  final void Function(String question)? onAsk;

  @override
  Widget build(BuildContext context) => ClaimsInkPointers(
    child: Wrap(
      spacing: 8,
      runSpacing: 6,
      children: [
        for (final item in spec.items)
          OutlinedButton(
            onPressed: onAsk == null ? null : () => onAsk!(item.ask),
            child: Text(item.label),
          ),
      ],
    ),
  );
}

class _ResultCard extends StatelessWidget {
  const _ResultCard({
    required this.spec,
    required this.scope,
    required this.resultId,
    required this.fontSize,
  });
  final ResultSpec spec;
  final ComputeScope scope;
  final String? resultId;
  final double fontSize;

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final id = resultId;
    final style = TextStyle(fontSize: fontSize, color: scheme.onSurface);
    return _Card(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        mainAxisSize: MainAxisSize.min,
        children: [
          if (spec.label.isNotEmpty) ...[
            RichNoteText(
              markdown: spec.label,
              fontSize: fontSize * .9,
              style: TextStyle(color: scheme.onSurfaceVariant),
            ),
            const SizedBox(height: 4),
          ],
          if (id == null)
            Text('没有对应的计算', style: style)
          else
            ValueListenableBuilder(
              valueListenable: scope.result(id),
              builder: (context, state, _) => switch (state.status) {
                ComputeStatus.done => _value(context, state.value, style),
                ComputeStatus.failed => Text(
                  state.message ?? '计算出错',
                  style: style.copyWith(color: scheme.error),
                ),
                _ => Text('计算中…', style: style),
              },
            ),
        ],
      ),
    );
  }

  Widget _value(BuildContext context, Object? value, TextStyle style) {
    final scheme = Theme.of(context).colorScheme;
    String cell(Object? v) => switch (v) {
      final String s => s,
      final num n when n == n.roundToDouble() && n.abs() < 1e15 =>
        n.toInt().toString(),
      final num n => n.toStringAsPrecision(6),
      _ => jsonEncode(v),
    };
    // Rows of cells: a table, first row as header when it is all text.
    if (value is List &&
        value.isNotEmpty &&
        value.length <= 200 &&
        value.every((r) => r is List && r.isNotEmpty)) {
      final rows = value.cast<List>();
      final columns = rows.map((r) => r.length).reduce(math.max).clamp(1, 12);
      final header = rows.first.every((c) => c is String);
      return Table(
        border: TableBorder.all(color: scheme.outlineVariant, width: .8),
        children: [
          for (var r = 0; r < rows.length; r++)
            TableRow(
              decoration: header && r == 0
                  ? BoxDecoration(color: scheme.surfaceContainerHighest)
                  : null,
              children: [
                for (var c = 0; c < columns; c++)
                  Padding(
                    padding: const EdgeInsets.all(4),
                    child: RichNoteText(
                      markdown: c < rows[r].length ? cell(rows[r][c]) : '',
                      fontSize: fontSize * .9,
                      style: style,
                    ),
                  ),
              ],
            ),
        ],
      );
    }
    if (value is Map && value.length <= 40) {
      return RichNoteText(
        markdown: [
          for (final e in value.entries) '**${e.key}**: ${cell(e.value)}',
        ].join('\n'),
        fontSize: fontSize,
        style: style,
      );
    }
    return RichNoteText(markdown: cell(value), fontSize: fontSize, style: style);
  }
}
