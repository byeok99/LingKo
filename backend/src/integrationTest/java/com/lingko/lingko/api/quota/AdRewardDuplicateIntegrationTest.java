package com.lingko.lingko.api.quota;

import com.lingko.lingko.core.domain.quota.entity.AdRewardSessionStatus;
import com.lingko.lingko.core.domain.quota.service.AdRewardService;
import com.lingko.lingko.core.domain.quota.service.PracticeQuotaService;
import com.lingko.lingko.core.domain.quota.service.VerifiedAdRewardCallback;
import com.lingko.lingko.core.domain.user.entity.User;
import com.lingko.lingko.core.domain.user.repository.UserRepository;
import com.lingko.lingko.infra.advertising.AdMobSsvVerifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 광고 보상 SSV callback이 재전송·재생·동시 도착해도 평가 기회를 한 번만 지급하는지 실제 Spring transaction과 DB로 검증한다.
 *
 * <p>Google 서명 검증({@link AdMobSsvVerifier})만 대역으로 바꾸고, 그 뒤의 세션 잠금·영수증 존재 확인·DB 유일 제약·사용자 잠금은
 * 운영 코드 그대로 탄다. 서비스 단위 테스트(AdRewardServiceTest)는 callback을 차례로 처리하므로, 여기서는 HTTP 경계의 재전송과
 * 여러 thread가 같은 transaction을 동시에 처리하는 경합을 본다(Notion QA TC-066~068 자동화).</p>
 *
 * <p>기본은 H2(MySQL 모드)다. 실제 MySQL의 잠금·유일 제약으로 확인하려면 {@code AD_REWARD_TEST_DB_URL}(과 USER·PASSWORD)을 준다.
 * 통합 프로필은 {@code ddl-auto=create-drop}이라 스키마를 지우고 다시 만들므로 반드시 테스트 전용 빈 DB를 쓴다.
 * 같은 context의 다른 테스트와 DB를 공유하므로 모든 확인은 이 테스트가 만든 사용자와 고유 transaction ID로만 센다.</p>
 */
@SpringBootTest(properties = {
        "evaluation.worker.enabled=false",
        "evaluation.cleanup.enabled=false",
        "admob.ssv.allowed-ad-unit-ids=" + AdRewardDuplicateIntegrationTest.AD_UNIT_ID
})
@AutoConfigureMockMvc
class AdRewardDuplicateIntegrationTest {

    static final String AD_UNIT_ID = "3927267131";
    private static final int CONCURRENT_CALLBACKS = 10;
    private static final String MYSQL_TEST_URL = System.getenv("AD_REWARD_TEST_DB_URL");

    @Autowired private MockMvc mockMvc;
    @Autowired private AdRewardService rewardService;
    @Autowired private PracticeQuotaService quotaService;
    @Autowired private UserRepository userRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @MockitoBean private AdMobSsvVerifier verifier;

    @DynamicPropertySource
    static void configureDataSource(DynamicPropertyRegistry registry) {
        boolean mysqlTest = MYSQL_TEST_URL != null && !MYSQL_TEST_URL.isBlank();
        registry.add("spring.datasource.url", () -> mysqlTest
                ? MYSQL_TEST_URL
                : "jdbc:h2:mem:ad_reward_duplicate;MODE=MySQL;DATABASE_TO_UPPER=false");
        registry.add("spring.datasource.username", () -> environment("AD_REWARD_TEST_DB_USER", "sa"));
        registry.add("spring.datasource.password", () -> environment("AD_REWARD_TEST_DB_PASSWORD", ""));
        registry.add("spring.datasource.driver-class-name",
                () -> mysqlTest ? "com.mysql.cj.jdbc.Driver" : "org.h2.Driver");
    }

    @Test
    @DisplayName("Google이 같은 서명 callback을 다시 보내도 200으로 받되 평가 기회는 한 번만 늘어난다")
    void resentCallbackIsAcceptedButCreditedOnce() throws Exception {
        // Given: 평가 기회 3회(2회 사용) 사용자의 보상 세션 하나
        Long userId = userWithPracticesUsed(2);
        String token = rewardService.createSession(userId).sessionToken();
        String transactionId = uniqueTransactionId();
        when(verifier.verify("signed-query")).thenReturn(callback(token, transactionId));

        // When: Google 재전송처럼 같은 서명 URL이 두 번 온다
        mockMvc.perform(get("/api/quota/ad-rewards/ssv?signed-query")).andExpect(status().isOk());
        mockMvc.perform(get("/api/quota/ad-rewards/ssv?signed-query")).andExpect(status().isOk());

        // Then
        assertThat(remaining(userId)).isEqualTo(4);
        assertThat(receipts(transactionId)).isEqualTo(1);
        assertThat(rewardService.getSessionStatus(userId, token).status()).isEqualTo(AdRewardSessionStatus.COMPLETED);
        assertThat(rewardService.getSessionStatus(userId, token).credited()).isTrue();
    }

