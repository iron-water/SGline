import 'dart:async';

import 'package:flutter/services.dart';

class StylusButtonBridge {
  StylusButtonBridge({
    this.channel = const EventChannel('sgline/stylus_buttons'),
  });

  final EventChannel channel;
  StreamSubscription<Object?>? _subscription;

  void listen({required void Function(OffsetEvent event) onEvent}) {
    _subscription ??= channel.receiveBroadcastStream().listen((raw) {
      if (raw is! Map) return;
      final x = (raw['x'] as num?)?.toDouble();
      final y = (raw['y'] as num?)?.toDouble();
      final time = (raw['time'] as num?)?.toInt();
      if (x == null || y == null) return;
      onEvent(
        OffsetEvent(
          type: raw['type'] as String? ?? '',
          buttons: (raw['buttons'] as num?)?.toInt() ?? 0,
          position: Offset(x, y),
          pointerId: (raw['pointerId'] as num?)?.toInt(),
          sequence: (raw['sequence'] as num?)?.toInt(),
          time: time == null ? null : DateTime.fromMillisecondsSinceEpoch(time),
        ),
      );
    });
  }

  Future<void> dispose() async {
    await _subscription?.cancel();
    _subscription = null;
  }
}

class OffsetEvent {
  const OffsetEvent({
    required this.type,
    required this.buttons,
    required this.position,
    this.pointerId,
    this.sequence,
    this.time,
  });

  final String type;
  final int buttons;
  final Offset position;
  final int? pointerId;
  final int? sequence;
  final DateTime? time;

  OffsetEvent copyWith({Offset? position}) => OffsetEvent(
    type: type,
    buttons: buttons,
    position: position ?? this.position,
    pointerId: pointerId,
    sequence: sequence,
    time: time,
  );
}
