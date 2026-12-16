import 'dart:convert';

import '../ai/pen_talk_interaction.dart';
import 'js_sandbox.dart';

/// Declarative components an AI answer may contain, as ```sgline-ui fences.
///
/// Every spec is data: it is validated against size limits here and never
/// executed. Calculations live in ```sgline-compute fences and run in the
/// QuickJS sandbox; components only render their results.
sealed class UiSpec {
  const UiSpec();

  static const maxBytes = 8 << 10;

  /// Parses one fence body. [sharedVariables] lists slider variable names
  /// declared in sibling `sgline-ui` blocks of the same answer.
  static (UiSpec?, String?) parse(
    String source, {
    Set<String> sharedVariables = const {},
  }) {
    if (utf8.encode(source).length > maxBytes) return (null, '组件定义过长');
    final Object? json;
    try {
      json = jsonDecode(source);
    } on FormatException catch (e) {
      return (null, 'JSON 无效：${e.message}');
    }
    if (json is! Map) return (null, '组件必须是 JSON 对象');
    try {
      final spec = switch (json['type']) {
        'plot' => PlotSpec._(json, sharedVariables: sharedVariables),
        'slider' => SliderSpec._(json),
        'reveal' => RevealSpec._(json),
        'choice' || 'self_test' => ChoiceSpec._(json),
        'buttons' => ButtonsSpec._(json),
        'result' => ResultSpec._(json),
        final type => throw _Invalid('未知组件类型：$type'),
      };
      return (spec, null);
    } on _Invalid catch (e) {
      return (null, e.message);
    }
  }

  /// Sliders this component declares (standalone or plot controls).
  List<SliderSpec> get sliders => const [];
}

class _Invalid implements Exception {
  _Invalid(this.message);
  final String message;
}

String _text(Map json, String key, {int max = 400, bool required = true}) {
  final value = json[key];
  if (value == null && !required) return '';
  if (value is! String || (required && value.trim().isEmpty)) {
    throw _Invalid('缺少文字字段 "$key"');
  }
  if (value.length > max) throw _Invalid('"$key" 过长');
  return value;
}

double _num(Map json, String key, {double? fallback}) {
  final value = json[key];
  if (value is num && value.isFinite) return value.toDouble();
  if (value == null && fallback != null) return fallback;
  throw _Invalid('缺少数值字段 "$key"');
}

(double, double)? _range(Map json, String key) {
  final value = json[key];
  if (value == null) return null;
  if (value is! List ||
      value.length != 2 ||
      value.any((v) => v is! num || !v.isFinite) ||
      (value[0] as num) >= (value[1] as num)) {
    throw _Invalid('"$key" 应为 [最小值, 最大值]');
  }
  return ((value[0] as num).toDouble(), (value[1] as num).toDouble());
}

List<Map> _list(Map json, String key, {int min = 1, int max = 8}) {
  final value = json[key];
  if (value is! List || value.length < min || value.length > max) {
    throw _Invalid('"$key" 应为 $min–$max 项的列表');
  }
  if (value.any((v) => v is! Map)) throw _Invalid('"$key" 的每一项应为对象');
  return value.cast<Map>();
}

/// A variable bound to formulas and compute blocks of the same answer.
class SliderSpec extends UiSpec {
  SliderSpec._(Map json)
    : variable = _text(json, 'var', max: 32),
      min = _num(json, 'min'),
      max = _num(json, 'max'),
      label = _text(json, 'label', max: 60, required: false),
      step = _num(json, 'step', fallback: 0),
      value = _num(json, 'value', fallback: double.nan) {
    if (!JsSandbox.isValidInputName(variable) ||
        variable == 'x' ||
        PlotSpec._functions.contains(variable) ||
        variable.startsWith('__')) {
      throw _Invalid('变量名无效：$variable');
    }
    if (min >= max) throw _Invalid('slider 的 min 必须小于 max');
    if (step < 0 || step > max - min) throw _Invalid('slider 的 step 无效');
  }

  final String variable, label;
  final double min, max, step, value;

  double get initial => value.isNaN ? min : value.clamp(min, max).toDouble();

  @override
  List<SliderSpec> get sliders => [this];
}

/// A function graph: from formulas in `x`, or from a compute block's data.
class PlotSpec extends UiSpec {
  PlotSpec._(Map json, {Set<String> sharedVariables = const {}})
    : source = _text(json, 'source', max: 32, required: false),
      title = _text(json, 'title', max: 80, required: false),
      x = _range(json, 'x') ?? (-5, 5),
      y = _range(json, 'y'),
      exprs = _exprs(json['expr']),
      controls = [
        for (final c in json['controls'] is List
            ? _list(json, 'controls', min: 0, max: 4)
            : const <Map>[])
          SliderSpec._(c),
      ] {
    if (exprs.isEmpty && source.isEmpty) {
      throw _Invalid('plot 需要 expr 或 source');
    }
    final names = {
      ...sharedVariables,
      for (final c in controls) c.variable,
    };
    for (final e in exprs) {
      _checkExpr(e, names);
    }
  }

  final String source, title;
  final (double, double) x;
  final (double, double)? y;
  final List<String> exprs;
  final List<SliderSpec> controls;

  @override
  List<SliderSpec> get sliders => controls;

  static List<String> _exprs(Object? value) {
    if (value == null) return const [];
    final list = value is String ? [value] : value;
    if (list is! List || list.length > 4 || list.any((e) => e is! String)) {
      throw _Invalid('"expr" 应为公式或最多 4 个公式的列表');
    }
    return [for (final e in list) (e as String).trim()];
  }

