package com.lingko.lingko.api.auth;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실제 context의 {@link SecurityConfig} filter chain이 지키는 인증 계약을 검증한다.
 *
 * <ul>
 *   <li>공개 목록에 없는 경로는 mapping 존재 여부와 관계없이 인증을 요구한다(새 endpoint 누락 회귀 방지).</li>
 *   <li>401 본문은 controller 인증 실패와 같은 ErrorResponse 형식이고 응답 header의 request id를 담는다.</li>
 *   <li>공개 endpoint는 잘못된 token이 실려 와도 무시하고 성공한다(도입 전 동작 유지).</li>
 *   <li>로그아웃한 세션의 Access token은 만료 전이라도 즉시 거부된다(DB 세션 확인 유지).</li>
 * </ul>
 * 세션 발급은 e2e profile의 test-support API를 쓴다.
 */
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
@AutoConfigureMockMvc
@ActiveProfiles({"integration", "e2e"})
class SecurityFilterChainIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("인증 없는 보호 endpoint 요청은 request id를 담은 AUTHENTICATION_FAILED 401이다")
    void protectedEndpointWithoutTokenReturnsErrorResponse() throws Exception {
        // When
        MvcResult result = mockMvc.perform(get("/api/quota/today"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                .andExpect(jsonPath("$.message").value("Authentication failed"))
                .andReturn();

        // Then
        String requestId = result.getResponse().getHeader("X-Request-Id");
        assertThat(requestId).isNotBlank();
        assertThat((String) JsonPath.read(result.getResponse().getContentAsString(), "$.requestId"))
                .isEqualTo(requestId);
    }

    @Test
    @DisplayName("공개 목록에 없는 경로는 등록되지 않았어도 인증 없이 401이다")
    void unlistedPathIsDeniedByDefault() throws Exception {
        // When & Then
        mockMvc.perform(get("/api/not-yet-reviewed-endpoint"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("공개 endpoint는 잘못된 Bearer token이 있어도 성공한다")
    void publicEndpointIgnoresInvalidToken() throws Exception {
        // When & Then
        mockMvc.perform(get("/legal/terms").header("Authorization", "Bearer not-a-jwt"))
                .andExpect(status().isOk())
                // Spring Security 기본 보안 header가 공개 응답에도 붙는다
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    @DisplayName("로그아웃한 세션의 Access token은 즉시 401이다")
    void loggedOutSessionIsRejectedImmediately() throws Exception {
        // Given
        String session = mockMvc.perform(post("/test-support/sessions"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String accessToken = JsonPath.read(session, "$.accessToken");
        String refreshToken = JsonPath.read(session, "$.refreshToken");
        mockMvc.perform(get("/api/quota/today").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());

        // When
        mockMvc.perform(post("/api/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isNoContent());

        // Then
        mockMvc.perform(get("/api/quota/today").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
    }
}
