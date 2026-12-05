package com.lingko.lingko.core.domain.quota;

import com.lingko.lingko.api.quota.dto.AdRewardSessionResponse;
import com.lingko.lingko.core.config.AdMobSsvSettings;
import com.lingko.lingko.core.domain.quota.entity.AdRewardSessionStatus;
import com.lingko.lingko.core.domain.quota.exception.AdMobSsvVerificationException;
import com.lingko.lingko.core.domain.quota.exception.AdRewardUnavailableException;
import com.lingko.lingko.core.domain.quota.repository.AdRewardReceiptRepository;
import com.lingko.lingko.core.domain.quota.repository.AdRewardSessionRepository;
import com.lingko.lingko.core.domain.quota.repository.DailyPracticeQuotaRepository;
import com.lingko.lingko.core.domain.quota.service.AdRewardService;
import com.lingko.lingko.core.domain.quota.service.PracticeQuotaService;
import com.lingko.lingko.core.domain.quota.service.VerifiedAdRewardCallback;
import com.lingko.lingko.core.domain.user.entity.User;
import com.lingko.lingko.core.domain.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** client 요청만으로는 지급하지 않고 verified SSV transaction만 한 번 지급하는 계약을 검증한다. */
@DataJpaTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ad_reward;MODE=MySQL;DATABASE_TO_UPPER=false",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.flyway.enabled=false",
        "admob.ssv.allowed-ad-unit-ids=3927267131"
})
@Import({AdRewardService.class, PracticeQuotaService.class, AdMobSsvSettings.class})
class AdRewardServiceTest {

    @Autowired private AdRewardService rewardService;
    @Autowired private PracticeQuotaService quotaService;
    @Autowired private UserRepository userRepository;
    @Autowired private AdRewardSessionRepository sessionRepository;
    @Autowired private AdRewardReceiptRepository receiptRepository;
    @Autowired private DailyPracticeQuotaRepository quotaRepository;
    @Autowired private EntityManager entityManager;