  static const _functions = {
    'sin', 'cos', 'tan', 'asin', 'acos', 'atan', 'sinh', 'cosh', 'tanh', //
    'exp', 'ln', 'log', 'log2', 'log10', 'sqrt', 'cbrt', 'abs', 'floor',
    'ceil', 'round', 'sign', 'min', 'max', 'pow', 'pi', 'e',
  };

  static void _checkExpr(String expr, Set<String> variables) {
    if (expr.isEmpty || expr.length > 200) throw _Invalid('公式为空或过长');
    if (!RegExp(r'^[0-9A-Za-z_+\-*/^().,\s]+$').hasMatch(expr)) {
      throw _Invalid('公式含不支持的字符：$expr');
    }
    for (final m in RegExp(r'[A-Za-z_][A-Za-z0-9_]*').allMatches(expr)) {
      final name = m[0]!;
      if (name != 'x' &&
          !_functions.contains(name) &&
          !variables.contains(name)) {
        throw _Invalid('公式里的 "$name" 不是 x、已知函数或滑块变量');
      }
    }
  }

  /// A compute body sampling every formula over [x]. [variables] are the
  /// answer's slider names, which the scope passes in as parameters, so the
  /// script's own top-level names all start with `__` (no slider may).
  String exprScript(List<String> variables) {
    final fns = jsonEncode([
      for (final e in exprs) e.replaceAll('^', '**'),
    ]);
    return '''
const {sin, cos, tan, asin, acos, atan, sinh, cosh, tanh, exp, log2, log10,
  sqrt, cbrt, abs, floor, ceil, round, sign, min, max, pow} = Math;
const pi = Math.PI, e = Math.E, ln = Math.log, log = Math.log;
const __names = ${jsonEncode(variables)};
const __values = [${variables.join(', ')}];
const __x0 = ${x.$1}, __x1 = ${x.$2}, __n = 240;
return { series: $fns.map((src) => {
  const f = Function("x", "sin", "cos", "tan", "asin", "acos", "atan",
    "sinh", "cosh", "tanh", "exp", "log2", "log10", "sqrt", "cbrt", "abs",
    "floor", "ceil", "round", "sign", "min", "max", "pow", "pi", "e", "ln",
    "log", ...__names, "return (" + src + ");");
  const points = [];
  for (let i = 0; i <= __n; i++) {
    const x = __x0 + (__x1 - __x0) * i / __n;
    const y = f(x, sin, cos, tan, asin, acos, atan, sinh, cosh, tanh, exp,
      log2, log10, sqrt, cbrt, abs, floor, ceil, round, sign, min, max, pow,
      pi, e, ln, log, ...__values);
    points.push(Number.isFinite(y) ? [x, y] : null);
  }
  return { label: src, points };
}) };
''';
  }
}

/// Hints or a step-by-step solution, opened one step at a time.
class RevealSpec extends UiSpec {
  RevealSpec._(Map json)
    : steps = json['steps'] != null
          ? [
              for (final s in _list(json, 'steps', max: 10))
                (
                  label: _text(s, 'label', max: 60),
                  body: _text(s, 'body', max: 1200),
                ),
            ]
          : [
              (
                label: _text(json, 'label', max: 60),
                body: _text(json, 'body', max: 1200),
              ),
            ];

  final List<({String label, String body})> steps;
}

/// Multiple choice, checked locally. Same rules as the older self-test.
class ChoiceSpec extends UiSpec {
  factory ChoiceSpec._(Map json) {
    final interaction = PenTalkInteraction.fromJson({
      'type': 'self_test',
      'question': json['question'],
      'choices': json['choices'],
      'correctIndex': json['answer'] ?? json['correctIndex'],
      'explanation': json['explanation'] ?? '',
    });
    if (interaction == null) throw _Invalid('choice 的题目、选项或答案无效');
    return ChoiceSpec.__(interaction);
  }
  const ChoiceSpec.__(this.interaction);

  final PenTalkInteraction interaction;
}

/// Suggested follow-up questions; a tap asks one.
class ButtonsSpec extends UiSpec {
  ButtonsSpec._(Map json)
    : items = [
        for (final b in _list(json, 'items', max: 4))
          (label: _text(b, 'label', max: 40), ask: _text(b, 'ask', max: 400)),
      ];

  final List<({String label, String ask})> items;
}

/// A compute block's value: a number, text, key/value pairs or a table.
class ResultSpec extends UiSpec {
  ResultSpec._(Map json)
    : source = _text(json, 'source', max: 32, required: false),
      label = _text(json, 'label', max: 80, required: false);

  final String source, label;
}

/// Reads an optional `// @id name` first line of a compute block.
String? computeIdOf(String body) {
  final m = RegExp(
    r'^\s*//\s*@id\s+([A-Za-z_][A-Za-z0-9_-]{0,31})',
  ).firstMatch(body);
  return m?[1];
}

/// Space a component takes on the paper at [width], for placement before it
/// renders. Generous: overlap is worse than a gap.
double estimateComponentHeight(String lang, String content, double width) {
  if (lang == 'sgline-compute') return 44;
  final (spec, error) = UiSpec.parse(content);
  if (spec == null) return 60 + 20.0 * '\n'.allMatches(content).length;
  double text(String s) =>
      24.0 * ((s.runes.length * 9.5) / width).ceil().clamp(1, 40);
  return switch (spec) {
    PlotSpec(:final controls) =>
      (width * 0.6).clamp(160.0, 300.0) + 40 + 56.0 * controls.length,
    SliderSpec() => 64,
    RevealSpec(:final steps) => 52 + text(steps.first.body),
    ChoiceSpec(:final interaction) =>
      60 +
          text(interaction.question) +
          interaction.choices.fold(0.0, (h, c) => h + text(c) + 16),
    ButtonsSpec(:final items) => 24 + 48.0 * ((items.length + 1) ~/ 2),
    ResultSpec() => 96,
  };
}
