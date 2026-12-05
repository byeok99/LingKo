package com.lingko.lingko.core.domain.evaluation.repository;

import com.lingko.lingko.core.domain.evaluation.entity.EvaluationLog;
import java.time.LocalDateTime;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Evaluation Log 영속성 연산을 추상화한다.
 *
 * 도메인 서비스가 query와 저장 기술 세부사항에 의존하지 않도록 저장소 경계를 선택했다.
 */
@Repository
public interface EvaluationLogRepository extends JpaRepository<EvaluationLog, Long> {

    Page<EvaluationLog> findByUser_UserIdxOrderByCreatedAtDesc(
            Long userIdx,
            Pageable pageable
    );

    @Query("select max(e.score) from EvaluationLog e where e.user.userIdx = :userIdx")
    Integer findBestScoreByUserIdx(Long userIdx);

    /**
     * 사용자 전체 기록의 개수와 종합·세부 점수 평균. SQL avg는 null을 빼고 계산하므로, 세부 점수가 없는 과거 기록은
     * 세부 평균에서만 빠진다. 기록이 없으면 count 0과 null 평균을 돌려준다.
     */
    @Query("""
            select new com.lingko.lingko.core.domain.evaluation.repository.EvaluationScoreAggregate(
                count(e), avg(e.score), avg(e.accuracyScore), avg(e.fluencyScore), avg(e.completenessScore))
            from EvaluationLog e
            where e.user.userIdx = :userIdx
            """)
    EvaluationScoreAggregate aggregateScores(@Param("userIdx") Long userIdx);

    /** [from, to) 기간 기록의 개수와 종합 점수 평균. 기간 기록이 없으면 count 0과 null 평균이다. */
    @Query("""
            select new com.lingko.lingko.core.domain.evaluation.repository.EvaluationPeriodAggregate(
                count(e), avg(e.score))
            from EvaluationLog e
            where e.user.userIdx = :userIdx and e.createdAt >= :from and e.createdAt < :to
            """)
    EvaluationPeriodAggregate aggregatePeriod(
            @Param("userIdx") Long userIdx,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to
    );

    @Modifying
    @Query("delete from EvaluationLog log where log.user.userIdx = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
