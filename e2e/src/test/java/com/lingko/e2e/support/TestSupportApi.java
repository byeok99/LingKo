package com.lingko.e2e.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 앱을 띄우기 전에 backend의 {@code e2e} 프로필 전용 test-support API로 서버 상태를 맞춘다.
 *
 * <p>화면 조작으로 사전조건(평가 기회 3회 등)을 만들면 느리고 이전 실행 결과에 흔들리므로 서버에서 직접 맞춘다.
 * 실패하면 상태 코드와 본문을 담아 바로 예외를 던진다. 사전조건 실패를 삼키면 뒤의 화면 assert가
 * 엉뚱한 이유로 실패해 원인을 찾기 어렵기 때문이다.</p>
 */
public final class TestSupportApi {

    // 앱 E2E 빌드의 LINGKO_API_BASE_URL과 같은 backend를 가리켜야 한다
    private static final URI API_URL = URI.create(System.getProperty("api.url", "http://127.0.0.1:8080"));
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private TestSupportApi() {
    }

    /**
     * 고정 테스트 사용자를 만들고(이미 있으면 재사용) 그 사용자의 access token을 돌려준다.
     * 이 호출 없이 quota를 설정하면 처음 실행할 때 409다. token은 보호 API로 사전조건을 맞출 때 쓴다.
     */
    public static String ensureE2eUser() {
        String body = send(HttpRequest.newBuilder(API_URL.resolve("/test-support/sessions"))
                .POST(HttpRequest.BodyPublishers.noBody()));
        return ServerQuota.required(body, "\"accessToken\":\"([^\"]+)\"");
    }

    /**
     * 앱과 같은 조회 조건(limit=50)으로 추천 문장을 받아 {@code originalText}가 같은 문장의 id를 찾는다.
     * 화면에는 id가 없으므로, 서버 사전조건을 문장 글자로 지정하기 위해 쓴다.
     */
    public static long recommendedSentenceId(String accessToken, String originalText) {
        String body = send(authorized(HttpRequest.newBuilder(
                API_URL.resolve("/api/sentences/recommended?limit=50")), accessToken).GET());
        // shortcut: 항목 안에서 sentenceId가 originalText보다 앞에 오는 응답 순서에 기댄다. 구조가 바뀌면 JSON 라이브러리로 바꾼다
        Matcher matcher = Pattern.compile(
                "\\{\"sentenceId\":(\\d+),[^{}]*?\"originalText\":\"" + Pattern.quote(originalText) + "\"")
                .matcher(body);
        if (!matcher.find()) {
            throw new IllegalStateException("추천 문장에 없다(시드 변경 여부 확인): " + originalText);
        }
        return Long.parseLong(matcher.group(1));
    }

    /**
     * 문장을 "저장 안 됨" 상태로 맞춘다.
     * 서버 API는 원하는 상태를 받지 않고 현재 상태를 뒤집으므로, 뒤집은 결과가 저장이면 한 번 더 뒤집는다.
     */
    public static void ensureSentenceNotSaved(String accessToken, long sentenceId) {
        for (int i = 0; i < 2; i++) {
            String body = send(authorized(HttpRequest.newBuilder(
                    API_URL.resolve("/api/sentences/saved/" + sentenceId)), accessToken)
                    .method("PATCH", HttpRequest.BodyPublishers.noBody()));
            if (body.contains("\"saved\":false")) {
                return;
            }
        }
        throw new IllegalStateException("두 번 뒤집어도 저장 해제되지 않았다: sentenceId=" + sentenceId);
    }

    /**
     * 사용자의 저장 문장을 모두 해제한다. 저장 목록 순서·개수를 보는 TC가 이전 실행이나 다른 TC가 남긴 저장에 흔들리지 않게 한다.
     * 해제 API는 상태를 뒤집으므로 지금 저장된 것만 한 번씩 뒤집는다.
     */
    public static void clearSavedSentences(String accessToken) {
        for (long sentenceId : savedSentenceIds(accessToken)) {
            ensureSentenceNotSaved(accessToken, sentenceId);
        }
        if (!savedSentenceIds(accessToken).isEmpty()) {
            throw new IllegalStateException("저장 문장이 모두 해제되지 않았다: " + savedSentenceIds(accessToken));
        }
    }

