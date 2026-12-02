package com.lingko.lingko.api.testsupport;

import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * e2e 프로필의 가짜 외부 서비스(로컬 저장소·고정 점수 평가기·영상 없음)로 평가 흐름이 운영 API 그대로 끝까지 도는지 검증한다.
 *
 * <p>앱 스모크 E2E와 같은 순서(업로드 티켓 → 업로드 URL로 PUT → Idempotency 작업 생성 → worker 평가 → 결과 → 기회 차감 →
 * 기록)를 API로 밟는다. 앱처럼 worker를 켜 둔 채 작업 상태가 끝날 때까지 폴링한다.</p>
 *
 * <p>{@code /test-support/fake-evaluation} 제어로 평가 실패·평가 전 대기를 켜면 운영의 재시도·최종 실패·AI 동의 재확인
 * 경로를 그대로 타 평가 기회가 복구되는지도 확인한다. 테스트마다 제어를 기본값으로 되돌린다.</p>
 */
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:e2e_fake_evaluation;MODE=MySQL;DATABASE_TO_UPPER=false",
        "evaluation.worker.enabled=true",
        "evaluation.worker.poll-delay-ms=100",
        "evaluation.cleanup.enabled=false",
        // 실패 TC가 재시도 3번을 기다리지 않도록 재시도 간격을 없앤다(최대 시도 횟수는 운영 기본값 3)
        "evaluation.worker.retry-delay-seconds=0",
        "e2e.fake-evaluation.delay-ms=0"
})
@AutoConfigureMockMvc
@ActiveProfiles({"integration", "e2e"})
class E2eFakeEvaluationFlowIntegrationTest {

    @Autowired private MockMvc mockMvc;

    private String token;

