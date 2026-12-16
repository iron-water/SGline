import 'dart:async';

import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sgline/core/ai/answer_blocks.dart';
import 'package:sgline/core/ai/transcript.dart';
import 'package:sgline/core/compute/answer_ui.dart';
import 'package:sgline/core/compute/js_sandbox.dart';
import 'package:sgline/features/editor/compute_scope.dart';
import 'package:sgline/features/editor/pen_talk_layout.dart';
import 'package:sgline/features/editor/streaming_answer_body.dart';
import 'package:sgline/ink/input/pointer_claims.dart';

final _noEngine = JsSandbox.isAvailable
    ? false
    : 'QuickJS sandbox library not built; run tool\\build_js_sandbox_host.cmd';

const _plot =
    '{"type":"plot","expr":"a*x^2","x":[-2,2],"controls":[{"type":"slider","var":"a","min":0.5,"max":3,"step":0.5,"value":2}]}';

/// The sandbox answers from a real isolate; widget tests run on fake time.
/// Alternate real waits with pumps until the round trips have finished.
Future<void> settle(WidgetTester tester) async {
  for (var i = 0; i < 20; i++) {
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 50)),
    );
    await tester.pump();
  }
}

Future<JsResult> _sync(String body, Map<String, Object?> inputs) async =>
    JsSandbox.runSync(body, inputs: inputs);

