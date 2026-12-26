import 'package:JsxposedX/core/transport/android_desktop_bridge_server.dart';
import 'package:JsxposedX/features/home/presentation/widgets/connection_panel.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets('separate HTTP and WS counts, update and tap', (tester) async {
    final activity = AndroidDesktopBridgeServer.instance.activity;
    final old = activity.value;
    addTearDown(() => activity.value = old);
    activity.value = (ws: 1, http: 2);
    var taps = 0;
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: Center(
          child: SizedBox(
            width: 420,
            child: ConnectionPanel(onOpen: () => taps++),
          ),
        ),
      ),
    ));
    expect(find.text('2'), findsOneWidget);
    expect(find.text('1'), findsOneWidget);
    expect(tester.getSize(find.byType(ConnectionPanel)).height, inInclusiveRange(130, 145));
    await tester.tap(find.text('HTTP'));
    expect(taps, 1);
    activity.value = (ws: 0, http: 2);
    await tester.pump();
    expect(find.textContaining('Recent'), findsOneWidget);
    activity.value = (ws: 0, http: 0);
    await tester.pump();
    expect(find.textContaining('Idle'), findsOneWidget);
  });

  testWidgets('large text and 3 digits on narrow screens', (tester) async {
    final activity = AndroidDesktopBridgeServer.instance.activity;
    final old = activity.value;
    addTearDown(() => activity.value = old);
    activity.value = (ws: 42, http: 256);
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: MediaQuery(
          data: const MediaQueryData(textScaler: TextScaler.linear(1.5)),
          child: const SizedBox(width: 280, child: ConnectionPanel()),
        ),
      ),
    ));
    expect(tester.takeException(), isNull);
    expect(find.text('256'), findsOneWidget);
    expect(find.text('42'), findsOneWidget);
    expect(find.text('Settings'), findsNothing);
  });
}
