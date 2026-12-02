package com.lingko.lingko.infra.observability;

import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.statsd.StatsdMeterRegistry;
import org.springframework.boot.actuate.autoconfigure.metrics.MeterRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;

/**
 * CloudWatch custom metric을 무료 한도(월 10개) 안에 두기 위해 운영 Alarm이 쓰는 worker 지표만 보낸다.
 *
 * <p>CloudWatch는 "지표 이름 + dimension 값" 조합마다 과금한다. tag가 dimension이 되는 StatsD 경로에서는
 * {@code http.server.requests}처럼 URI·status별로 갈라지는 지표와 percentile 파생 지표가 172개까지 늘어
 * 월 약 $50이 나왔다. 그래서 접두사가 아니라 <b>정확한 이름</b>으로만 허용한다(접두사 비교는
 * {@code *.percentile}, {@code *.active} 파생 meter까지 통과시킨다). Agent의 mem·disk 2개와 합쳐 5개다.
 * 응답시간·5xx는 요청 로그({@code RequestIdFilter})를 Logs Insights로 조회한다.</p>
 *
 * <p>allowlist는 CloudWatch로 나가는 StatsD registry에만 건다. {@code MeterFilter} bean으로 등록하면
 * Spring Boot가 모든 registry에 적용해 로컬 부하 측정용 Prometheus registry까지 줄어든다.</p>
 */
@Configuration
public class ObservabilityConfig {

    static final String EXECUTIONS = "lingko.evaluation.executions";

    /** 운영 Alarm(worker heartbeat·backlog·최종 실패)이 조회하는 지표. 새 지표를 넣으면 무료 한도를 다시 계산한다. */
    private static final Set<String> EXPORTED_METRICS = Set.of(
            "lingko.evaluation.worker.heartbeat.age.seconds",
            "lingko.evaluation.oldest.pending.age.seconds",
            EXECUTIONS
    );

    /** 최종 실패 Alarm만 쓰므로 실행 결과 중 이 outcome만 보낸다. 다른 outcome은 outcome 값마다 지표가 하나씩 늘어난다. */
    private static final String ALARMED_OUTCOME = "terminal_failure";

    /** StatsD registry가 만들어질 때 allowlist를 적용한다. 다른 registry에는 영향을 주지 않는다. */
    @Bean
    public MeterRegistryCustomizer<StatsdMeterRegistry> statsdMetricAllowlist() {
        return registry -> registry.config().meterFilter(cloudWatchMetricAllowlist());
    }

    /** 목록 밖의 지표는 기본 거부한다. 거부된 meter는 no-op이 되어 애플리케이션 동작에는 영향이 없다. */
    public MeterFilter cloudWatchMetricAllowlist() {
        return MeterFilter.denyUnless(id -> EXPORTED_METRICS.contains(id.getName())
                && (!EXECUTIONS.equals(id.getName()) || ALARMED_OUTCOME.equals(id.getTag("outcome"))));
    }
}
