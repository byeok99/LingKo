package com.lingko.lingko.api.quota;

import com.lingko.lingko.api.quota.dto.PracticeQuotaResponse;
import com.lingko.lingko.api.quota.dto.AdRewardSessionResponse;
import com.lingko.lingko.api.quota.dto.AdRewardSessionStatusResponse;
import com.lingko.lingko.core.domain.quota.entity.AdRewardSessionStatus;
import com.lingko.lingko.core.domain.quota.service.AdRewardService;
import com.lingko.lingko.core.domain.auth.exception.AuthException;
import com.lingko.lingko.core.domain.auth.service.ActiveSessionAuthenticator;
import com.lingko.lingko.core.domain.quota.service.PracticeQuotaService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import com.lingko.lingko.api.auth.SecurityConfig;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 공통 활성 세션 인증 경계를 통한 할당량 접근을 검증한다.
 */
@Import(SecurityConfig.class)
@WebMvcTest(PracticeQuotaController.class)
class PracticeQuotaControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PracticeQuotaService quotaService;

    @MockitoBean
    private AdRewardService adRewardService;

    @MockitoBean
    private ActiveSessionAuthenticator activeSessionAuthenticator;

    @Test
    @DisplayName("GET /api/quota/today는 JWT 사용자 기준 오늘 quota를 반환한다")
    void getTodayQuota() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer("Bearer valid-access-token")).thenReturn(7L);
        when(quotaService.getTodayQuota(7L)).thenReturn(new PracticeQuotaResponse(
                LocalDate.of(2026, 6, 29),
                5,
                2,
                1,
                4,
                OffsetDateTime.of(2026, 6, 29, 1, 30, 0, 0, ZoneOffset.ofHours(9)),
                OffsetDateTime.of(2026, 6, 29, 0, 48, 12, 0, ZoneOffset.ofHours(9))
        ));

        // When & Then
        mockMvc.perform(get("/api/quota/today")
                        .header("Authorization", "Bearer valid-access-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.date").value("2026-06-29"))
                .andExpect(jsonPath("$.freeLimit").value(5))
                .andExpect(jsonPath("$.freeUsed").value(2))
                .andExpect(jsonPath("$.rewardedAvailable").value(1))
                .andExpect(jsonPath("$.remainingPractices").value(4))
                .andExpect(jsonPath("$.nextRefillAt").value("2026-06-29T01:30:00+09:00"))
                .andExpect(jsonPath("$.serverTime").value("2026-06-29T00:48:12+09:00"));
    }

    @Test
    @DisplayName("quota 조회는 Authorization bearer token이 필요하다")
    void authorizationHeaderIsRequired() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer(null))
                .thenThrow(new AuthException("Missing bearer token"));

        // When & Then
        mockMvc.perform(get("/api/quota/today"))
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
        mockMvc.perform(get("/api/quota/today")
                        .header("Authorization", "Bearer invalid-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }

    @Test
    @DisplayName("세션 조회 장애는 401이 아니라 500으로 응답해 앱이 정상 세션을 로그아웃하지 않게 한다")
    void sessionLookupFailureIsNotReportedAsAuthenticationFailure() throws Exception {
        // Given: token 검증 중 DB 조회가 실패한다
        when(activeSessionAuthenticator.authenticateBearer("Bearer valid-access-token"))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        // When & Then
        mockMvc.perform(get("/api/quota/today")
                        .header("Authorization", "Bearer valid-access-token"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_SERVER_ERROR"));
    }

    @Test
    @DisplayName("POST /api/quota/ad-reward-sessions는 인증 사용자용 1회성 SSV token을 만든다")
    void createsAdRewardSession() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer("Bearer valid-access-token")).thenReturn(7L);
        when(adRewardService.createSession(7L)).thenReturn(new AdRewardSessionResponse(
                "ssv-session-token",
                OffsetDateTime.of(2026, 6, 29, 1, 3, 12, 0, ZoneOffset.ofHours(9))
        ));

        // When & Then
        mockMvc.perform(post("/api/quota/ad-reward-sessions")
                        .header("Authorization", "Bearer valid-access-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionToken").value("ssv-session-token"))
                .andExpect(jsonPath("$.expiresAt").value("2026-06-29T01:03:12+09:00"));
    }

    @Test
    @DisplayName("GET /api/quota/ad-reward-sessions/{token}은 인증 사용자의 검증 상태를 반환한다")
    void getsAdRewardSessionStatus() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer("Bearer valid-access-token")).thenReturn(7L);
        when(adRewardService.getSessionStatus(7L, "ssv-session-token"))
                .thenReturn(new AdRewardSessionStatusResponse(AdRewardSessionStatus.COMPLETED, true));

        // When & Then
        mockMvc.perform(get("/api/quota/ad-reward-sessions/ssv-session-token")
                        .header("Authorization", "Bearer valid-access-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.credited").value(true));
    }

    @Test
    @DisplayName("기존 client 직접 보상 지급 endpoint는 더 이상 노출하지 않는다")
    void rejectsLegacyClientRewardClaim() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/quota/ad-rewards")
                        .header("Authorization", "Bearer valid-access-token")
                        .contentType("application/json")
                        .content("{\"rewardEventId\":\"forged-event\"}"))
                .andExpect(status().isGone());
    }
}
