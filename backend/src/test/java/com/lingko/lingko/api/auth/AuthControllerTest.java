package com.lingko.lingko.api.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lingko.lingko.api.auth.dto.AuthTokenResponse;
import com.lingko.lingko.api.auth.dto.AuthUserResponse;
import com.lingko.lingko.api.auth.dto.RefreshTokenRequest;
import com.lingko.lingko.core.domain.auth.exception.AuthException;
import com.lingko.lingko.core.domain.auth.exception.ReviewAccessRateLimitExceededException;
import com.lingko.lingko.core.domain.auth.service.ActiveSessionAuthenticator;
import com.lingko.lingko.core.domain.auth.service.AuthService;
import com.lingko.lingko.core.domain.user.service.AccountDeletionService;
import com.lingko.lingko.core.domain.user.service.AccountDeletionUnavailableException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 로그인, 갱신 토큰 회전, 현재 기기 로그아웃의 HTTP 계약을 검증한다.
 */
@Import(SecurityConfig.class)
@WebMvcTest(AuthController.class)
class AuthControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private ActiveSessionAuthenticator activeSessionAuthenticator;
    @MockitoBean
    private AccountDeletionService accountDeletionService;
    @MockitoBean
    private ReviewAccessGuard reviewAccessGuard;

    @Test
    @DisplayName("심사용 로그인은 원격 주소별 접근 코드를 검증한 뒤 지정 계정 세션을 반환한다")
    void reviewLoginVerifiesAccessCodeBeforeIssuingSession() throws Exception {
        // Given
        String accessCode = "0000";
        when(reviewAccessGuard.authorizeAndConsume(accessCode, "203.0.113.10")).thenReturn(7L);
        when(authService.loginReviewUser(7L)).thenReturn(AuthTokenResponse.builder()
                .tokenType("Bearer")
                .accessToken("access.jwt")
                .refreshToken("refresh.jwt")
                .expiresInSeconds(1800L)
                .user(AuthUserResponse.builder().userId(7L).build())
                .build());

        // When & Then
        mockMvc.perform(post("/api/auth/review/login")
                        .with(request -> {
                            request.setRemoteAddr("203.0.113.10");
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("accessCode", accessCode))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("access.jwt"))
                .andExpect(jsonPath("$.user.userId").value(7L));

        verify(reviewAccessGuard).authorizeAndConsume(accessCode, "203.0.113.10");
        verify(authService).loginReviewUser(7L);
    }

    @Test
    @DisplayName("심사용 접근 코드는 4자 미만의 값을 요청 경계에서 거부한다")
    void reviewLoginValidatesAccessCode() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/auth/review/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("accessCode", "000"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        verifyNoInteractions(reviewAccessGuard);
        verifyNoInteractions(authService);
    }

    @Test
    @DisplayName("심사용 로그인 시도 제한은 Retry-After가 있는 429로 반환한다")
    void reviewLoginReturnsRateLimitResponse() throws Exception {
        // Given
        String accessCode = "review-code-for-controller-test";
        when(reviewAccessGuard.authorizeAndConsume(accessCode, "127.0.0.1"))
                .thenThrow(new ReviewAccessRateLimitExceededException(120));

        // When & Then
        mockMvc.perform(post("/api/auth/review/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("accessCode", accessCode))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "120"))
                .andExpect(jsonPath("$.code").value("REVIEW_ACCESS_RATE_LIMITED"));

        verifyNoInteractions(authService);
    }

    @Test
    @DisplayName("Google OAuth 로그인은 access/refresh token과 사용자 정보를 반환한다")
    void googleOauthLoginReturnsTokens() throws Exception {
        // Given
        when(authService.loginWithOAuth(any())).thenReturn(AuthTokenResponse.builder()
                .tokenType("Bearer")
                .accessToken("access.jwt")
                .refreshToken("refresh.jwt")
                .expiresInSeconds(1800L)
                .user(AuthUserResponse.builder()
                        .userId(7L)
                        .email("user@example.com")
                        .name("LingKo User")
                        .profileImageUrl("https://example.com/profile.png")
                        .build())
                .build());

        // When & Then
        mockMvc.perform(post("/api/auth/oauth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "provider", "GOOGLE",
                                "idToken", "valid-google-id-token"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.accessToken").value("access.jwt"))
                .andExpect(jsonPath("$.refreshToken").value("refresh.jwt"))
                .andExpect(jsonPath("$.expiresInSeconds").value(1800L))
                .andExpect(jsonPath("$.user.userId").value(7L))
                .andExpect(jsonPath("$.user.email").value("user@example.com"));
    }

    @Test
    @DisplayName("Apple OAuth 로그인은 identity token과 raw nonce를 함께 받는다")
    void appleOauthLoginAcceptsIdentityTokenAndRawNonce() throws Exception {
        // Given
        when(authService.loginWithOAuth(any())).thenReturn(AuthTokenResponse.builder()
                .tokenType("Bearer")
                .accessToken("access.jwt")
                .refreshToken("refresh.jwt")
                .expiresInSeconds(1800L)
                .user(AuthUserResponse.builder().userId(9L).build())
                .build());

        // When & Then
        mockMvc.perform(post("/api/auth/oauth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "provider", "APPLE",
                                "idToken", "valid-apple-identity-token",
                                "rawNonce", "raw-nonce-012345678901234567890123",
                                "displayName", "Apple Learner"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.userId").value(9L));
    }

    @Test
    @DisplayName("Apple OAuth 로그인은 raw nonce가 없으면 요청 경계에서 거부한다")
    void appleOauthLoginRequiresRawNonce() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/auth/oauth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "provider", "APPLE",
                                "idToken", "valid-apple-identity-token"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("idToken은 필수다")
    void idTokenIsRequired() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/auth/oauth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "provider", "GOOGLE",
                                "idToken", ""
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("검증 실패한 OAuth token은 401을 반환한다")
    void invalidOauthTokenReturnsUnauthorized() throws Exception {
        // Given
        when(authService.loginWithOAuth(any())).thenThrow(new AuthException("Invalid OAuth token"));

        // When & Then
        mockMvc.perform(post("/api/auth/oauth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "provider", "GOOGLE",
                                "idToken", "invalid-token"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }

    @Test
    @DisplayName("Refresh Token 갱신은 회전된 token pair를 반환한다")
    void refreshReturnsRotatedTokens() throws Exception {
        // Given
        when(authService.refresh(any())).thenReturn(AuthTokenResponse.builder()
                .tokenType("Bearer")
                .accessToken("next-access.jwt")
                .refreshToken("next-refresh.jwt")
                .expiresInSeconds(1800L)
                .user(AuthUserResponse.builder()
                        .userId(7L)
                        .email("user@example.com")
                        .name("LingKo User")
                        .build())
                .build());

        // When & Then
        mockMvc.perform(post("/api/auth/token/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "refreshToken", "current-refresh.jwt"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("next-access.jwt"))
                .andExpect(jsonPath("$.refreshToken").value("next-refresh.jwt"));
    }

    @Test
    @DisplayName("로그아웃은 현재 Refresh Token 세션을 폐기하고 204를 반환한다")
    void logoutRevokesSession() throws Exception {
        // Given
        doNothing().when(authService).logout(any(RefreshTokenRequest.class));

        // When & Then
        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "refreshToken", "current-refresh.jwt"
                        ))))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("Refresh Token은 빈 값일 수 없다")
    void refreshTokenIsRequired() throws Exception {
        // When & Then
        mockMvc.perform(post("/api/auth/token/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "refreshToken", ""
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    @DisplayName("폐기된 Refresh Token은 401을 반환한다")
    void revokedRefreshTokenReturnsUnauthorized() throws Exception {
        // Given
        when(authService.refresh(any())).thenThrow(new AuthException("Refresh token revoked"));

        // When & Then
        mockMvc.perform(post("/api/auth/token/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "refreshToken", "revoked-refresh.jwt"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }

    @Test
    @DisplayName("회원 탈퇴는 Access Token과 현재 Refresh Token을 검증하고 204를 반환한다")
    void deleteAccountRemovesAuthenticatedUser() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer("Bearer access.jwt")).thenReturn(7L);

        // When & Then
        mockMvc.perform(delete("/api/auth/account")
                        .header("Authorization", "Bearer access.jwt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "refreshToken", "current-refresh.jwt"
                        ))))
                .andExpect(status().isNoContent());

        verify(accountDeletionService).deleteAccount(
                7L,
                new RefreshTokenRequest("current-refresh.jwt")
        );
    }

    @Test
    @DisplayName("회원 탈퇴 S3 정리 실패는 내부 원인을 숨긴 재시도 가능 503으로 반환한다")
    void deleteAccountReturnsSafeRetryableFailure() throws Exception {
        // Given
        when(activeSessionAuthenticator.authenticateBearer("Bearer access.jwt")).thenReturn(7L);
        doThrow(new AccountDeletionUnavailableException(
                new IllegalStateException("sensitive S3 detail")
        )).when(accountDeletionService).deleteAccount(
                7L,
                new RefreshTokenRequest("current-refresh.jwt")
        );

        // When & Then
        mockMvc.perform(delete("/api/auth/account")
                        .header("Authorization", "Bearer access.jwt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "refreshToken", "current-refresh.jwt"
                        ))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DELETION_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value(
                        "Account deletion is temporarily unavailable. Please try again."
                ));
    }
}
