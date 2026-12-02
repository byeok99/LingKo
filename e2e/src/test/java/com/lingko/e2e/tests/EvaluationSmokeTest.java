package com.lingko.e2e.tests;

import com.lingko.e2e.pages.BottomTabs;
import com.lingko.e2e.pages.EvaluationResultPage;
import com.lingko.e2e.pages.HomePage;
import com.lingko.e2e.pages.HomePage.PracticeEnergy;
import com.lingko.e2e.support.BaseTest;
import com.lingko.e2e.support.SeedSentences;
import com.lingko.e2e.support.Simulator;
import com.lingko.e2e.support.TestSupportApi;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 핵심 흐름 스모크: 홈 → 추천 문장 선택 → 녹음 → 제출 → 평가 대기 → 결과 점수 → 평가 기회 1회 차감 → 기록 탭에 새 기록.
 *
 * <p>CI에서 모든 PR마다 도는 필수 검사다({@code ./gradlew smokeTest}, {@code @Tag("smoke")}). 외부 서비스 없이 돌도록
 * E2E 앱은 가짜 녹음기(코드로 만든 WAV)를, backend e2e 프로필은 로컬 음성 저장소·고정 점수 평가기·영상 없음을 쓴다.
 * 그래서 화면·API·서버 상태 전이(업로드, 작업 생성·폴링, 기회 예약·확정, 기록 저장, 원본 음성 삭제)는 운영 코드 그대로
 * 검증하고, 마이크·Azure·S3·Replicate 연동 자체는 검증하지 않는다. 고정 점수는 backend {@code E2eFixedSpeechEvaluator}와 같다.</p>
 */
@Tag("smoke")
class EvaluationSmokeTest extends BaseTest {

    private static final String SENTENCE = SeedSentences.DAILY_FIRST;
    // 녹음 버튼이 'Record'로 보이고 차감 결과가 최대치에 묻히지 않도록 5회에서 시작한다
    private static final int PRACTICES = 5;
    private static final Duration RECORD_FOR = Duration.ofSeconds(2);
    // backend E2eFixedSpeechEvaluator 고정 점수
    private static final Map<String, Integer> EXPECTED_SCORES =
            Map.of("Overall", 85, "Accuracy", 84, "Fluency", 80, "Full sentence", 90);
    private static final String EXPECTED_WORD_SCORE = "82";

    private String accessToken;

    @BeforeEach
    void given() {
        Simulator.setMicrophoneAllowed(true);
        accessToken = TestSupportApi.ensureE2eUser();
        TestSupportApi.setRemainingPractices(PRACTICES);
        TestSupportApi.clearEvaluations();
    }

    @Test
    @DisplayName("추천 문장을 녹음해 제출하면 대기 후 결과 점수가 보이고, 기회가 1회 줄고, 기록 탭에 새 기록이 생긴다")
    void evaluatesRecommendedSentenceEndToEnd() {
        HomePage home = new HomePage(driver()).waitUntilLoaded();
        int before = home.practiceEnergy().remaining();

        home.openSentence(SENTENCE).recordAndRequestEvaluation(RECORD_FOR);
        EvaluationResultPage evaluation = new EvaluationResultPage(driver());
        boolean waitingShown = evaluation.showsWaiting();
        evaluation.waitUntilResult();
        Map<String, Integer> scores = evaluation.scores();
        Map<String, String> words = evaluation.wordScores();

        PracticeEnergy after = BottomTabs.openHome(driver()).practiceEnergy();
        int serverRemaining = TestSupportApi.currentPractices(accessToken).remaining();
        List<String> history = BottomTabs.openReview(driver()).waitUntilHistoryLoaded().historySentencesInOrder();

        assertAll(
                () -> assertEquals(PRACTICES, before, "사전조건: 홈에서 기회 5회로 시작"),
                () -> assertTrue(waitingShown, "제출 직후 평가 대기 화면('Scoring')이 보여야 한다"),
                () -> assertEquals(EXPECTED_SCORES, scores, "결과 화면 종합·세부 점수"),
                () -> assertTrue(!words.isEmpty() && words.values().stream().allMatch(EXPECTED_WORD_SCORE::equals),
                        "결과 화면 단어별 점수: " + words),
                () -> assertEquals(PRACTICES - 1, after.remaining(), "홈 평가 기회가 1회 줄어야 한다"),
                () -> assertEquals(PRACTICES - 1, serverRemaining, "서버 평가 기회가 1회 줄어야 한다"),
                () -> assertEquals(List.of(SENTENCE), history, "기록 탭에 방금 평가한 문장 1건이 있어야 한다"));
    }
}
