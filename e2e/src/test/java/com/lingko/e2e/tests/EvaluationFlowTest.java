package com.lingko.e2e.tests;

import com.lingko.e2e.pages.BottomTabs;
import com.lingko.e2e.pages.EvaluationResultPage;
import com.lingko.e2e.pages.GuideSheetPage;
import com.lingko.e2e.pages.HomePage;
import com.lingko.e2e.pages.PracticePage;
import com.lingko.e2e.support.BaseTest;
import com.lingko.e2e.support.SeedSentences;
import com.lingko.e2e.support.Simulator;
import com.lingko.e2e.support.TestSupportApi;
import io.appium.java_client.InteractsWithApps;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 녹음 → 평가 → 결과 흐름 E2E. 평가 성공·실패·대기·가이드를 실제 평가 흐름으로 검증한다.
 *
 * <p>E2E 앱은 가짜 녹음기(코드로 만든 WAV)를, backend e2e 프로필은 로컬 음성 저장소·고정 점수 평가기를 쓴다. 평가 실패,
 * 긴 대기, 평가 전 대기, 가이드 영상은 {@code /test-support/fake-evaluation}으로 바꾸고 테스트가 끝나면 되돌린다.
 * 그래서 업로드·작업 생성·폴링·기회 예약/확정/복구·기록 저장은 운영 코드 그대로 검증하고, 마이크·Azure·Replicate 자체는 검증하지 않는다.</p>
 *
 * <p>Notion TC는 {@code @Nested} 클래스 하나에 대응하고, 그 안의 {@code @BeforeEach}가 TC 전용 사전조건 hook이다.</p>
 */
class EvaluationFlowTest extends BaseTest {

    // TC 사전조건 대부분이 "평가 기회 3회"다. 차감(2)·복구(3)가 최대치(5)에 묻히지 않는다
    private static final int PRACTICES = 3;
    private static final Duration RECORD_FOR = Duration.ofSeconds(2);
    // 대기 화면에서 다른 조작을 할 시간을 주는 평가 지연. 앱 폴링(1초)과 화면 전환보다 충분히 길다
    private static final long LONG_DELAY_MS = 12_000;

    private String accessToken;

    /** 공통 사전조건: 마이크 허용, 평가 기회 3회, 기록 없음, 가짜 평가 기본값. TC별 설정은 각 {@code @BeforeEach}가 덧붙인다. */
    @BeforeEach
    void givenPracticesAndNoHistory() {
        Simulator.setMicrophoneAllowed(true);
        accessToken = TestSupportApi.ensureE2eUser();
        TestSupportApi.setRemainingPractices(PRACTICES);
        TestSupportApi.clearEvaluations();
        TestSupportApi.resetFakeEvaluation();
    }

    @AfterEach
    void resetFakeEvaluation() {
        TestSupportApi.resetFakeEvaluation();
    }

    /** 홈에서 추천 문장을 골라 녹음하고 평가를 요청한다. 대기 화면이 뜬 상태의 결과 화면 Page를 돌려준다. */
    private EvaluationResultPage requestEvaluation(String category, String sentence) {
        HomePage home = new HomePage(driver()).waitUntilLoaded();
        if (category != null) {
            home.selectCategory(category);
        }
        home.openSentence(sentence).recordAndRequestEvaluation(RECORD_FOR);
        return new EvaluationResultPage(driver());
    }

    private int serverPractices() {
        return TestSupportApi.currentPractices(accessToken).remaining();
    }

    @Nested
    @DisplayName("TC-030 화면을 이탈했다가 돌아와도 진행 중인 평가 상태를 확인할 수 있다")
    class LeaveAndReturnDuringEvaluation {

        @BeforeEach
        void given() {
            TestSupportApi.setFakeEvaluation(LONG_DELAY_MS, null, null, null);
        }

        @Test
        @DisplayName("평가 중 앱을 백그라운드로 보냈다 돌아오면 진행 중 화면이 이어지고, 끝나면 결과가 보이고 기회가 2회다")
        void evaluationContinuesAfterBackground() {
            EvaluationResultPage evaluation = requestEvaluation(null, SeedSentences.DAILY_FIRST);
            boolean waitingBefore = evaluation.showsWaiting();

            ((InteractsWithApps) driver()).runAppInBackground(Duration.ofSeconds(3));
            boolean waitingAfterReturn = evaluation.showsWaiting();
            evaluation.waitUntilResult();
            int home = BottomTabs.openHome(driver()).practiceEnergy().remaining();

            assertAll(
                    () -> assertTrue(waitingBefore, "사전조건: 평가 대기 화면('Scoring')이 떠야 한다"),
                    () -> assertTrue(waitingAfterReturn, "앱으로 돌아오면 진행 중 상태가 이어서 보여야 한다"),
                    () -> assertEquals(PRACTICES - 1, home, "홈 평가 기회가 2회여야 한다"));
        }
    }

