// 파일 의도: 평가 기회 캡슐의 광고 보상 버튼이 넓은 터치 영역과 즉시 로딩 피드백을 지키는지 검증한다.
// 보장 대상: '+'뿐 아니라 남은 횟수·충전 시간을 눌러도 요청되고, 요청 중에는 진행 표시와 중복 탭 차단이 있으며,
// 최대 기회일 때는 버튼이 없다.

import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:lingko_app/widgets/progress_panel.dart';

Widget _panel({
  required int remaining,
  Future<void> Function()? onRequestAdReward,
}) {
  return MaterialApp(
    home: Scaffold(
      body: Center(
        child: SizedBox(
          width: 220,
          child: ProgressPanel(
            remaining: remaining,
            limit: 5,
            timeUntilNextRefill: const Duration(minutes: 42, seconds: 18),
            onRefillDue: () {},
            onRequestAdReward: onRequestAdReward,
          ),
        ),
      ),
    ),
  );
}

void main() {
  testWidgets('tapping the remaining count also requests an ad reward', (
    WidgetTester tester,
  ) async {
    var requests = 0;
    await tester.pumpWidget(
      _panel(remaining: 3, onRequestAdReward: () async => requests++),
    );

    await tester.tap(find.text('3/5'));
    await tester.pumpAndSettle();

    expect(requests, 1);
  });

  testWidgets('ad button covers count and plus with at least 44px height', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(
      _panel(remaining: 3, onRequestAdReward: () async {}),
    );

    final button = tester.getSize(
      find.byKey(const ValueKey('practice-energy-ad-button')),
    );
    expect(button.height, greaterThanOrEqualTo(44));
    // 예전에는 '+' 자리 44px 정사각형뿐이었다. 숫자 폭까지 포함해 그보다 넓어야 한다
    expect(button.width, greaterThan(60));
  });

  testWidgets('shows loading immediately and ignores taps until request ends', (
    WidgetTester tester,
  ) async {
    final pending = Completer<void>();
    var requests = 0;
    await tester.pumpWidget(
      _panel(
        remaining: 3,
        onRequestAdReward: () {
          requests++;
          return pending.future;
        },
      ),
    );

    await tester.tap(find.byKey(const ValueKey('practice-energy-ad-button')));
    await tester.pump();

    expect(
      find.byKey(const ValueKey('practice-energy-ad-loading')),
      findsOneWidget,
    );
    expect(find.byIcon(Icons.add_rounded), findsNothing);

    await tester.tap(find.byKey(const ValueKey('practice-energy-ad-button')));
    await tester.pump();
    expect(requests, 1);

    pending.complete();
    await tester.pumpAndSettle();

    expect(
      find.byKey(const ValueKey('practice-energy-ad-loading')),
      findsNothing,
    );
    expect(find.byIcon(Icons.add_rounded), findsOneWidget);
  });

  testWidgets('loading state is announced to screen readers', (
    WidgetTester tester,
  ) async {
    final semantics = tester.ensureSemantics();
    final pending = Completer<void>();
    await tester.pumpWidget(
      _panel(remaining: 3, onRequestAdReward: () => pending.future),
    );
    // 버튼 label은 캡슐 접근성 문장(Practice energy …)과 합쳐져 읽히므로 포함 여부로 본다
    expect(find.bySemanticsLabel(RegExp('Add one practice')), findsOneWidget);

    await tester.tap(find.byKey(const ValueKey('practice-energy-ad-button')));
    await tester.pump();

    expect(find.bySemanticsLabel(RegExp('Loading ad')), findsOneWidget);
    pending.complete();
    await tester.pumpAndSettle();
    semantics.dispose();
  });

  testWidgets('maximum energy hides the ad button', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(
      _panel(remaining: 5, onRequestAdReward: () async {}),
    );

    expect(
      find.byKey(const ValueKey('practice-energy-ad-button')),
      findsNothing,
    );
    expect(find.text('MAX'), findsOneWidget);
  });
}
