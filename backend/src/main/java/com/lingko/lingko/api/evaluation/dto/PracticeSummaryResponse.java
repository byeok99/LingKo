package com.lingko.lingko.api.evaluation.dto;

/**
 * 사용자의 전체 연습 기록을 요약한 평균 점수. 기록 탭 맨 위 요약 카드가 쓴다.
 *
 * <p>기록 목록 API는 한 번에 최대 50건만 내려주므로, 앱이 목록으로 평균을 내면 기록이 많은 사용자의 값이 틀린다.
 * 그래서 서버가 전체 기록으로 집계한다. 점수는 모두 반올림한 0~100 정수다.</p>
 *
 * <p>평균 값이 null이면 "0점"이 아니라 <b>계산할 기록이 없다</b>는 뜻이다. 앱은 null을 0으로 그리지 않고 숨기거나 '—'로 보인다.</p>
 *
 * @param totalPractices 전체 연습 기록 수. 0이면 아래 평균은 모두 null이다
 * @param averageScore 전체 기록의 종합 점수 평균
 * @param averageAccuracy 전체 기록의 Accuracy 평균. 세부 점수가 저장되지 않은 과거 기록은 빼고 계산하며, 하나도 없으면 null
 * @param averageFluency 전체 기록의 Fluency 평균. 규칙은 averageAccuracy와 같다
 * @param averageCompleteness 전체 기록의 completeness(앱 표시 'Full sentence') 평균. 규칙은 averageAccuracy와 같다
 * @param recentPractices 최근 7일(지금부터 7×24시간 이내) 기록 수
 * @param recentAverage 최근 7일 기록의 종합 점수 평균. 그 기간 기록이 없으면 null
 * @param previousAverage 그 직전 7일(7~14일 전) 기록의 종합 점수 평균. 없으면 null이고, 앱은 이 값이 있어야 지난주 대비 변화를 그린다
 */
public record PracticeSummaryResponse(
        long totalPractices,
        Integer averageScore,
        Integer averageAccuracy,
        Integer averageFluency,
        Integer averageCompleteness,
        long recentPractices,
        Integer recentAverage,
        Integer previousAverage
) {
}
