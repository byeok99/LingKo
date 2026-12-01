package com.lingko.lingko.api.auth;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.access.WebInvocationPrivilegeEvaluator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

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
 *   <li>{@code @AuthenticationPrincipal}로 사용자를 받는 handler는 모두 보호된다(controller의 null 미검사 전제).</li>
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

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Autowired
    private WebInvocationPrivilegeEvaluator privilegeEvaluator;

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
    @DisplayName("@AuthenticationPrincipal로 사용자를 받는 handler는 모두 security 규칙상 익명 접근이 거부된다")
    void everyPrincipalHandlerRequiresAuthentication() {
        // HTTP 401만 보면 service가 null 사용자를 AuthException으로 거부한 경우와 구분되지 않으므로
        // handler를 실행하지 않고 인가 규칙 자체를 판정한다.
        AnonymousAuthenticationToken anonymous = new AnonymousAuthenticationToken(
                "probe", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));
        // Given: controller가 null 검사 없이 userId를 쓰는 handler 목록
        List<String> checked = new ArrayList<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            boolean usesPrincipal = Arrays.stream(entry.getValue().getMethodParameters())
                    .anyMatch(parameter -> parameter.hasParameterAnnotation(AuthenticationPrincipal.class));
            if (!usesPrincipal) {
                continue;
            }
            for (String pattern : entry.getKey().getPatternValues()) {
                String path = pattern.replaceAll("\\{[^}]+}", "1");
                for (RequestMethod method : entry.getKey().getMethodsCondition().getMethods()) {
                    // When & Then
                    assertThat(privilegeEvaluator.isAllowed("", path, method.name(), anonymous))
                            .as("%s %s는 공개 목록에 있으면 안 된다", method, path)
                            .isFalse();
                    checked.add(method + " " + path);
                }
            }
        }
        // 검사 대상이 사라지면(annotation 변경 등) 이 테스트가 아무것도 보장하지 못하므로 함께 실패시킨다.
        assertThat(checked).contains("GET /api/quota/today", "DELETE /api/auth/account");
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