    @Nested
    @DisplayName("TC-031 평가 처리 중 일시 장애로 최종 실패하면 예약된 평가 기회가 복구된다")
    class TransientFailureRestoresPractice {

        @BeforeEach
        void given() {
            TestSupportApi.setFakeEvaluation(0L, true, null, null);
        }

        @Test
        @DisplayName("재시도까지 모두 실패하면 실패 안내와 'Retry with this recording'이 보이고, 홈 평가 기회가 요청 전과 같은 3회다")
        void failureShowsRetryOptionsAndRestoresPractice() {
            EvaluationResultPage evaluation = requestEvaluation(null, SeedSentences.DAILY_FIRST).waitUntilFailure();
            boolean message = evaluation.showsFailureMessage();
            boolean retry = evaluation.showsRetryWithRecording();
            // 실패 화면은 하단 탭을 숨기므로 화면 왼쪽 위 뒤로 버튼('Keep practising')으로 홈에 간다
            int home = evaluation.keepPractising().practiceEnergy().remaining();

            assertAll(
                    () -> assertTrue(message, "'The evaluation did not finish. Retry with ...' 안내가 보여야 한다"),
                    () -> assertTrue(retry, "'Retry with this recording' 버튼이 보여야 한다"),
                    () -> assertEquals(PRACTICES, home, "홈 평가 기회가 3회로 복구돼야 한다"),
                    () -> assertEquals(PRACTICES, serverPractices(), "서버 평가 기회도 3회여야 한다"),
                    () -> assertEquals(0, TestSupportApi.evaluationHistoryCount(accessToken), "기록이 생기지 않아야 한다"));
        }
    }

    @Nested
    @DisplayName("TC-032 평가가 성공하면 예약된 평가 기회가 감소한다")
    class SuccessConsumesPractice {

        @BeforeEach
        void given() {
            TestSupportApi.setFakeEvaluation(LONG_DELAY_MS, null, null, null);
        }

        @Test
        @DisplayName("요청 직후 홈 평가 기회가 2회로 보이고, 평가가 성공한 뒤에도 2회다")
        void practiceStaysConsumedAfterSuccess() {
            int before = new HomePage(driver()).waitUntilLoaded().practiceEnergy().remaining();
            EvaluationResultPage evaluation = requestEvaluation(null, SeedSentences.DAILY_FIRST);
            evaluation.showsWaiting();
            int duringEvaluation = evaluation.keepPractising().practiceEnergy().remaining();

            BottomTabs.openPractice(driver()).waitUntilResult();
            int afterSuccess = BottomTabs.openHome(driver()).practiceEnergy().remaining();

            assertAll(
                    () -> assertEquals(PRACTICES, before, "사전조건: 홈 평가 기회 3회"),
                    () -> assertEquals(PRACTICES - 1, duringEvaluation, "평가 요청 직후 홈 평가 기회가 2회여야 한다"),
                    () -> assertEquals(PRACTICES - 1, afterSuccess, "평가 성공 뒤에도 2회여야 한다"),
                    () -> assertEquals(PRACTICES - 1, serverPractices(), "서버 평가 기회도 2회여야 한다"));
        }
    }

    @Nested
    @DisplayName("TC-033 평가 완료 후 종합 점수와 세부 점수가 결과 화면에 표시된다")
    class ResultShowsScores {

        @Test
        @DisplayName("결과 화면에 종합 점수·등급과 'Accuracy', 'Fluency', 'Full sentence' 점수가 0~100으로 모두 보인다")
        void resultShowsOverallAndBreakdown() {
            EvaluationResultPage result = requestEvaluation(null, SeedSentences.DAILY_FIRST).waitUntilResult();
            Map<String, Integer> scores = result.scores();
            String grade = result.grade();

            assertAll(
                    () -> assertEquals(List.of("Overall", "Accuracy", "Fluency", "Full sentence"), List.copyOf(scores.keySet()),
                            "종합·세부 점수 4개가 모두 보여야 한다: " + scores),
                    () -> assertTrue(scores.values().stream().allMatch(score -> score >= 0 && score <= 100),
                            "모든 점수는 0~100이어야 한다: " + scores),
                    // e2e 고정 총점 85는 서버 등급 구간(75 이상 90 미만)으로 'Good'이다
                    () -> assertEquals("Good", grade, "총점 아래에 등급이 보여야 한다"));
        }
    }