void main() {
  group('component specs', () {
    String? error(String json) => UiSpec.parse(json).$2;

    test('valid specs parse', () {
      expect(UiSpec.parse(_plot).$1, isA<PlotSpec>());
      expect(error('{"type":"slider","var":"n","min":1,"max":12,"step":1}'), isNull);
      expect(error('{"type":"reveal","steps":[{"label":"提示","body":"\$x\$"}]}'), isNull);
      expect(error('{"type":"choice","question":"Q","choices":["A","B"],"answer":1}'), isNull);
      expect(error('{"type":"buttons","items":[{"label":"再来","ask":"再举一例"}]}'), isNull);
      expect(error('{"type":"result","source":"subs"}'), isNull);
      // The older self-test schema still works.
      expect(
        UiSpec.parse('{"type":"self_test","question":"Q","choices":["A","B"],"correctIndex":0,"explanation":""}').$1,
        isA<ChoiceSpec>(),
      );
    });

    test('anything that is not plain data or a safe formula is rejected', () {
      expect(error('not json'), contains('JSON'));
      expect(error('{"type":"script","code":"x"}'), contains('未知'));
      expect(error('{"type":"plot","expr":"alert(1)"}'), contains('alert'));
      expect(error('{"type":"plot","expr":"x\\"; fetch(\\"u\\")"}'), isNotNull);
      expect(error('{"type":"plot","expr":"constructor.constructor"}'), isNotNull);
      expect(error('{"type":"plot","expr":"b*x"}'), contains('"b"'));
      expect(error('{"type":"slider","var":"e","min":0,"max":1}'), contains('变量名'));
      expect(error('{"type":"slider","var":"a","min":2,"max":1}'), isNotNull);
      expect(error('{"type":"plot"}'), contains('expr'));
      expect(error('{"type":"buttons","items":[]}'), isNotNull);
      expect(error('{"type":"reveal","label":"x","body":"${'y' * 2000}"}'), contains('过长'));
    });

    test('placement reserves real height for components', () {
      final chunk = TranscriptChunk.text('看图：\n\n```sgline-ui\n$_plot\n```\n');
      expect(PenTalkLayout.estimateHeight(chunk, 470), greaterThan(300));
      final plain = TranscriptChunk.text('看图：');
      expect(PenTalkLayout.estimateHeight(plain, 470), lessThan(60));
    });
  });

  group('compute scope', skip: _noEngine, () {
    test('formula plots run in the sandbox with slider values', () async {
      final scope = ComputeScope(runner: _sync);
      addTearDown(scope.dispose);
      scope.sync(AnswerBlockParser.parse('```sgline-ui\n$_plot\n```\n'));
      final spec = UiSpec.parse(_plot).$1! as PlotSpec;
      final result = scope.result(ComputeScope.plotId(spec));
      await pumpEventQueue();
      expect(result.value.status, ComputeStatus.done, reason: '${result.value.message}');
      final points = ((result.value.value! as Map)['series'] as List).single['points'] as List;
      expect(points, hasLength(241));
      expect(points.first, [-2, 8]); // a = 2
      scope.setVariable('a', 0.5);
      await pumpEventQueue();
      final again = ((result.value.value! as Map)['series'] as List).single['points'] as List;
      expect(again.first, [-2, 2]);
    });

    test('formulas work whatever the other sliders are called', () async {
      final scope = ComputeScope(runner: _sync);
      addTearDown(scope.dispose);
      const plot =
          '{"type":"plot","expr":["sin(k*x)","cos(x)"],"x":[-3,3],"controls":[{"type":"slider","var":"k","min":0.5,"max":4,"value":1}]}';
      scope.sync(AnswerBlockParser.parse(
        // Names the formula script also uses internally, plus the loop index.
        '```sgline-ui\n{"type":"slider","var":"n","min":2,"max":24,"value":12}\n```\n\n'
        '```sgline-ui\n{"type":"slider","var":"i","min":0,"max":1}\n```\n\n'
        '```sgline-ui\n$plot\n```\n',
      ));
      final id = ComputeScope.plotId(UiSpec.parse(plot).$1! as PlotSpec);
      await pumpEventQueue();
      final state = scope.result(id).value;
      expect(state.status, ComputeStatus.done, reason: state.message);
      expect(((state.value! as Map)['series'] as List), hasLength(2));
    });

    test('a slider feeds a named compute block; components find it', () async {
      final scope = ComputeScope(runner: _sync);
      addTearDown(scope.dispose);
      const answer = '''
```sgline-ui
{"type":"slider","var":"n","min":1,"max":12,"step":1,"value":6}
```

```sgline-compute
// @id subs
const out = [];
for (let d = 1; d <= n; d++) if (n % d === 0) out.push(d);
return out;
```

```sgline-ui
{"type":"result","label":"子群的阶"}
```
''';
      scope.sync(AnswerBlockParser.parse(answer));
      expect(
        scope.defaultSourceFor('{"type":"result","label":"子群的阶"}'),
        'subs',
      );
      await pumpEventQueue();
      expect(scope.result('subs').value.value, [1, 2, 3, 6]);
      scope.setVariable('n', 12);
      await pumpEventQueue();
      expect(scope.result('subs').value.value, [1, 2, 3, 4, 6, 12]);
    });

    test('only the newest value runs after a burst of slider changes', () async {
      final runs = <Object?>[];
      final gate = Completer<void>();
      final scope = ComputeScope(
        runner: (body, inputs) async {
          runs.add(inputs['a']);
          if (runs.length == 1) await gate.future;
          return JsResult.ok(inputs['a']);
        },
      );
      addTearDown(scope.dispose);
      scope.sync(AnswerBlockParser.parse(
        '```sgline-ui\n{"type":"slider","var":"a","min":0,"max":10,"value":1}\n```\n\n'
        '```sgline-compute\nreturn a;\n```\n',
      ));
      await pumpEventQueue();
      for (var v = 2; v <= 9; v++) {
        scope.setVariable('a', v.toDouble());
      }
      gate.complete();
      await pumpEventQueue();
      expect(runs, [1.0, 9.0]);
      expect(scope.result('c0').value.value, 9.0);
    });

    test('a failing calculation reports why', () async {
      final scope = ComputeScope(runner: _sync);
      addTearDown(scope.dispose);
      scope.sync(AnswerBlockParser.parse('```sgline-compute\nwhile (true) {}\n```\n'));
      await pumpEventQueue();
      expect(scope.result('c0').value.status, ComputeStatus.failed);
      expect(scope.result('c0').value.message, contains('超时'));
    });
  });

  testWidgets('a control claims the pen before the canvas sees it', (tester) async {
    final canvasDowns = <bool>[];
    await tester.pumpWidget(
      Directionality(
        textDirection: TextDirection.ltr,
        child: Listener(
          behavior: HitTestBehavior.opaque,
          onPointerDown: (e) => canvasDowns.add(InkPointerClaims.take(e.pointer)),
          child: Align(
            alignment: Alignment.topLeft,
            child: ClaimsInkPointers(
              child: GestureDetector(
                onTap: () {},
                child: const SizedBox(width: 100, height: 100),
              ),
            ),
          ),
        ),
      ),
    );
    final onControl = await tester.startGesture(
      const Offset(50, 50),
      kind: PointerDeviceKind.stylus,
    );
    await onControl.up();
    final onPaper = await tester.startGesture(
      const Offset(400, 400),
      kind: PointerDeviceKind.stylus,
    );
    await onPaper.up();
    expect(canvasDowns, [true, false]);
  });

  testWidgets(
    'streaming: a finished calculation runs while the answer still arrives',
    skip: _noEngine != false,
    (tester) async {
      Widget body(String text) => MaterialApp(
        home: Scaffold(
          body: SingleChildScrollView(
            child: SizedBox(width: 480, child: StreamingAnswerBody(text: text)),
          ),
        ),
      );
      const head = '因数：\n\n```sgline-compute\nreturn [["d","n/d"],[1,6],[2,3]];\n```\n\n'
          '```sgline-ui\n{"type":"result","label":"因数表"}\n```\n\n还在写';
      await tester.pumpWidget(body('$head\n\n```sgline-ui\n{"type":"plot"'));
      expect(find.text('正在生成交互组件…'), findsOneWidget);
      await settle(tester);
      expect(find.textContaining('已计算'), findsOneWidget);
      expect(find.byType(Table), findsOneWidget);
      expect(find.text('n/d', findRichText: true), findsOneWidget);
      await tester.pumpWidget(
        body('$head\n\n```sgline-ui\n$_plot\n```\n'),
      );
      await settle(tester);
      expect(find.byType(Slider), findsOneWidget);
      expect(find.text('a = 2.00'), findsOneWidget);
      expect(find.text('正在生成交互组件…'), findsNothing);
      expect(tester.takeException(), isNull);
    },
  );
}
