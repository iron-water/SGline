import 'dart:convert';

class PenTalkInteractiveReply {
  const PenTalkInteractiveReply(this.body, this.interaction);
  final String body;
  final PenTalkInteraction? interaction;
  static PenTalkInteractiveReply parse(String raw) {
    final match = RegExp(
      r'```(?:sgline-interaction|json)\s*\n([\s\S]*?)\n```\s*$',
    ).firstMatch(raw);
    if (match == null) return PenTalkInteractiveReply(raw, null);
    try {
      final interaction = PenTalkInteraction.fromJson(
        jsonDecode(match.group(1)!),
      );
      if (interaction == null) return PenTalkInteractiveReply(raw, null);
      return PenTalkInteractiveReply(
        raw.substring(0, match.start).trimRight(),
        interaction,
      );
    } on FormatException {
      return PenTalkInteractiveReply(raw, null);
    }
  }
}

/// A small, inert interaction stored with the answer. No scripts, URLs or tool calls.
class PenTalkInteraction {
  const PenTalkInteraction({
    required this.question,
    required this.choices,
    required this.correctIndex,
    required this.explanation,
  });
  final String question;
  final List<String> choices;
  final int correctIndex;
  final String explanation;

  static PenTalkInteraction? fromJson(Object? value) {
    if (value is! Map || value['type'] != 'self_test') return null;
    final question = value['question'];
    final options = value['choices'];
    final correct = value['correctIndex'];
    final explanation = value['explanation'];
    bool unsafeText(String text, int maxLines) =>
        text.contains('<!--') ||
        text.contains('-->') ||
        text.split(RegExp(r'\r\n|\r|\n')).length > maxLines;

    if (question is! String ||
        question.trim().isEmpty ||
        question.length > 400 ||
        unsafeText(question, 4) ||
        options is! List ||
        options.length < 2 ||
        options.length > 5 ||
        options.any(
          (x) =>
              x is! String ||
              x.trim().isEmpty ||
              x.length > 160 ||
              unsafeText(x, 2),
        ) ||
        correct is! int ||
        correct < 0 ||
        correct >= options.length ||
        explanation is! String ||
        explanation.length > 600 ||
        unsafeText(explanation, 8)) {
      return null;
    }
    return PenTalkInteraction(
      question: question,
      choices: List<String>.unmodifiable(options),
      correctIndex: correct,
      explanation: explanation,
    );
  }

  Map<String, Object?> toJson() => {
    'type': 'self_test',
    'question': question,
    'choices': choices,
    'correctIndex': correctIndex,
    'explanation': explanation,
  };
}
