package com.lingko.lingko.infra.observability;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 외부 호출 metric이 bounded provider·outcome만 사용하고, CloudWatch allowlist가 무료 한도에 맞춰
 * Alarm용 worker 지표만 통과시키는지 검증한다.
 */
class MicrometerExternalCallTelemetryTest {

    @Test
    void recordsProviderOutcomeAndDuration() {
        // Given
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerExternalCallTelemetry telemetry = new MicrometerExternalCallTelemetry(registry);

        // When
        telemetry.record("azure", "success", 2_000_000L);

        // Then
        assertThat(registry.get("lingko.external.requests")
                .tags("provider", "azure", "outcome", "success").counter().count()).isEqualTo(1);
        assertThat(registry.get("lingko.external.duration")
                .tags("provider", "azure", "outcome", "success").timer().count()).isEqualTo(1);
    }

    @Test
    void deniesMetricsOutsideTheCloudWatchAllowlist() {
        // Given
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.config().meterFilter(new ObservabilityConfig().cloudWatchMetricAllowlist());

        // When
        registry.counter("unbounded.user.metric", "userId", "7").increment();
        registry.counter("lingko.evaluation.executions", "outcome", "terminal_failure").increment();

        // Then
        assertThat(registry.find("unbounded.user.metric").counter()).isNull();
        assertThat(registry.get("lingko.evaluation.executions").counter().count()).isEqualTo(1);
    }

    @Test
    void exportsOnlyAlarmMetricsToStayWithinCloudWatchFreeTier() {
        // Given: 과금 172개 중 대부분을 차지했던 HTTP·JVM 지표와 percentile 파생 지표
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.config().meterFilter(new ObservabilityConfig().cloudWatchMetricAllowlist());

        // When
        registry.timer("http.server.requests", "uri", "/api/quota/today").record(java.time.Duration.ofMillis(5));
        registry.gauge("http.server.requests.active", 1);
        registry.gauge("http.server.requests.percentile", 1);
        registry.gauge("jvm.memory.used", 1);
        registry.gauge("lingko.evaluation.duration.percentile", 1);
        registry.counter("lingko.evaluation.executions", "outcome", "completed").increment();
        registry.gauge("lingko.evaluation.worker.heartbeat.age.seconds", 30);
        registry.gauge("lingko.evaluation.oldest.pending.age.seconds", 0);

        // Then: Alarm이 쓰는 worker 지표 2개만 남는다. 최종 실패가 아닌 실행 결과는 보내지 않는다
        assertThat(registry.getMeters())
                .extracting(meter -> meter.getId().getName())
                .containsExactlyInAnyOrder(
                        "lingko.evaluation.worker.heartbeat.age.seconds",
                        "lingko.evaluation.oldest.pending.age.seconds");
    }
}