    @BeforeEach
    void givenThreePracticesAndNoHistory() throws Exception {
        String body = mockMvc.perform(post("/test-support/sessions"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        token = JsonPath.read(body, "$.accessToken");
        mockMvc.perform(put("/test-support/quota").param("remaining", "3")).andExpect(status().isOk());
        mockMvc.perform(delete("/test-support/evaluations")).andExpect(status().isOk());
    }

    @AfterEach
    void resetFakeEvaluation() throws Exception {
        mockMvc.perform(delete("/test-support/fake-evaluation")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("업로드 → 작업 생성 → worker 평가가 고정 점수 결과로 끝나고 기회 1회 차감·기록 1건이 남는다")
    void evaluationFlowCompletesWithFixedScores() throws Exception {
        String jobId = submitEvaluation();

        assertThat(waitForTerminalStatus(jobId)).isEqualTo("SUCCEEDED");

        mockMvc.perform(get("/api/evaluations/jobs/" + jobId).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.result.overallScore").value(85))
                .andExpect(jsonPath("$.result.scoreBreakdown.fluency").value(80))
                .andExpect(jsonPath("$.result.words[0].text").value("으마글"))
                .andExpect(jsonPath("$.result.words[0].score").value(82));
        mockMvc.perform(get("/api/quota/today").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.remainingPractices").value(2));
        mockMvc.perform(get("/api/evaluations/me").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].originalText").value("음악을 들어요"))
                .andExpect(jsonPath("$.items[0].overallScore").value(85));
    }

    @Test
    @DisplayName("가짜 평가기 실패를 켜면 재시도를 모두 소진해 최종 실패하고 예약한 평가 기회가 복구된다")
    void failingEvaluatorRestoresReservedPractice() throws Exception {
        mockMvc.perform(put("/test-support/fake-evaluation").param("failing", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failing").value(true));

        String jobId = submitEvaluation();

        assertThat(waitForTerminalStatus(jobId)).isEqualTo("FAILED");
        mockMvc.perform(get("/api/evaluations/jobs/" + jobId).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.errorCode").value("EVALUATION_FAILED"));
        mockMvc.perform(get("/api/quota/today").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.remainingPractices").value(3));
        mockMvc.perform(get("/api/evaluations/me").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    @DisplayName("평가 전 대기 중 AI 처리 동의를 철회하면 평가가 중단되고 예약한 평가 기회가 복구된다")
    void withdrawingConsentWhileHeldStopsEvaluation() throws Exception {
        mockMvc.perform(put("/test-support/fake-evaluation").param("holdDownload", "true"))
                .andExpect(jsonPath("$.holdDownload").value(true));
        String jobId = submitEvaluation();
        // 예약 직후에는 기회가 줄어 있다(앱 화면의 '2/5')
        mockMvc.perform(get("/api/quota/today").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.remainingPractices").value(2));

        String consent = mockMvc.perform(get("/api/legal/ai-consent").header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getContentAsString();
        String noticeVersion = JsonPath.read(consent, "$.noticeVersion");
        mockMvc.perform(post("/api/legal/ai-consent")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"granted\":false,\"noticeVersion\":\"" + noticeVersion + "\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/test-support/fake-evaluation").param("holdDownload", "false")).andExpect(status().isOk());

        assertThat(waitForTerminalStatus(jobId)).isEqualTo("FAILED");
        mockMvc.perform(get("/api/evaluations/jobs/" + jobId).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.errorCode").value("AI_CONSENT_REQUIRED"));
        mockMvc.perform(get("/api/quota/today").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.remainingPractices").value(3));
    }

    @Test
    @DisplayName("가이드 샘플 영상은 iOS 플레이어처럼 Range로 요청하면 206 video/mp4 조각을 돌려준다")
    void guideVideoSupportsRangeRequests() throws Exception {
        mockMvc.perform(get("/test-support/guide-video.mp4").header(HttpHeaders.RANGE, "bytes=0-1"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "video/mp4"))
                .andExpect(content().bytes(new byte[] {0, 0}));
    }

    @Test
    @DisplayName("음수 지연은 400이다")
    void rejectsNegativeDelay() throws Exception {
        mockMvc.perform(put("/test-support/fake-evaluation").param("delayMs", "-1"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("저장소가 발급하지 않은 형식의 key로는 업로드할 수 없다(경로 조작 방지)")
    void rejectsUnknownUploadKey() throws Exception {
        mockMvc.perform(put("/test-support/uploads").param("key", "evaluation-audio/1/../../etc/passwd")
                        .contentType("audio/wav")
                        .content(silentWav()))
                .andExpect(status().isBadRequest());
    }

    /** 앱과 같은 순서로 업로드 티켓 → 업로드 URL PUT → 작업 생성까지 하고 작업 ID를 돌려준다. 문장은 '음악을 들어요'다. */
    private String submitEvaluation() throws Exception {
        byte[] wav = silentWav();
        String ticket = mockMvc.perform(post("/api/evaluations/uploads")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fileName\":\"recording.wav\",\"contentType\":\"audio/wav\",\"contentLength\":"
                                + wav.length + "}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String objectKey = JsonPath.read(ticket, "$.objectKey");
        URI uploadUrl = URI.create(JsonPath.read(ticket, "$.uploadUrl"));
        assertThat(uploadUrl.getPath()).isEqualTo("/test-support/uploads");

        // 앱처럼 티켓의 업로드 URL로 인증 없이 PUT한다
        mockMvc.perform(put(uploadUrl.getPath() + "?" + uploadUrl.getRawQuery())
                        .contentType("audio/wav")
                        .content(wav))
                .andExpect(status().isOk());

        String job = mockMvc.perform(post("/api/evaluations/jobs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"objectKey\":\"" + objectKey + "\",\"text\":\"음악을 들어요\"}"))
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(job, "$.jobId");
    }

    /** worker가 작업을 끝낼 때까지 앱처럼 상태를 폴링한다. 10초 안에 끝나지 않으면 마지막 상태를 돌려준다. */
    private String waitForTerminalStatus(String jobId) throws Exception {
        String status = "";
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            String body = mockMvc.perform(get("/api/evaluations/jobs/" + jobId).header("Authorization", "Bearer " + token))
                    .andReturn().getResponse().getContentAsString();
            status = JsonPath.read(body, "$.status");
            if (status.equals("SUCCEEDED") || status.equals("FAILED")) {
                return status;
            }
            Thread.sleep(100);
        }
        return status;
    }

    /** 0.1초 무음 16-bit mono PCM 16kHz WAV. 평가 전 WAV header 검증을 그대로 통과하는 최소 음성이다. */
    private static byte[] silentWav() {
        int sampleRate = 16_000;
        int dataBytes = sampleRate / 10 * 2;
        ByteBuffer wav = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes()).putInt(36 + dataBytes).put("WAVE".getBytes())
                .put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(sampleRate).putInt(sampleRate * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes()).putInt(dataBytes);
        return wav.array();
    }
}
