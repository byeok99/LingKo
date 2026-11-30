package com.lingko.e2e.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * 테스트 하나가 끝날 때마다 결과를 JSON 한 줄로 남긴다. {@code scripts/e2e_to_notion.py}가 이 파일을 읽어 Notion에 기록한다.
 *
 * <p>Gradle의 JUnit XML에는 {@code @Nested} 클래스의 {@code @DisplayName}이 남지 않아 TC ID를 알 수 없다.
 * 그래서 상위 컨테이너까지 표시 이름을 모아 그 안에서 TC ID({@code TC-000})를 찾아 함께 기록한다.
 * TC ID가 없는 테스트(화면 공통 보호 테스트 등)는 빈 tcId로 남기고, 기록 스크립트가 따로 모아 회차 메모에 적는다.</p>
 *
 * <p>{@code META-INF/services}에 등록해 두면 JUnit이 자동으로 불러온다. 출력 위치는 {@code -Dlingko.tcResults}로 바꾼다.</p>
 */
public class TcResultListener implements TestExecutionListener {

    private static final Pattern TC_ID = Pattern.compile("TC-\\d{3}");

    private final Map<String, Long> startedAt = new ConcurrentHashMap<>();
    private TestPlan testPlan;
    private Path output;

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        this.testPlan = testPlan;
        this.output = Path.of(System.getProperty("lingko.tcResults", "build/tc-results.jsonl")).toAbsolutePath();
        try {
            Files.createDirectories(output.getParent());
            // 이전 실행 결과가 섞이지 않도록 매 실행마다 비우고 시작한다
            Files.writeString(output, "", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void executionStarted(TestIdentifier id) {
        if (id.isTest()) {
            startedAt.put(id.getUniqueId(), System.nanoTime());
        }
    }

    @Override
    public void executionSkipped(TestIdentifier id, String reason) {
        if (id.isTest()) {
            write(id, "SKIPPED", 0, reason);
            return;
        }
        // 클래스 전체가 건너뛰어지면 자식 테스트에는 이벤트가 따로 오지 않으므로 자식도 건너뜀으로 남긴다
        testPlan.getDescendants(id).stream()
                .filter(TestIdentifier::isTest)
                .forEach(test -> write(test, "SKIPPED", 0, reason));
    }

    @Override
    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
        if (!id.isTest()) {
            return;
        }
        Long start = startedAt.remove(id.getUniqueId());
        long millis = start == null ? 0 : (System.nanoTime() - start) / 1_000_000;
        String message = result.getThrowable()
                .map(t -> t.getClass().getSimpleName() + ": " + t.getMessage())
                .orElse("");
        // SUCCESSFUL, FAILED, ABORTED(가정 불충족으로 중단) 중 하나
        write(id, result.getStatus().name(), millis, message);
    }

    private synchronized void write(TestIdentifier id, String status, long millis, String message) {
        List<String> path = displayPath(id);
        String tcId = path.stream()
                .map(TC_ID::matcher)
                .filter(Matcher::find)
                .map(Matcher::group)
                .findFirst()
                .orElse("");
        String line = "{\"tcId\":" + json(tcId)
                + ",\"path\":" + json(String.join(" > ", path))
                + ",\"status\":" + json(status)
                + ",\"durationMs\":" + millis
                + ",\"message\":" + json(message == null ? "" : message)
                + "}\n";
        try {
            Files.writeString(output, line, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 테스트 클래스부터 테스트 메서드까지의 표시 이름. 엔진 루트("JUnit Jupiter")는 뺀다. */
    private List<String> displayPath(TestIdentifier id) {
        List<String> names = new ArrayList<>();
        Optional<TestIdentifier> current = Optional.of(id);
        while (current.isPresent()) {
            TestIdentifier node = current.get();
            if (node.getParentId().isPresent()) {
                names.add(node.getDisplayName());
            }
            current = testPlan.getParent(node);
        }
        Collections.reverse(names);
        return names;
    }

    private static String json(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