    @Nested
    @DisplayName("TC-034 평가 결과 화면에 단어마다 점수가 표시된다")
    class ResultShowsWordScores {

        @Test
        @DisplayName("'Pronunciation by word'에 표준 발음 어절이 문장 순서대로, 각각 0~100 점수나 점수 없음으로 보인다")
        void resultShowsWordsInOrder() {
            PracticePage practice = new HomePage(driver()).waitUntilLoaded().openSentence(SeedSentences.DAILY_FIRST);
            List<String> expectedWords = Arrays.asList(practice.standardPronunciation().trim().split("\\s+"));
            practice.recordAndRequestEvaluation(RECORD_FOR);
            Map<String, String> words = new EvaluationResultPage(driver()).waitUntilResult().wordScores();

            assertAll(
                    () -> assertTrue(expectedWords.size() >= 2, "사전조건: 2어절 이상 문장: " + expectedWords),
                    () -> assertEquals(expectedWords, List.copyOf(words.keySet()), "어절이 문장 순서대로 보여야 한다"),
                    () -> assertTrue(words.values().stream().allMatch(EvaluationFlowTest::isScoreOrUnavailable),
                            "어절마다 0~100 점수나 점수 없음이 붙어야 한다: " + words));
        }
    }

    private static boolean isScoreOrUnavailable(String value) {
        if ("unavailable".equals(value)) {
            return true;
        }
        int score = Integer.parseInt(value);
        return score >= 0 && score <= 100;
    }

    @Nested
    @DisplayName("TC-035 음절을 누르면 입 모양과 혀 위치 가이드 영상이 재생된다")
    class GuideVideoPlays {

        // '맛있겠다'의 표준 발음 어절과 그 첫 음절. 입 모양이 바뀌는 음절이라 backend가 가이드 영상을 만든다(e2e는 샘플 영상)
        private static final String WORD = "마싣껟따";
        private static final String SYLLABLE = "마";

        @BeforeEach
        void given() {
            TestSupportApi.setFakeEvaluation(0L, null, null, true);
        }

        @Test
        @DisplayName("가이드 시트를 열면 영상이 재생되고, 일시정지하면 멈추고, 다시 재생할 수 있다")
        void guideVideoPlaysAndPauses() {
            GuideSheetPage guide = requestEvaluation("Food", SeedSentences.FOOD_FIRST)
                    .waitUntilResult()
                    .openGuide(WORD, SYLLABLE)
                    .waitUntilPlaying();
            String syllable = guide.syllable();
            boolean pausedAfterTap = !guide.togglePlayback().isPlaying();
            boolean playingAgain = guide.togglePlayback().isPlaying();

            assertAll(
                    () -> assertEquals(SYLLABLE, syllable, "누른 음절의 가이드가 열려야 한다"),
                    () -> assertTrue(pausedAfterTap, "'Pause guide'를 누르면 영상이 멈춰야 한다('Play guide'로 바뀜)"),
                    () -> assertTrue(playingAgain, "'Play guide'를 누르면 다시 재생돼야 한다"));
        }
    }

    @Nested
    @DisplayName("TC-036 가이드 영상이 없으면 가이드 이미지로 대체해 보여준다")
    class GuideImageFallback {

        // 영상 생성을 켜지 않았으므로 생성기가 "영상 없음"을 돌려주고(운영의 생성 실패와 같은 경로) 정적 이미지로 강등된다.
        // 생성 영상은 음절에 저장돼 재사용되므로, 영상을 켜는 TC-035의 음절과 겹치지 않는 어절을 쓴다
        private static final String WORD = "천천히";
        private static final String SYLLABLE = "천";

        @Test
        @DisplayName("영상이 없는 음절의 가이드 시트는 영상 대신 이미지를 보여 주고 열린 상태로 유지된다")
        void guideFallsBackToImage() throws InterruptedException {
            GuideSheetPage guide = requestEvaluation(null, SeedSentences.DAILY_FIRST)
                    .waitUntilResult()
                    .openGuide(WORD, SYLLABLE);
            String syllable = guide.syllable();
            // 이미지가 네트워크로 그려지고, 실패했다면 'Guide unavailable'로 바뀔 시간을 둔다
            Thread.sleep(3_000);

            assertAll(
                    () -> assertEquals(SYLLABLE, syllable, "누른 음절의 가이드가 열려야 한다"),
                    () -> assertFalse(guide.hasVideoControl(), "영상 재생 버튼이 없어야 한다(이미지 가이드)"),
                    () -> assertFalse(guide.showsUnavailable(), "가이드 이미지가 불러와져야 한다('Guide unavailable' 아님)"),
                    () -> assertTrue(guide.isOpen(), "가이드 시트가 닫히지 않고 열려 있어야 한다"));
        }
    }

