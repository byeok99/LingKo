// 파일 의도: 평균 점수 요약 응답 파싱이 null 평균을 0점과 구분하고, 지난주 대비를 두 기간 모두 있을 때만 계산하는지 검증한다.

import 'package:flutter_test/flutter_test.dart';
import 'package:lingko_app/models/practice_summary.dart';

void main() {
  test('missing or null averages stay null instead of zero', () {
    final summary = PracticeSummary.fromJson(const {
      'totalPractices': 2,
      'averageScore': 74,
      'averageAccuracy': null,
      'recentPractices': 0,
    });

    expect(summary.totalPractices, 2);
    expect(summary.averageScore, 74);
    expect(summary.averageAccuracy, isNull);
    expect(summary.averageFluency, isNull);
    expect(summary.recentAverage, isNull);
    expect(summary.weeklyChange, isNull);
  });

  test('weekly change is recent minus previous average', () {
    final summary = PracticeSummary.fromJson(const {
      'totalPractices': 5,
      'recentAverage': 70,
      'previousAverage': 76,
    });

    expect(summary.weeklyChange, -6);
  });
}
