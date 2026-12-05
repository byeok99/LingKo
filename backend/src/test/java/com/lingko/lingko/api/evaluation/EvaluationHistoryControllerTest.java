package com.lingko.lingko.api.evaluation;

import com.lingko.lingko.api.evaluation.dto.PracticeHistoryItemResponse;
import com.lingko.lingko.api.evaluation.dto.PracticeHistoryResponse;
import com.lingko.lingko.api.evaluation.dto.PracticeResultResponse;
import com.lingko.lingko.api.evaluation.dto.PracticeSummaryResponse;
import com.lingko.lingko.core.domain.auth.exception.AuthException;
import com.lingko.lingko.core.domain.auth.service.ActiveSessionAuthenticator;
import com.lingko.lingko.core.domain.evaluation.service.EvaluationHistoryService;
import com.lingko.lingko.core.domain.evaluation.service.WeakSoundService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import com.lingko.lingko.api.auth.SecurityConfig;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 활성 세션 인증을 통한 평가 기록 소유권을 검증한다.
 */
@Import(SecurityConfig.class)
@WebMvcTest(EvaluationHistoryController.class)
class EvaluationHistoryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EvaluationHistoryService historyService;

    @MockitoBean
    private WeakSoundService weakSoundService;

    @MockitoBean
    private ActiveSessionAuthenticator activeSessionAuthenticator;

    @Test
    @DisplayName("GET /api/evaluations/me는 JWT principal 기준 학습 기록 page를 반환한다")
    void getMyEvaluationHistory() throws Exception {
        // Given
        PracticeHistoryResponse response = PracticeHistoryResponse.builder()
                .items(List.of(PracticeHistoryItemResponse.builder()
                        .evaluationLogId(10L)
                        .sentenceId(1L)
                        .source("RECOMMENDED")
                        .originalText("맛있겠다.")
                        .standardPronunciation("마싯게따.")
                        .romanizedPronunciation("ma-sit-ge-tta")
                        .recognizedText("마싣게따")
                        .overallScore(82)
                        .gradeLabel("Good")
                        .summary("Good pronunciation.")
                        .scoreBreakdown(PracticeResultResponse.ScoreBreakdownResponse.builder()
                                .accuracy(84)
                                .fluency(80)
                                .completeness(91)
                                .build())
                        .createdAt(Instant.parse("2026-06-26T06:00:00Z"))
                        .build()))
                .page(0)
                .size(10)
                .totalItems(1)
                .totalPages(1)
                .hasNext(false)
                .bestScore(82)
                .build();
        when(activeSessionAuthenticator.authenticateBearer("Bearer valid-access-token")).thenReturn(7L);
        when(historyService.findHistory(7L, 0, 10)).thenReturn(response);

        // When & Then
        mockMvc.perform(get("/api/evaluations/me")
                        .header("Authorization", "Bearer valid-access-token")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].evaluationLogId").value(10L))
                .andExpect(jsonPath("$.items[0].source").value("RECOMMENDED"))
                .andExpect(jsonPath("$.items[0].romanizedPronunciation").value("ma-sit-ge-tta"))
                .andExpect(jsonPath("$.items[0].overallScore").value(82))
                .andExpect(jsonPath("$.items[0].scoreBreakdown.accuracy").value(84))
                // 시간대 없는 값이면 앱이 기기 시간으로 해석해 서버(UTC)와 9시간 어긋나므로 UTC 표시(Z)까지 계약으로 본다
                .andExpect(jsonPath("$.items[0].createdAt").value("2026-06-26T06:00:00Z"))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.bestScore").value(82));
    }

    @Test
    @DisplayName("GET /api/evaluations/me/summary는 JWT principal 기준 평균 점수 요약을 반환하고, 기록 없는 평균은 null로 둔다")
    void getMyPracticeSummary() throws Exception {
        // Given: 직전 7일 기록이 없어 previousAverage가 null인 사용자
        when(activeSessionAuthenticator.authenticateBearer("Bearer valid-access-token")).thenReturn(7L);
        when(historyService.summarize(7L)).thenReturn(new PracticeSummaryResponse(12, 78, 80, 75, 79, 3, 83, null));

        // When & Then
        mockMvc.perform(get("/api/evaluations/me/summary")
                        .header("Authorization", "Bearer valid-access-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalPractices").value(12))
                .andExpect(jsonPath("$.averageScore").value(78))
                .andExpect(jsonPath("$.averageAccuracy").value(80))
                .andExpect(jsonPath("$.averageFluency").value(75))
                .andExpect(jsonPath("$.averageCompleteness").value(79))
                .andExpect(jsonPath("$.recentPractices").value(3))
                .andExpect(jsonPath("$.recentAverage").value(83))
                // 앱은 null을 "지난주 기록 없음"으로 읽고 비교를 숨긴다. 0으로 바뀌면 지난주 0점으로 오해한다
                .andExpect(jsonPath("$.previousAverage").value(nullValue()));
    }

    @Test
    @DisplayName("평균 점수 요약도 Authorization bearer token이 필요하다")
    void summaryRequiresAuthorization() throws Exception {
        mockMvc.perform(get("/api/evaluations/me/summary"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }

    @Test
    @DisplayName("학습 기록은 Authorization bearer token이 필요하다")
    void authorizationHeaderIsRequired() throws Exception {
        // Given: Authorization header 없음. filter가 익명으로 두고 entry point가 401로 응답한다

        // When & Then
        mockMvc.perform(get("/api/evaluations/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }

    @Test
    @DisplayName("유효하지 않은 bearer token은 401을 반환한다")
    void invalidBearerTokenReturnsUnauthorized() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer("Bearer invalid-token"))
                .thenThrow(new AuthException("Invalid access token"));

        // When & Then
        mockMvc.perform(get("/api/evaluations/me")
                        .header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }

    @Test
    @DisplayName("학습 기록 page size는 50 이하로 제한한다")
    void sizeMustBeAtMost50() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer("Bearer valid-access-token")).thenReturn(7L);

        // When & Then
        mockMvc.perform(get("/api/evaluations/me")
                        .header("Authorization", "Bearer valid-access-token")
                        .param("size", "51"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
}