    @Nested
    @DisplayName("TC-049 평가 대기 중 AI 처리 동의를 철회하면 평가가 중단되고 평가 기회가 복구된다")
    class WithdrawConsentWhileQueued {

        @BeforeEach
        void given() {
            // worker가 평가를 시작하기 전(음성 내려받기)에서 멈춰 "평가 대기" 상태를 붙잡아 둔다
            TestSupportApi.setFakeEvaluation(null, null, true, null);
        }

        @Test
        @DisplayName("대기 중 프로필에서 동의를 철회하면 실패 안내가 뜨고 결과로 넘어가지 않으며, 기회가 2회에서 3회로 돌아온다")
        void withdrawalStopsEvaluationAndRestoresPractice() throws InterruptedException {
            EvaluationResultPage evaluation = requestEvaluation(null, SeedSentences.DAILY_FIRST);
            evaluation.showsWaiting();
            int duringEvaluation = evaluation.keepPractising().practiceEnergy().remaining();

            BottomTabs.openProfile(driver()).openAiConsent().withdrawPermission();
            // 철회를 마친 뒤 worker를 다시 진행시킨다(TC의 "worker 재시작")
            TestSupportApi.setFakeEvaluation(null, null, false, null);

            EvaluationResultPage stopped = BottomTabs.openPractice(driver()).waitUntilFailure();
            boolean noResult = !stopped.showsResult();
            int restored = BottomTabs.openHome(driver()).practiceEnergy().remaining();
            Thread.sleep(5_000);
            int restoredLater = serverPractices();

            assertAll(
                    () -> assertEquals(PRACTICES - 1, duringEvaluation, "평가 요청 직후 기회가 2회여야 한다"),
                    () -> assertTrue(noResult, "실패 안내가 뜨고 결과 화면으로 넘어가지 않아야 한다"),
                    () -> assertEquals(PRACTICES, restored, "홈 평가 기회가 3회로 돌아와야 한다"),
                    () -> assertEquals(PRACTICES, restoredLater, "잠시 뒤에도 3회여야 한다"));
        }
    }

    @Nested
    @DisplayName("TC-062 평가 결과 화면에서 문장을 저장하거나 저장 해제할 수 있다")
    class SaveFromResult {

        private long sentenceId;

        @BeforeEach
        void given() {
            sentenceId = TestSupportApi.recommendedSentenceId(accessToken, SeedSentences.DAILY_FIRST);
            TestSupportApi.ensureSentenceNotSaved(accessToken, sentenceId);
        }

        @Test
        @DisplayName("결과 화면 북마크를 누르면 저장되어 'Saved sentences'에 보이고, 다시 누르면 해제되어 사라진다")
        void togglesSavedSentenceFromResult() {
            EvaluationResultPage result = requestEvaluation(null, SeedSentences.DAILY_FIRST).waitUntilResult();
            boolean savedBefore = result.isSaved();
            boolean savedAfterFirst = result.toggleSaved();
            boolean listedAfterSave = BottomTabs.openProfile(driver()).openSavedSentences()
                    .showsSentence(SeedSentences.DAILY_FIRST);

            boolean savedAfterSecond = BottomTabs.openPractice(driver()).toggleSaved();
            boolean listedAfterRemove = BottomTabs.openProfile(driver()).openSavedSentences()
                    .showsSentence(SeedSentences.DAILY_FIRST);

            assertAll(
                    () -> assertFalse(savedBefore, "사전조건: 결과 화면 문장이 저장되지 않은 상태"),
                    () -> assertTrue(savedAfterFirst, "첫 선택 뒤 북마크가 저장 상태여야 한다"),
                    () -> assertTrue(listedAfterSave, "'Saved sentences'에 문장이 보여야 한다"),
                    () -> assertFalse(savedAfterSecond, "두 번째 선택 뒤 북마크가 해제 상태여야 한다"),
                    () -> assertFalse(listedAfterRemove, "'Saved sentences'에서 문장이 사라져야 한다"));
        }
    }
}
