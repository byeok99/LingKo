package com.lingko.lingko.core.domain.evaluation.repository;

/**
 * 사용자 전체 연습 기록의 개수와 평균 점수 집계 결과(JPQL constructor expression).
 *
 * <p>평균은 대상 값이 하나도 없으면 null이다. null은 0점이 아니라 "계산할 기록 없음"이며, 세부 점수 평균은
 * 세부 점수가 저장되지 않은 과거 기록을 빼고 계산한다(SQL avg가 null을 건너뛴다).</p>
 */
public record EvaluationScoreAggregate(
        Long count,
        Double averageScore,
        Double averageAccuracy,
        Double averageFluency,
        Double averageCompleteness
) {
}
