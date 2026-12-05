package com.lingko.lingko.core.domain.evaluation;

import com.lingko.lingko.api.evaluation.dto.ScoreStatus;
import com.lingko.lingko.api.evaluation.dto.PracticeHistoryResponse;
import com.lingko.lingko.api.evaluation.dto.PracticeSummaryResponse;
import com.lingko.lingko.core.domain.evaluation.entity.EvaluationLog;
import com.lingko.lingko.core.domain.evaluation.entity.EvaluationSyllable;
import com.lingko.lingko.core.domain.evaluation.entity.EvaluationWord;
import com.lingko.lingko.core.domain.evaluation.entity.Syllable;
import com.lingko.lingko.core.domain.evaluation.repository.EvaluationLogRepository;
import com.lingko.lingko.core.domain.evaluation.service.EvaluationHistoryService;
import com.lingko.lingko.core.domain.user.entity.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Evaluation History 서비스 Test의 성공·실패 경로와 회귀 계약을 검증한다.
 *
 * 보장하려는 동작을 테스트 경계에 명시해 구현 변경이 계약을 깨뜨리면 자동 검증에서 드러나게 한다.
 */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:evaluation_history;MODE=MySQL;DATABASE_TO_UPPER=false",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.flyway.enabled=false"
})
@Import({EvaluationHistoryService.class, EvaluationHistoryServiceTest.FixedClockConfig.class})
class EvaluationHistoryServiceTest {

    // 요약의 최근 7일·직전 7일 경계를 결정적으로 만들기 위한 고정 시각
    private static final Instant NOW = Instant.parse("2026-12-05T03:00:00Z");

    /** 요약 기간 경계 검증용 고정 시계. 운영은 EvaluationWorkerConfig의 UTC 시스템 시계를 쓴다. */
    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EvaluationLogRepository evaluationLogRepository;

    @Autowired
    private EvaluationHistoryService historyService;

    @Test
    @DisplayName("학습 기록 service는 최신 기록 page와 최고 점수를 반환한다")
    void findsHistoryPageWithBestScore() {
        // Given
        User user = persistUser("history-user");
        User otherUser = persistUser("other-user");
        Syllable syllable = Syllable.builder().syllableChar("마").build();
        entityManager.persist(syllable);
        EvaluationLog older = evaluationLog(user, 76, "밥을 먹었어요.");
        older.addSyllable(EvaluationSyllable.builder()
                .syllable(syllable)
                .positionNo(0)
                .score(76)
                .feedback("Older feedback")
                .build());
        EvaluationLog newer = evaluationLog(user, 91, "맛있겠다.");
        newer.addWord(EvaluationWord.builder()
                .positionNo(0)
                .wordText("맛있겠다")
                .score(86)
                .build());
        newer.addSyllable(EvaluationSyllable.builder()
                .syllable(syllable)
                .positionNo(0)
                .wordPosition(0)
                .score(null)
                .feedback("Stable vowel shape")
                .mouthGuideUrl("https://example.com/mouth/ma.png")
                .build());
        evaluationLogRepository.save(older);
        evaluationLogRepository.save(newer);
        evaluationLogRepository.save(evaluationLog(otherUser, 100, "다른 사용자"));
        evaluationLogRepository.flush();
        entityManager.clear();

        // When
        PracticeHistoryResponse response = historyService.findHistory(user.getUserIdx(), 0, 1);

        // Then
        assertThat(response.getItems()).hasSize(1);
        assertThat(response.getItems().get(0).getEvaluationLogId()).isEqualTo(newer.getEvaluationLogIdx());
        assertThat(response.getItems().get(0).getOriginalText()).isEqualTo("맛있겠다.");
        assertThat(response.getItems().get(0).getRomanizedPronunciation()).isEqualTo("mat-it-get-da");
        assertThat(response.getItems().get(0).getOverallScore()).isEqualTo(91);
        assertThat(response.getItems().get(0).getScoreBreakdown().getAccuracy()).isEqualTo(92);
        assertThat(response.getItems().get(0).getCharacters()).hasSize(1);
        assertThat(response.getItems().get(0).getWords()).singleElement().satisfies(word -> {
            assertThat(word.getText()).isEqualTo("맛있겠다");
            assertThat(word.getScore()).isEqualTo(86);
            assertThat(word.getScoreStatus()).isEqualTo(ScoreStatus.AVAILABLE);
            assertThat(word.getSyllables()).hasSize(1);
            assertThat(word.getSyllables().get(0).getText()).isEqualTo("마");
            assertThat(word.getSyllables().get(0).getScore()).isNull();
        });
        assertThat(response.getPage()).isZero();
        assertThat(response.getSize()).isEqualTo(1);
        assertThat(response.getTotalItems()).isEqualTo(2);
        assertThat(response.getTotalPages()).isEqualTo(2);
        assertThat(response.isHasNext()).isTrue();
        assertThat(response.getBestScore()).isEqualTo(91);

        PracticeHistoryResponse includingLegacy = historyService.findHistory(user.getUserIdx(), 0, 2);
        assertThat(includingLegacy.getItems().get(1).getWords()).singleElement().satisfies(word ->
                assertThat(word.getSyllables()).extracting("score").containsOnlyNulls()
        );
    }

