import 'dart:convert';
import 'dart:io';

import '../vault/atomic_file.dart';

/// A reusable LaTeX snippet. [latex] may contain `#` markers: the first `#`
/// becomes the cursor position on insert.
class MathTemplate {
  const MathTemplate({required this.name, required this.latex});

  final String name;
  final String latex;

  Map<String, Object?> toJson() => {'name': name, 'latex': latex};

  factory MathTemplate.fromJson(Map<String, Object?> json) => MathTemplate(
    name: json['name'] is String ? json['name'] as String : '?',
    latex: json['latex'] is String ? json['latex'] as String : '',
  );
}

/// Built-in templates. Beyond the symbol palette's basic structures, these are
/// the "one tap inserts a whole construct" building blocks.
const builtinMathTemplates = <MathTemplate>[
  MathTemplate(
    name: '矩阵',
    latex: r'\begin{bmatrix} # & 0 \\ 0 & 1 \end{bmatrix}',
  ),
  MathTemplate(
    name: '行列式',
    latex: r'\begin{vmatrix} # & 0 \\ 0 & 1 \end{vmatrix}',
  ),
  MathTemplate(name: '方程组', latex: r'\begin{cases} # \\  \end{cases}'),
  MathTemplate(
    name: '分段函数',
    latex: r'f(x)=\begin{cases} #, & x\ge 0 \\ 0, & x<0 \end{cases}',
  ),
  MathTemplate(
    name: '对齐推导',
    latex: r'\begin{aligned} # &= {} \\ &= {} \end{aligned}',
  ),
  MathTemplate(name: '极限', latex: r'\lim_{n \to \infty} #'),
  MathTemplate(name: '定积分', latex: r'\int_{a}^{b} # \, dx'),
  MathTemplate(name: '二重积分', latex: r'\iint_{D} # \, dx\,dy'),
  MathTemplate(name: '级数', latex: r'\sum_{n=1}^{\infty} #'),
  MathTemplate(name: '求和', latex: r'\sum_{i=1}^{n} #'),
  MathTemplate(name: '连乘', latex: r'\prod_{i=1}^{n} #'),
  MathTemplate(name: '下标记号', latex: r'x_{1}, x_{2}, \ldots, x_{#}'),
  MathTemplate(name: '范数', latex: r'\left\| # \right\|'),
  MathTemplate(name: '取模', latex: r'\left. # \right)_{\!p}'),
  MathTemplate(name: '商群', latex: r'{#} / {N}'),
  MathTemplate(name: '同构', latex: r'# \cong G'),
  MathTemplate(
    name: '证明结尾',
    latex: r'\begin{aligned}\ # \qquad\blacksquare\end{aligned}',
  ),
];

/// User-defined templates, persisted in the vault so they survive reinstalls
/// and travel with the user's data. Missing/invalid file = built-ins only.
class MathTemplateStore {
  MathTemplateStore._(this._file, this._custom);

  final File _file;
  List<MathTemplate> _custom;

  /// Loads the store for a vault; falls back to built-ins-only when [vaultRoot]
  /// is null (no vault yet) — the sheet then just hides user management.
  static Future<MathTemplateStore?> loadForVault(String? vaultRoot) async {
    if (vaultRoot == null || vaultRoot.isEmpty) return null;
    return load(vaultRoot);
  }

  static Future<MathTemplateStore> load(String vaultRoot) async {
    final file = File(
      '$vaultRoot${Platform.pathSeparator}.sgline'
      '${Platform.pathSeparator}math_templates.json',
    );
    List<MathTemplate> custom = const [];
    if (await file.exists()) {
      try {
        final raw = jsonDecode(await file.readAsString());
        if (raw is List) {
          custom = [
            for (final item in raw)
              if (item is Map)
                MathTemplate.fromJson(item.cast<String, Object?>()),
          ];
        }
      } on FormatException {
        // Fall back to built-ins; a bad file is overwritten on next save.
      }
    }
    return MathTemplateStore._(file, List.of(custom));
  }

  /// Built-ins first, then the user's own.
  List<MathTemplate> get all => [...builtinMathTemplates, ..._custom];

  List<MathTemplate> get custom => List.unmodifiable(_custom);

  Future<void> add(String name, String latex) async {
    _custom = [
      ..._custom.where((t) => t.name != name),
      MathTemplate(name: name, latex: latex),
    ];
    await _save();
  }

  Future<void> remove(String name) async {
    _custom = [..._custom.where((t) => t.name != name)];
    await _save();
  }

  bool isCustom(MathTemplate t) =>
      _custom.any((c) => c.name == t.name && c.latex == t.latex);

  Future<void> _save() => AtomicFile.writeString(
    _file,
    jsonEncode([for (final t in _custom) t.toJson()]),
  );
}

/// Turns a template into (text, cursorOffset): the first `#` in the latex is
/// replaced and the cursor lands where it was. No `#` → cursor at the end.
(String, int) templateInsertPosition(String latex) {
  final i = latex.indexOf('#');
  if (i < 0) return (latex, latex.length);
  return (latex.replaceRange(i, i + 1, ''), i);
}
