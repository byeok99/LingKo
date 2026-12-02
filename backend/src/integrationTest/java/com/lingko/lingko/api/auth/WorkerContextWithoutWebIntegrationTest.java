package com.lingko.lingko.api.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.security.web.SecurityFilterChain;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 운영 evaluation-worker 컨테이너와 같은 비웹 구성({@code SPRING_MAIN_WEB_APPLICATION_TYPE=none})에서
 * application context가 기동하는지 검증한다.
 *
 * <p>회귀 배경: {@link SecurityConfig}가 servlet 전용 bean({@code HttpSecurity}, {@code handlerExceptionResolver})을
 * 요구해 worker가 {@code APPLICATION FAILED TO START}로 기동하지 못했고, 배포가 health check 실패로 롤백됐다.
 * 다른 통합 테스트는 모두 servlet context라 이 구성을 검증하지 않았다.</p>
 */
@SpringBootTest(properties = {
        "spring.main.web-application-type=none",
        "spring.datasource.url=jdbc:h2:mem:worker_context_without_web;MODE=MySQL;DATABASE_TO_UPPER=false",
        "evaluation.worker.enabled=false",
        "evaluation.cleanup.enabled=false"
})
class WorkerContextWithoutWebIntegrationTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void startsWithoutServletSecurityChain() {
        // worker에는 HTTP 요청이 없으므로 filter chain도 만들지 않아야 한다.
        assertThat(context.getBeansOfType(SecurityFilterChain.class)).isEmpty();
    }
}
