import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';

import '../../core/ai/answer_blocks.dart';
import '../../core/compute/answer_ui.dart';
import '../../core/compute/js_sandbox.dart';

/// One sandbox for every answer in the app. Scripts run one at a time on its
/// background isolate; identical runs come from its cache.
final JsSandbox answerSandbox = JsSandbox();

typedef ComputeRunner =
    Future<JsResult> Function(String body, Map<String, Object?> inputs);

enum ComputeStatus { waiting, running, done, failed }

@immutable
class ComputeState {
  const ComputeState(this.status, {this.value, this.message});
  static const waiting = ComputeState(ComputeStatus.waiting);

  final ComputeStatus status;
  final Object? value;
  final String? message;
}

/// The variables and calculations of one answer.
///
/// Sliders write variables; every compute block (and every plot formula)
/// re-runs with the current values. Only the newest run of a block counts:
/// while one is in flight, further changes coalesce into a single rerun.
class ComputeScope {
  ComputeScope({ComputeRunner? runner})
    : _runner =
          runner ?? ((body, inputs) => answerSandbox.run(body, inputs: inputs));

  final ComputeRunner _runner;
  final _vars = <String, ValueNotifier<double>>{};
  final _bodies = <String, String>{};
  final _results = <String, ValueNotifier<ComputeState>>{};
  final _plots = <String, PlotSpec>{};
  final _computeIds = <String, String>{};
  final _running = <String>{};
  final _dirty = <String>{};

  /// Compute ids and ui-fence contents, in answer order.
  var _order = <(bool, String)>[];
  String? _synced;
  var _disposed = false;

  /// Registers the closed compute and ui blocks of the answer. Cheap when
  /// nothing changed; safe to call from build (runs start in a microtask).
  void sync(List<AnswerBlock> blocks) {
    final signature = [
      for (final b in blocks)
        if (b.closed && (b.isCompute || b.isUi)) '${b.lang}\u0000${b.content}',
    ].join('\u0001');
    if (signature == _synced) return;
    _synced = signature;
    final order = <(bool, String)>[];
    var n = 0;
    final changed = <String>{};
    final specs = <UiSpec>[];
    final uiContents = <String>[];
    for (final b in blocks) {
      if (!b.closed) continue;
      if (b.isCompute) {
        final id = computeIdOf(b.content) ?? 'c${n++}';
        order.add((true, id));
        _computeIds[b.content] = id;
        if (_bodies[id] != b.content) {
          _bodies[id] = b.content;
          changed.add(id);
        }
      } else if (b.isUi) {
        order.add((false, b.content));
        uiContents.add(b.content);
      }
    }
    _order = order;
    // Pass 1: register standalone sliders (and already-valid specs) first so
    // sibling `plot` formulas can reference answer-level slider variables.
    final shared = <String>{..._vars.keys};
    var newVariable = false;
    final deferred = <String>[];
    for (final content in uiContents) {
      final (spec, _) = UiSpec.parse(content, sharedVariables: shared);
      if (spec != null) {
        specs.add(spec);
        for (final slider in spec.sliders) {
          shared.add(slider.variable);
          if (!_vars.containsKey(slider.variable)) {
            _vars[slider.variable] = ValueNotifier(slider.initial);
            newVariable = true;
          }
        }
      } else {
        deferred.add(content);
      }
    }
    // Pass 2: re-parse blocks that may have appeared before a sibling slider.
    for (final content in deferred) {
      final (spec, _) = UiSpec.parse(content, sharedVariables: shared);
      if (spec == null) continue;
      specs.add(spec);
      for (final slider in spec.sliders) {
        if (!_vars.containsKey(slider.variable)) {
          _vars[slider.variable] = ValueNotifier(slider.initial);
          newVariable = true;
        }
      }
    }
    for (final spec in specs.whereType<PlotSpec>()) {
      if (spec.exprs.isEmpty) continue;
      final id = plotId(spec);
      _plots[id] = spec;
      final body = spec.exprScript(_varNames);
      if (_bodies[id] != body) {
        _bodies[id] = body;
        changed.add(id);
      }
    }
    // A new variable changes the parameters every block receives.
    if (newVariable) changed.addAll(_bodies.keys);
    for (final id in changed) {
      scheduleMicrotask(() => _run(id));
    }
  }