    /**
     * 문장을 "저장됨" 상태로 맞춘다. 서버는 저장 시각 최신순으로 목록을 돌려주므로, 순서를 보는 TC는 기대하는 순서대로 이 메서드를 부른다.
     * 서버 API는 현재 상태를 뒤집으므로 뒤집은 결과가 해제면 한 번 더 뒤집는다.
     */
    public static void ensureSentenceSaved(String accessToken, long sentenceId) {
        for (int i = 0; i < 2; i++) {
            String body = send(authorized(HttpRequest.newBuilder(
                    API_URL.resolve("/api/sentences/saved/" + sentenceId)), accessToken)
                    .method("PATCH", HttpRequest.BodyPublishers.noBody()));
            if (body.contains("\"saved\":true")) {
                return;
            }
        }
        throw new IllegalStateException("두 번 뒤집어도 저장되지 않았다: sentenceId=" + sentenceId);
    }

    /** 서버 저장 목록의 문장 id. 서버가 주는 순서(최근 저장순) 그대로다. */
    public static List<Long> savedSentenceIds(String accessToken) {
        String body = send(authorized(HttpRequest.newBuilder(
                API_URL.resolve("/api/sentences/saved")), accessToken).GET());
        // shortcut: 항목 맨 앞 "sentenceId" 다음에 "source"가 오는 응답 순서에 기댄다. 구조가 바뀌면 JSON 라이브러리로 바꾼다
        Matcher matcher = Pattern.compile("\\{\"sentenceId\":(\\d+),\"source\"").matcher(body);
        List<Long> ids = new ArrayList<>();
        while (matcher.find()) {
            ids.add(Long.parseLong(matcher.group(1)));
        }
        return ids;
    }