    @Test
    @DisplayName("signed callback이 session token과 정책에 맞으면 1회 지급하고 완료 상태가 된다")
    void grantsVerifiedRewardOnce() {
        // Given
        User user = saveUser();
        completePractice(user.getUserIdx());
        AdRewardSessionResponse session = rewardService.createSession(user.getUserIdx());
        VerifiedAdRewardCallback callback = callback(session.sessionToken(), "transaction-1");

        // When
        rewardService.processVerifiedCallback(callback);
        rewardService.processVerifiedCallback(callback);

        // Then
        assertThat(rewardService.getSessionStatus(user.getUserIdx(), session.sessionToken()).status())
                .isEqualTo(AdRewardSessionStatus.COMPLETED);
        assertThat(rewardService.getSessionStatus(user.getUserIdx(), session.sessionToken()).credited())
                .isTrue();
        assertThat(quotaService.getTodayQuota(user.getUserIdx()).remainingPractices()).isEqualTo(5);
        assertThat(receiptRepository.count()).isEqualTo(1);
        assertThat(sessionRepository.count()).isEqualTo(1);
        assertThat(quotaRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("세션 생성만으로는 quota를 지급하지 않는다")
    void doesNotTrustClientSessionCreation() {
        // Given
        User user = saveUser();
        completePractice(user.getUserIdx());

        // When
        rewardService.createSession(user.getUserIdx());

        // Then
        assertThat(quotaService.getTodayQuota(user.getUserIdx()).remainingPractices()).isEqualTo(4);
        assertThat(receiptRepository.count()).isZero();
    }

    @Test
    @DisplayName("같은 Google transaction은 다른 session에도 두 번 지급하지 않는다")
    void rejectsDuplicateGoogleTransactionAcrossSessions() {
        // Given
        User first = saveUser("ssv-user-1");
        User second = saveUser("ssv-user-2");
        completePractice(first.getUserIdx());
        completePractice(second.getUserIdx());
        AdRewardSessionResponse firstSession = rewardService.createSession(first.getUserIdx());
        AdRewardSessionResponse secondSession = rewardService.createSession(second.getUserIdx());

        // When
        rewardService.processVerifiedCallback(callback(firstSession.sessionToken(), "transaction-1"));
        rewardService.processVerifiedCallback(callback(secondSession.sessionToken(), "transaction-1"));

        // Then
        assertThat(quotaService.getTodayQuota(first.getUserIdx()).remainingPractices()).isEqualTo(5);
        assertThat(quotaService.getTodayQuota(second.getUserIdx()).remainingPractices()).isEqualTo(4);
        assertThat(receiptRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("새 세션을 만들어도 아직 유효한 이전 세션의 지연 callback은 지급된다")
    void keepsActivePendingSessionForDelayedCallback() {
        // Given
        User user = saveUser();
        completePractice(user.getUserIdx());
        completePractice(user.getUserIdx());
        AdRewardSessionResponse first = rewardService.createSession(user.getUserIdx());
        AdRewardSessionResponse second = rewardService.createSession(user.getUserIdx());

        // When
        rewardService.processVerifiedCallback(callback(first.sessionToken(), "transaction-late"));

        // Then
        assertThat(rewardService.getSessionStatus(user.getUserIdx(), first.sessionToken()).credited())
                .isTrue();
        assertThat(rewardService.getSessionStatus(user.getUserIdx(), second.sessionToken()).status())
                .isEqualTo(AdRewardSessionStatus.PENDING);
        assertThat(quotaService.getTodayQuota(user.getUserIdx()).remainingPractices()).isEqualTo(4);
    }

    @Test
    @DisplayName("유효 PENDING 세션이 상한이면 기존 대기 보상을 지우지 않고 새 생성을 거절한다")
    void rejectsSessionCreationAtPendingLimit() {
        // Given
        User user = saveUser();
        completePractice(user.getUserIdx());
        for (int i = 0; i < 5; i++) {
            rewardService.createSession(user.getUserIdx());
        }

        // When & Then
        assertThatThrownBy(() -> rewardService.createSession(user.getUserIdx()))
                .isInstanceOf(AdRewardUnavailableException.class);
        assertThat(sessionRepository.count()).isEqualTo(5);
    }

    @Test
    @DisplayName("Google 서명이 맞아도 허용하지 않은 광고 단위·보상 수량·보상 이름이면 지급하지 않고 거절한다")
    void rejectsCallbackOutsideRewardPolicy() {
        // Given
        User user = saveUser();
        completePractice(user.getUserIdx());
        String token = rewardService.createSession(user.getUserIdx()).sessionToken();

        // When & Then: 다른 앱의 광고 단위, 보상 2회, 다른 보상 이름은 서명과 별개로 LingKo 정책 위반이다
        assertThatThrownBy(() -> rewardService.processVerifiedCallback(new VerifiedAdRewardCallback(
                "9999999999", token, 1, "pronunciation_chance", 1786500000000L, "transaction-unit")))
                .isInstanceOf(AdMobSsvVerificationException.class);
        assertThatThrownBy(() -> rewardService.processVerifiedCallback(new VerifiedAdRewardCallback(
                "3927267131", token, 2, "pronunciation_chance", 1786500000000L, "transaction-amount")))
                .isInstanceOf(AdMobSsvVerificationException.class);
        assertThatThrownBy(() -> rewardService.processVerifiedCallback(new VerifiedAdRewardCallback(
                "3927267131", token, 1, "coins", 1786500000000L, "transaction-item")))
                .isInstanceOf(AdMobSsvVerificationException.class);

        assertThat(quotaService.getTodayQuota(user.getUserIdx()).remainingPractices()).isEqualTo(4);
        assertThat(receiptRepository.count()).isZero();
        assertThat(rewardService.getSessionStatus(user.getUserIdx(), token).status())
                .isEqualTo(AdRewardSessionStatus.PENDING);
    }

    @Test
    @DisplayName("만료된 세션에 늦게 온 callback은 지급하지 않고 세션을 만료 상태로 둔다")
    void doesNotGrantCallbackForExpiredSession() {
        // Given: 세션 유효 시간(기본 15분)이 지난 상태
        User user = saveUser();
        completePractice(user.getUserIdx());
        String token = rewardService.createSession(user.getUserIdx()).sessionToken();
        entityManager.createQuery("update AdRewardSession s set s.expiresAt = :past")
                .setParameter("past", Instant.now().minus(Duration.ofMinutes(1)))
                .executeUpdate();
        entityManager.clear();

        // When
        rewardService.processVerifiedCallback(callback(token, "transaction-late"));

        // Then
        assertThat(quotaService.getTodayQuota(user.getUserIdx()).remainingPractices()).isEqualTo(4);
        assertThat(receiptRepository.count()).isZero();
        assertThat(rewardService.getSessionStatus(user.getUserIdx(), token).status())
                .isEqualTo(AdRewardSessionStatus.EXPIRED);
    }

    private VerifiedAdRewardCallback callback(String token, String transactionId) {
        return new VerifiedAdRewardCallback(
                "3927267131", token, 1, "pronunciation_chance", 1786500000000L, transactionId
        );
    }

    private User saveUser() {
        return saveUser("ssv-user");
    }

    private User saveUser(String socialId) {
        return userRepository.save(User.builder()
                .socialId(socialId)
                .socialType(User.SocialType.GOOGLE)
                .build());
    }

    /** 광고 테스트도 운영 평가와 동일한 예약·확정 계약으로 quota를 소비한다. */
    private void completePractice(Long userId) {
        PracticeQuotaService.PracticeQuotaReservation reservation = quotaService.reservePractice(userId);
        quotaService.confirmPractice(reservation);
    }
}