    @Test
    @DisplayName("요약은 기록이 없으면 횟수 0과 null 평균을 돌려준다(0점으로 채우지 않는다)")
    void summaryWithoutHistoryHasNullAverages() {
        User user = persistUser("summary-empty");

        PracticeSummaryResponse summary = historyService.summarize(user.getUserIdx());

        assertThat(summary.totalPractices()).isZero();
        assertThat(summary.averageScore()).isNull();
        assertThat(summary.averageAccuracy()).isNull();
        assertThat(summary.recentPractices()).isZero();
        assertThat(summary.recentAverage()).isNull();
        assertThat(summary.previousAverage()).isNull();
    }

    @Test
    @DisplayName("요약은 전체 평균, 세부 점수가 있는 기록만의 세부 평균, 최근 7일·직전 7일 평균을 본인 기록으로만 계산한다")
    void summaryAveragesOwnHistoryByWindow() {
        User user = persistUser("summary-user");
        User otherUser = persistUser("summary-other");
        persistAt(evaluationLog(user, 90, "최근 1"), 1);
        // 세부 점수 컬럼이 생기기 전 과거 기록처럼 세부 점수가 비어 있는 기록
        persistAt(EvaluationLog.builder()
                .user(user)
                .originalWord("최근 2")
                .score(81)
                .source(EvaluationLog.PracticeSource.CUSTOM)
                .standardPronunciation("최근 2")
                .build(), 3);
        persistAt(evaluationLog(user, 70, "지난주"), 10);
        persistAt(evaluationLog(user, 60, "오래전"), 20);
        persistAt(evaluationLog(otherUser, 10, "다른 사용자"), 1);
        entityManager.flush();
        entityManager.clear();

        PracticeSummaryResponse summary = historyService.summarize(user.getUserIdx());

        assertThat(summary.totalPractices()).isEqualTo(4);
        // (90 + 81 + 70 + 60) / 4 = 75.25
        assertThat(summary.averageScore()).isEqualTo(75);
        // 세부 점수가 없는 기록(81점)은 세부 평균에서만 빠진다: 세 기록 모두 92·90·88
        assertThat(summary.averageAccuracy()).isEqualTo(92);
        assertThat(summary.averageFluency()).isEqualTo(90);
        assertThat(summary.averageCompleteness()).isEqualTo(88);
        // 최근 7일: 90, 81 → 85.5 반올림 86. 직전 7일(7~14일 전): 70
        assertThat(summary.recentPractices()).isEqualTo(2);
        assertThat(summary.recentAverage()).isEqualTo(86);
        assertThat(summary.previousAverage()).isEqualTo(70);
    }

    /** 기록을 저장한 뒤 created_at을 고정 시각에서 daysAgo일 전으로 옮긴다(@CreationTimestamp는 실제 시각을 넣는다). */
    private void persistAt(EvaluationLog log, int daysAgo) {
        entityManager.persist(log);
        entityManager.flush();
        LocalDateTime createdAt = LocalDateTime.ofInstant(NOW, ZoneId.systemDefault()).minusDays(daysAgo);
        entityManager.createNativeQuery("update evaluation_log set created_at = :createdAt where evaluation_log_idx = :id")
                .setParameter("createdAt", createdAt)
                .setParameter("id", log.getEvaluationLogIdx())
                .executeUpdate();
    }

    private User persistUser(String socialId) {
        User user = User.builder()
                .socialId(socialId)
                .socialType(User.SocialType.GOOGLE)
                .build();
        entityManager.persist(user);
        return user;
    }

    private EvaluationLog evaluationLog(User user, int score, String originalText) {
        return EvaluationLog.builder()
                .user(user)
                .originalWord(originalText)
                .score(score)
                .source(EvaluationLog.PracticeSource.CUSTOM)
                .standardPronunciation(originalText)
                .recognizedText(originalText)
                .accuracyScore(new BigDecimal("92.00"))
                .fluencyScore(new BigDecimal("90.00"))
                .completenessScore(new BigDecimal("88.00"))
                .pronunciationScore(BigDecimal.valueOf(score))
                .build();
    }
}