  List<String> get _varNames => _vars.keys.toList()..sort();

  /// Names of all slider variables declared across this answer.
  Set<String> get variableNames => Set.unmodifiable(_vars.keys);

  /// Result id for a plot drawn from formulas.
  static String plotId(PlotSpec spec) =>
      'expr:${spec.x}:${spec.exprs.join('\u0000')}';

  ValueListenable<double>? variable(String name) => _vars[name];

  void setVariable(String name, double value) {
    final v = _vars[name];
    if (v == null || v.value == value) return;
    v.value = value;
    for (final id in _bodies.keys) {
      _run(id);
    }
  }

  ValueListenable<ComputeState> result(String id) =>
      _results.putIfAbsent(id, () => ValueNotifier(ComputeState.waiting));

  /// The compute block a component reads when it names none: the nearest
  /// one before it in the answer, else the first after it.
  String? defaultSourceFor(String uiContent) {
    final at = _order.indexWhere((e) => !e.$1 && e.$2 == uiContent);
    if (at < 0) return _order.where((e) => e.$1).firstOrNull?.$2;
    for (var i = at - 1; i >= 0; i--) {
      if (_order[i].$1) return _order[i].$2;
    }
    for (var i = at + 1; i < _order.length; i++) {
      if (_order[i].$1) return _order[i].$2;
    }
    return null;
  }

  bool hasCompute(String id) => _bodies.containsKey(id);

  /// The id a compute block with this body was registered under.
  String? computeIdFor(String body) => _computeIds[body];

  Future<void> _run(String id) async {
    if (_disposed) return;
    final body = _bodies[id];
    if (body == null) return;
    if (_running.contains(id)) {
      _dirty.add(id);
      return;
    }
    _running.add(id);
    final notifier = result(id) as ValueNotifier<ComputeState>;
    if (notifier.value.status != ComputeStatus.done) {
      notifier.value = const ComputeState(ComputeStatus.running);
    }
    final inputs = {for (final n in _varNames) n: _vars[n]!.value};
    final r = await _runner(body, inputs);
    _running.remove(id);
    if (_disposed) return;
    notifier.value = r.ok
        ? ComputeState(ComputeStatus.done, value: r.value)
        : ComputeState(ComputeStatus.failed, message: _describe(r));
    if (_dirty.remove(id)) unawaited(_run(id));
  }

  static String _describe(JsResult r) => switch (r.error) {
    JsErrorKind.timeout => '计算超时（超过 200 ms）',
    JsErrorKind.memory => '计算占用内存过多',
    JsErrorKind.stack => '递归过深',
    JsErrorKind.output => '结果过大',
    JsErrorKind.unavailable => '本设备无法运行计算',
    _ => r.message ?? '计算出错',
  };

  void dispose() {
    _disposed = true;
    for (final v in _vars.values) {
      v.dispose();
    }
    for (final r in _results.values) {
      r.dispose();
    }
  }
}

/// Supplies the compute scope and follow-up action to answer components.
class AnswerHost extends InheritedWidget {
  const AnswerHost({
    super.key,
    required this.scope,
    this.onAsk,
    required super.child,
  });

  final ComputeScope scope;

  /// Asks a follow-up about this answer; null while it is still streaming.
  final void Function(String question)? onAsk;

  static AnswerHost? maybeOf(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<AnswerHost>();

  @override
  bool updateShouldNotify(AnswerHost old) =>
      scope != old.scope || onAsk != old.onAsk;
}
