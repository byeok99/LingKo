package com.lingko.lingko.core.domain.evaluation.repository;

/**
 * 기간 안 연습 기록의 개수와 종합 점수 평균 집계 결과(JPQL constructor expression).
 * 평균은 기간 기록이 없으면 null이다(0점과 다름).
 */
public record EvaluationPeriodAggregate(Long count, Double averageScore) {
}
