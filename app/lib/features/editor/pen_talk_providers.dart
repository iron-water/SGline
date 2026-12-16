import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../core/ai/pen_talk.dart';

/// One streaming session for the app scope, so the HTTP client survives note
/// switches. Widget tests override this with a scripted session.
final penTalkSessionProvider = Provider<PenTalkSession>((ref) {
  final session = PenTalkSession();
  ref.onDispose(session.dispose);
  return session;
});