    /**
     * 서버 저장 목록에 문장이 들어올 때까지 기다린다.
     * 앱은 저장 버튼을 누르면 화면부터 바꾸고 서버에 요청하므로(낙관적 갱신), 화면만 보고 앱을 끄면 요청이 끊길 수 있다.
     * 앱을 다시 실행하기 전에 서버 반영을 이것으로 확인한다. 시간 안에 반영되지 않으면 실패한다.
     */
    public static void waitUntilSentenceSaved(String accessToken, long sentenceId, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            String body = send(authorized(HttpRequest.newBuilder(
                    API_URL.resolve("/api/sentences/saved")), accessToken).GET());
            if (body.contains("\"sentenceId\":" + sentenceId + ",")) {
                return;
            }
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("저장 반영 대기가 중단됐다", e);
            }
        }
        throw new IllegalStateException(timeout.toSeconds() + "초 안에 서버 저장 목록에 반영되지 않았다: sentenceId=" + sentenceId);
    }

    /**
     * 사용자의 AI 처리 동의를 철회 상태로 맞춘다. 앱과 같은 사용자 API를 쓰며, 앱은 동의되지 않은 사용자가 평가를 요청하면
     * 전송 전에 동의 화면을 띄운다. 고정 사용자는 {@link #ensureE2eUser()}나 E2E 앱 시작 때마다 다시 동의 상태가 되므로
     * 앱을 띄운 뒤에 불러야 하고, 이 상태는 다음 테스트에 남지 않는다.
     * 철회 이력은 남으므로 "동의 이력이 전혀 없음"과는 서버 기록이 다르다.
     */
    public static void withdrawAiConsent(String accessToken) {
        // 안내 문서 버전은 서버가 현재 버전을 알려주는 대로 따른다. 버전이 다르면 서버가 거부한다
        String status = send(authorized(HttpRequest.newBuilder(API_URL.resolve("/api/legal/ai-consent")), accessToken).GET());
        String version = ServerQuota.required(status, "\"noticeVersion\":\"([^\"]+)\"");
        String body = send(authorized(HttpRequest.newBuilder(API_URL.resolve("/api/legal/ai-consent")), accessToken)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"granted\":false,\"noticeVersion\":\"" + version + "\"}")));
        if (!body.contains("\"granted\":false")) {
            throw new IllegalStateException("AI 처리 동의가 철회되지 않았다: " + body);
        }
    }

    /** 사용자의 전체 평가(연습) 기록 수. 앱 기록 탭과 같은 API의 {@code totalItems}다. */
    public static int evaluationHistoryCount(String accessToken) {
        String body = send(authorized(HttpRequest.newBuilder(
                API_URL.resolve("/api/evaluations/me?size=1")), accessToken).GET());
        return Integer.parseInt(ServerQuota.required(body, "\"totalItems\":(\\d+)"));
    }

    /** 고정 사용자의 현재 평가 기회. 값을 바꾸지 않고 앱 {@code GET /api/quota/today}로 조회한다. */
    public static ServerQuota currentPractices(String accessToken) {
        return ServerQuota.parse(send(authorized(HttpRequest.newBuilder(
                API_URL.resolve("/api/quota/today")), accessToken).GET()));
    }

    private static HttpRequest.Builder authorized(HttpRequest.Builder builder, String accessToken) {
        return builder.header("Authorization", "Bearer " + accessToken);
    }

    /**
     * 고정 사용자의 남은 평가 기회를 {@code remaining}(0~5)회로 맞추고 서버 기준값을 돌려준다.
     * 응답은 앱의 {@code GET /api/quota/today}와 같은 형식이라 화면 값과 비교할 기준으로 쓴다.
     */
    public static ServerQuota setRemainingPractices(int remaining) {
        String body = send(HttpRequest.newBuilder(API_URL.resolve("/test-support/quota?remaining=" + remaining))
                .PUT(HttpRequest.BodyPublishers.noBody()));
        return ServerQuota.parse(body);
    }

    /**
     * 남은 기회는 두고 다음 자연 충전 시각만 지금부터 {@code secondsFromNow}초 뒤로 옮긴 뒤, 충전이 반영된 서버 값을 돌려준다.
     * 음수(-3599까지)면 "1시간이 지난" 상태가 되어 운영 충전 규칙대로 1회 충전된다. 충전 대기가 없으면(5회) 409로 실패한다.
     * backend에 {@code PUT /test-support/quota/next-refill}(#177)이 있어야 한다.
     */
    public static ServerQuota moveNextRefill(int secondsFromNow) {
        String body = send(HttpRequest.newBuilder(
                        API_URL.resolve("/test-support/quota/next-refill?secondsFromNow=" + secondsFromNow))
                .PUT(HttpRequest.BodyPublishers.noBody()));
        return ServerQuota.parse(body);
    }

    /**
     * 화면 비교에 쓰는 서버 평가 기회 값.
     *
     * <p>{@code nextRefillAt}이 null이면 5회 보유라 충전 대기가 없다는 뜻이다. 남은 시간은 기기·호스트 시계 대신
     * 두 서버 시각의 차이로 계산한다. 앱도 같은 방식으로 카운트다운을 만들기 때문이다.</p>
     */
    public record ServerQuota(int remaining, int limit, OffsetDateTime nextRefillAt, OffsetDateTime serverTime) {

        // shortcut: 필드 4개만 정규식으로 읽는다. 응답 구조를 더 많이 다루게 되면 JSON 라이브러리로 바꾼다
        static ServerQuota parse(String json) {
            String nextRefillAt = optionalString(json, "nextRefillAt");
            return new ServerQuota(
                    Integer.parseInt(required(json, "\"remainingPractices\":(\\d+)")),
                    Integer.parseInt(required(json, "\"freeLimit\":(\\d+)")),
                    nextRefillAt == null ? null : OffsetDateTime.parse(nextRefillAt),
                    OffsetDateTime.parse(required(json, "\"serverTime\":\"([^\"]+)\"")));
        }

        /** 서버가 이 값을 돌려준 순간 기준의 다음 충전까지 남은 시간. 충전 대기가 없으면 null이다. */
        public Duration timeUntilRefill() {
            return nextRefillAt == null ? null : Duration.between(serverTime, nextRefillAt);
        }

        private static String required(String json, String regex) {
            Matcher matcher = Pattern.compile(regex).matcher(json);
            if (!matcher.find()) {
                throw new IllegalStateException("quota 응답에서 " + regex + "를 찾지 못했다: " + json);
            }
            return matcher.group(1);
        }

        private static String optionalString(String json, String field) {
            Matcher matcher = Pattern.compile("\"" + field + "\":\"([^\"]+)\"").matcher(json);
            return matcher.find() ? matcher.group(1) : null;
        }
    }

    /**
     * backend 가짜 평가(e2e 프로필)의 동작을 바꾼다. null인 항목은 그대로 둔다. 바꾼 테스트는 끝날 때 {@link #resetFakeEvaluation()}을 부른다.
     *
     * @param delayMs 평가기가 결과를 돌려주기 전 기다리는 시간
     * @param failing true면 매 시도가 일시 장애로 실패해 재시도를 모두 소진하고 평가가 최종 실패한다(기회 복구)
     * @param holdDownload true면 worker가 평가를 시작하기 전(음성 내려받기)에서 false가 될 때까지 멈춘다
     * @param videoEnabled true면 입 모양이 바뀌는 음절에 재생 가능한 샘플 가이드 영상을 만든다
     */
    public static void setFakeEvaluation(Long delayMs, Boolean failing, Boolean holdDownload, Boolean videoEnabled) {
        StringBuilder query = new StringBuilder();
        appendParam(query, "delayMs", delayMs);
        appendParam(query, "failing", failing);
        appendParam(query, "holdDownload", holdDownload);
        appendParam(query, "videoEnabled", videoEnabled);
        send(HttpRequest.newBuilder(API_URL.resolve("/test-support/fake-evaluation" + query))
                .PUT(HttpRequest.BodyPublishers.noBody()));
    }

    /** backend 가짜 평가를 기본값(2초 뒤 고정 점수, 실패·대기·영상 없음)으로 되돌린다. */
    public static void resetFakeEvaluation() {
        send(HttpRequest.newBuilder(API_URL.resolve("/test-support/fake-evaluation")).DELETE());
    }

    private static void appendParam(StringBuilder query, String name, Object value) {
        if (value != null) {
            query.append(query.isEmpty() ? '?' : '&').append(name).append('=').append(value);
        }
    }

    /**
     * 고정 사용자의 연습 기록을 모두 지운다. 기록 화면 TC가 이전 실행이나 다른 TC가 남긴 기록에 흔들리지 않게 한다.
     * 평가 기회는 그대로다. backend에 {@code DELETE /test-support/evaluations}가 있어야 한다.
     */
    public static void clearEvaluations() {
        send(HttpRequest.newBuilder(API_URL.resolve("/test-support/evaluations")).DELETE());
    }

    /**
     * "평가가 이미 끝난" 연습 기록을 records 순서(오래된 것부터)로 넣는다. 실제 평가는 거치지 않으므로
     * 기록을 읽는 화면만 검증할 수 있다. 기존 기록은 지우지 않으니 필요하면 먼저 {@link #clearEvaluations()}를 부른다.
     */
    public static void seedEvaluations(List<SeedEvaluation> records) {
        String body = "{\"records\":[" + String.join(",", records.stream().map(SeedEvaluation::json).toList()) + "]}";
        send(HttpRequest.newBuilder(API_URL.resolve("/test-support/evaluations"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    /**
     * 시드할 연습 기록 하나. sentenceId가 null이면 text로 만든 자유 문장 기록이다.
     *
     * <p>{@code standardPronunciation}이 null이면 서버가 현재 규칙으로 계산한다. 값을 주면 그 snapshot이 저장된다.
     * {@code wordScores}는 <b>표준 발음</b>을 공백으로 나눈 어절마다의 점수다. 실제 평가도 표준 발음을 기준 문장으로 쓰기 때문이다.
     * null 원소는 "신뢰할 수 없는 점수"이며, 서버 저장 규칙상 하나라도 null이면 그 기록의 모든 어절이 점수 없음이 된다.</p>
     */
    public record SeedEvaluation(Long sentenceId, String text, String standardPronunciation,
                                 int score, int accuracy, int fluency, int completeness, List<Integer> wordScores) {

        /** 세부 점수를 모두 score로 채운 자유 문장 기록. 목록·그래프처럼 종합 점수만 보는 TC에 쓴다. */
        public static SeedEvaluation custom(String text, int score, Integer... wordScores) {
            return new SeedEvaluation(null, text, null, score, score, score, score, java.util.Arrays.asList(wordScores));
        }

        String json() {
            // shortcut: 문장은 따옴표·역슬래시가 없는 한국어만 넣는다. 특수문자가 필요해지면 JSON 라이브러리로 바꾼다
            return "{"
                    + (sentenceId == null ? "\"text\":\"" + text + "\"" : "\"sentenceId\":" + sentenceId)
                    + (standardPronunciation == null ? "" : ",\"standardPronunciation\":\"" + standardPronunciation + "\"")
                    + ",\"score\":" + score + ",\"accuracy\":" + accuracy
                    + ",\"fluency\":" + fluency + ",\"completeness\":" + completeness
                    + ",\"wordScores\":[" + String.join(",", wordScores.stream().map(String::valueOf).toList()) + "]}";
        }
    }

    private static String send(HttpRequest.Builder builder) {
        HttpRequest request = builder.timeout(Duration.ofSeconds(10)).build();
        try {
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException(request.method() + " " + request.uri()
                        + " -> " + response.statusCode() + " " + response.body());
            }
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "backend에 연결하지 못했다. e2e 프로필로 실행 중인지 확인: " + request.uri(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("backend 호출이 중단됐다: " + request.uri(), e);
        }
    }
}