    @Test
    @DisplayName("지급에 쓰인 transaction을 다른 세션 token으로 재생하면 지급하지 않고 그 세션을 만료시킨다")
    void replayedTransactionOnAnotherSessionIsNotCredited() throws Exception {
        // Given: 첫 세션으로 지급이 끝난 상태
        Long userId = userWithPracticesUsed(2);
        String first = rewardService.createSession(userId).sessionToken();
        String second = rewardService.createSession(userId).sessionToken();
        String transactionId = uniqueTransactionId();
        when(verifier.verify("first-query")).thenReturn(callback(first, transactionId));
        when(verifier.verify("replay-query")).thenReturn(callback(second, transactionId));
        mockMvc.perform(get("/api/quota/ad-rewards/ssv?first-query")).andExpect(status().isOk());

        // When: 같은 transaction을 두 번째 세션 token에 붙여 보낸다
        mockMvc.perform(get("/api/quota/ad-rewards/ssv?replay-query")).andExpect(status().isOk());

        // Then
        assertThat(remaining(userId)).isEqualTo(4);
        assertThat(receipts(transactionId)).isEqualTo(1);
        assertThat(rewardService.getSessionStatus(userId, second).status()).isEqualTo(AdRewardSessionStatus.EXPIRED);
    }

    @RepeatedTest(3)
    @DisplayName("같은 callback이 동시에 10번 처리돼도 평가 기회는 한 번만 늘어난다")
    void concurrentSameCallbackIsCreditedOnce() throws Exception {
        // Given
        Long userId = userWithPracticesUsed(2);
        String token = rewardService.createSession(userId).sessionToken();
        VerifiedAdRewardCallback callback = callback(token, uniqueTransactionId());

        // When: 세션 행 잠금이 직렬화하므로 늦게 온 쪽은 COMPLETED 세션을 보고 조용히 끝나야 한다
        List<Boolean> succeeded = runConcurrently(() -> attempt(() -> rewardService.processVerifiedCallback(callback)));

        // Then
        assertThat(succeeded).allMatch(Boolean::booleanValue);
        assertThat(remaining(userId)).isEqualTo(4);
        assertThat(receipts(callback.transactionId())).isEqualTo(1);
    }

    @RepeatedTest(3)
    @DisplayName("같은 transaction이 서로 다른 사용자 세션으로 동시에 와도 지급은 전체에서 한 번뿐이다")
    void concurrentReplayAcrossUsersIsCreditedOnce() throws Exception {
        // Given: 사용자마다 세션 하나씩. 세션 잠금이 서로 달라 영수증 존재 확인을 동시에 통과할 수 있는 경합이다
        String transactionId = uniqueTransactionId();
        List<Long> users = new ArrayList<>();
        List<VerifiedAdRewardCallback> callbacks = new ArrayList<>();
        for (int index = 0; index < CONCURRENT_CALLBACKS; index++) {
            Long userId = userWithPracticesUsed(2);
            users.add(userId);
            callbacks.add(callback(rewardService.createSession(userId).sessionToken(), transactionId));
        }
        List<Integer> order = new ArrayList<>();
        for (int index = 0; index < CONCURRENT_CALLBACKS; index++) {
            order.add(index);
        }

        // When: 확인을 통과한 둘 이상이 영수증을 쓰려 하면 DB 유일 제약이 하나만 남기고 나머지 transaction을 되돌린다.
        // 되돌려진 요청은 예외(운영에서는 SSV 500 → Google 재시도 → 이미 있는 영수증을 보고 만료)로 끝나도 된다
        List<Integer> indexes = new ArrayList<>(order);
        List<Boolean> ignored = runConcurrently(() -> {
            int index;
            synchronized (indexes) {
                index = indexes.remove(0);
            }
            VerifiedAdRewardCallback callback = callbacks.get(index);
            return attempt(() -> rewardService.processVerifiedCallback(callback));
        });

        // Then: 지급은 전체 사용자 합쳐 1회, 영수증 1건
        int credited = 0;
        for (Long userId : users) {
            credited += remaining(userId) - 3;
        }
        assertThat(ignored).hasSize(CONCURRENT_CALLBACKS);
        assertThat(credited).isEqualTo(1);
        assertThat(receipts(transactionId)).isEqualTo(1);
    }

    private Long userWithPracticesUsed(int used) {
        User user = userRepository.save(User.builder()
                .socialId("ad-reward-dup-" + System.nanoTime())
                .socialType(User.SocialType.GOOGLE)
                .build());
        for (int index = 0; index < used; index++) {
            quotaService.confirmPractice(quotaService.reservePractice(user.getUserIdx()));
        }
        return user.getUserIdx();
    }

    private int remaining(Long userId) {
        return quotaService.getTodayQuota(userId).remainingPractices();
    }

    private int receipts(String transactionId) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from ad_reward_receipts where provider_transaction_id = ?",
                Integer.class,
                transactionId
        );
        return count == null ? 0 : count;
    }

    private static VerifiedAdRewardCallback callback(String token, String transactionId) {
        return new VerifiedAdRewardCallback(AD_UNIT_ID, token, 1, "pronunciation_chance", 1786500000000L, transactionId);
    }

    private static String uniqueTransactionId() {
        return "tx-" + System.nanoTime();
    }

    /** 처리 결과만 남긴다. 예외로 끝난 요청은 false다(지급 여부는 호출자가 DB 상태로 확인한다). */
    private static boolean attempt(Runnable task) {
        try {
            task.run();
            return true;
        } catch (RuntimeException rolledBack) {
            return false;
        }
    }

    private static <T> List<T> runConcurrently(Callable<T> task) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(CONCURRENT_CALLBACKS);
        CountDownLatch ready = new CountDownLatch(CONCURRENT_CALLBACKS);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int index = 0; index < CONCURRENT_CALLBACKS; index++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("concurrent test start timed out");
                    }
                    return task.call();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static String environment(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
