package com.lingko.lingko.infra.pronunciation;

import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * E2E 가짜 외부 서비스(평가기·음성 저장소·영상 생성기)의 동작을 테스트가 실행 중에 바꾸는 스위치.
 *
 * <p>평가 기회 복구(평가 실패), 평가 대기 중 화면 이탈(긴 지연), 평가 전 AI 동의 철회(다운로드 대기), 가이드 영상
 * 재생(영상 생성) TC는 운영 코드 경로를 그대로 타되 외부 서비스 결과만 달라야 한다. Backend를 다시 띄우지 않고
 * 테스트마다 바꿀 수 있도록 프로세스 메모리에 두고 {@code PUT /test-support/fake-evaluation}으로 바꾼다.
 * 테스트는 끝나면 {@link #reset()}으로 기본값(2초 뒤 고정 점수, 실패 없음, 대기 없음, 영상 없음)을 되돌려야 다음 테스트가 흔들리지 않는다.</p>
 *
 * <p>평가 worker가 API와 같은 프로세스에서 돌 때만 의미가 있다(e2e 로컬 음성 저장소와 같은 전제).
 * {@code e2e} 프로필에서만 등록된다.</p>
 */
@Profile("e2e")
@Component
public class E2eFakeEvaluationControl {

    // 다운로드 대기가 풀리지 않아도 worker thread가 영원히 묶이지 않도록 둔 상한. 테스트 한 건보다 길다
    private static final Duration MAX_HOLD = Duration.ofMinutes(3);

    private final long defaultDelayMs;

    private volatile long delayMs;
    private volatile boolean failing;
    private volatile boolean holdDownload;
    private volatile boolean videoEnabled;

    public E2eFakeEvaluationControl(@Value("${e2e.fake-evaluation.delay-ms:2000}") long defaultDelayMs) {
        this.defaultDelayMs = defaultDelayMs;
        reset();
    }

    /**
     * 바꿀 값만 넘긴다. null인 항목은 지금 값을 유지한다.
     *
     * @param delayMs 평가기가 결과를 돌려주기 전 기다리는 시간(0 이상)
     * @param failing true면 평가기가 매 시도마다 일시 장애처럼 예외를 던진다. worker 재시도를 모두 소진해 평가가 최종 실패한다
     * @param holdDownload true면 worker가 음성을 내려받는 단계에서 false가 될 때까지 기다린다. 평가 시작 전 상태를 붙잡아 둔다
     * @param videoEnabled true면 영상 생성기가 재생 가능한 샘플 영상 URL을 돌려준다. false면 영상 없음(정적 이미지로 강등)
     */
    public synchronized void update(Long delayMs, Boolean failing, Boolean holdDownload, Boolean videoEnabled) {
        if (delayMs != null) {
            if (delayMs < 0) {
                throw new IllegalArgumentException("delayMs는 0 이상이어야 한다: " + delayMs);
            }
            this.delayMs = delayMs;
        }
        if (failing != null) {
            this.failing = failing;
        }
        if (holdDownload != null) {
            this.holdDownload = holdDownload;
        }
        if (videoEnabled != null) {
            this.videoEnabled = videoEnabled;
        }
    }

    public synchronized void reset() {
        this.delayMs = defaultDelayMs;
        this.failing = false;
        this.holdDownload = false;
        this.videoEnabled = false;
    }

    public long delayMs() {
        return delayMs;
    }

    public boolean failing() {
        return failing;
    }

    public boolean holdDownload() {
        return holdDownload;
    }

    public boolean videoEnabled() {
        return videoEnabled;
    }

    /** {@link #holdDownload}가 켜져 있는 동안 기다린다. 상한을 넘기면 대기를 풀고 그대로 진행한다. */
    public void awaitDownloadRelease() {
        Instant deadline = Instant.now().plus(MAX_HOLD);
        while (holdDownload && Instant.now().isBefore(deadline)) {
            sleep(100);
        }
    }

    static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("e2e fake evaluation interrupted", exception);
        }
    }
}
