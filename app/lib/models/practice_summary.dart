// 파일 의도: 서버가 전체 연습 기록으로 집계한 평균 점수 요약(GET /api/evaluations/me/summary)을 표현한다.

/// 기록 탭 요약 카드가 쓰는 평균 점수 요약.
///
/// 기록 목록은 한 번에 최대 50건만 받으므로 앱이 평균을 내지 않고 서버 집계를 그대로 쓴다.
/// 평균 값이 null이면 0점이 아니라 "계산할 기록이 없다"는 뜻이라, 화면은 0으로 그리지 않고 '—'로 보이거나 숨긴다.
class PracticeSummary {
  const PracticeSummary({
    required this.totalPractices,
    required this.averageScore,
    required this.averageAccuracy,
    required this.averageFluency,
    required this.averageCompleteness,
    required this.recentPractices,
    required this.recentAverage,
    required this.previousAverage,
  });

  /// 응답 필드가 없거나(서버가 null 필드를 생략) 숫자가 아니면 null로 읽는다. count는 0으로 읽는다.
  factory PracticeSummary.fromJson(Map<String, Object?> json) {
    return PracticeSummary(
      totalPractices: _countValue(json['totalPractices']),
      averageScore: _scoreValue(json['averageScore']),
      averageAccuracy: _scoreValue(json['averageAccuracy']),
      averageFluency: _scoreValue(json['averageFluency']),
      averageCompleteness: _scoreValue(json['averageCompleteness']),
      recentPractices: _countValue(json['recentPractices']),
      recentAverage: _scoreValue(json['recentAverage']),
      previousAverage: _scoreValue(json['previousAverage']),
    );
  }

  /// 전체 연습 횟수. 0이면 평균은 모두 null이다.
  final int totalPractices;

  /// 전체 기록 종합 점수 평균(0~100). 기록이 없으면 null.
  final int? averageScore;

  /// 세부 점수 평균. 세부 점수가 저장되지 않은 과거 기록은 빼고 계산하며, 하나도 없으면 null.
  final int? averageAccuracy;
  final int? averageFluency;

  /// 서버 completeness 평균. 화면 라벨은 'Full sentence'다.
  final int? averageCompleteness;

  /// 최근 7일(지금부터 7×24시간) 연습 횟수와 종합 점수 평균. 그 기간 기록이 없으면 평균은 null.
  final int recentPractices;
  final int? recentAverage;

  /// 직전 7일(7~14일 전) 종합 점수 평균. 없으면 null.
  final int? previousAverage;

  /// 최근 7일 평균 - 직전 7일 평균. 두 기간 중 하나라도 기록이 없으면 비교할 수 없어 null.
  int? get weeklyChange {
    final recent = recentAverage;
    final previous = previousAverage;
    if (recent == null || previous == null) {
      return null;
    }
    return recent - previous;
  }
}

int _countValue(Object? value) => value is num ? value.toInt() : 0;

int? _scoreValue(Object? value) => value is num ? value.round() : null;
