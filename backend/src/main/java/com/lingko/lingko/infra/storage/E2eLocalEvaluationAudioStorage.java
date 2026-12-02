package com.lingko.lingko.infra.storage;

import com.lingko.lingko.core.config.EvaluationJobSettings;
import com.lingko.lingko.core.domain.evaluation.service.EvaluationAudioStorage;
import com.lingko.lingko.infra.pronunciation.E2eFakeEvaluationControl;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * E2E 전용 평가 음성 저장소. S3 대신 backend 프로세스의 로컬 디렉터리에 음성을 둔다.
 *
 * <p>로컬·CI E2E에는 S3 자격증명이 없어 업로드 티켓 발급부터 실패하므로, 평가 흐름 전체(업로드 → 작업 생성 → worker 평가
 * → 결과·기회 차감·기록)를 돌리려면 저장소를 바꿔야 한다. 업로드 URL은 presigned S3 URL과 같은 역할을 하는
 * {@code PUT /test-support/uploads?key=...}(인증 없음)를 가리키고, 앱은 운영과 똑같이 그 URL로 PUT한다.</p>
 *
 * <p>파일이 이 프로세스 디스크에만 있으므로 <b>평가 worker도 같은 프로세스에서 돌아야 한다</b>
 * ({@code evaluation.worker.enabled=true}). 메타데이터 검증 규칙(WAV, 44B~10MiB, 사용자 prefix)은 S3 구현과 같게 둔다.
 * {@code e2e} 프로필에서만 등록되고 {@link Primary}로 S3 구현 대신 주입된다.</p>
 */
@Slf4j
@Primary
@Profile("e2e")
@Component
public class E2eLocalEvaluationAudioStorage implements EvaluationAudioStorage {

    private static final String CONTENT_TYPE = "audio/wav";
    private static final long MIN_WAV_BYTES = 44;
    // 업로드 key는 이 저장소가 만든 형식만 받는다. 경로 조작(../)으로 디렉터리 밖에 쓰는 것을 막는다
    private static final Pattern OBJECT_KEY = Pattern.compile("^evaluation-audio/\\d+/[0-9a-f-]{36}\\.wav$");

    private final Path root;
    private final EvaluationJobSettings settings;
    private final Clock clock;
    private final E2eFakeEvaluationControl control;

    public E2eLocalEvaluationAudioStorage(
            @Value("${e2e.audio-dir:${java.io.tmpdir}/lingko-e2e-audio}") String audioDir,
            EvaluationJobSettings settings,
            Clock clock,
            E2eFakeEvaluationControl control
    ) {
        this.root = Path.of(audioDir).toAbsolutePath().normalize();
        this.settings = settings;
        this.clock = clock;
        this.control = control;
    }

    @Override
    public UploadTicket prepareUpload(Long userId, String fileName, String contentType, long contentLength) {
        validateUploadMetadata(fileName, contentType, contentLength);
        String objectKey = userPrefix(userId) + UUID.randomUUID() + ".wav";
        // 앱이 backend에 접속한 주소 그대로 업로드 URL을 만든다. 시뮬레이터·CI 모두 같은 backend 주소를 쓰기 때문이다
        String uploadUrl = currentBaseUrl()
                .path("/test-support/uploads")
                .queryParam("key", objectKey)
                .build()
                .toUriString();
        Instant expiresAt = clock.instant().plus(Duration.ofMinutes(settings.getUploadUrlExpireMinutes()));
        return new UploadTicket(objectKey, uploadUrl, expiresAt);
    }

    /**
     * 업로드 endpoint가 받은 음성을 저장한다. key 형식이 이 저장소가 발급한 것과 다르거나 크기·형식이 맞지 않으면 거부한다.
     * 운영 S3의 presigned PUT이 하는 일을 대신하므로 사용자 인증은 하지 않는다(key 자체가 발급받은 사람만 아는 값이다).
     */
    public void store(String objectKey, String contentType, byte[] body) {
        requireKnownKey(objectKey);
        if (!CONTENT_TYPE.equalsIgnoreCase(mediaTypeOnly(contentType))
                || body.length < MIN_WAV_BYTES
                || body.length > MAX_AUDIO_BYTES) {
            throw new IllegalArgumentException("Only WAV audio up to 10 MiB can be uploaded");
        }
        try {
            Path target = resolve(objectKey);
            Files.createDirectories(target.getParent());
            Files.write(target, body);
        } catch (IOException exception) {
            throw new UncheckedIOException("Failed to store e2e evaluation audio", exception);
        }
    }

    @Override
    public void validateUploaded(Long userId, String objectKey) {
        if (objectKey == null || !objectKey.startsWith(userPrefix(userId))) {
            throw new IllegalArgumentException("Uploaded audio does not belong to the authenticated user");
        }
        requireKnownKey(objectKey);
        Path file = resolve(objectKey);
        try {
            if (!Files.exists(file)) {
                throw new IllegalArgumentException("Uploaded audio is unavailable");
            }
            long size = Files.size(file);
            if (size < MIN_WAV_BYTES || size > MAX_AUDIO_BYTES) {
                throw new IllegalArgumentException("Uploaded audio metadata is invalid");
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to validate uploaded audio", exception);
        }
    }

    @Override
    public Path download(String objectKey) {
        // 제어에서 다운로드 대기를 켜면 평가를 시작하기 전 상태로 붙잡아 둔다. worker는 다운로드 직후 AI 동의를 다시
        // 확인하므로, 이 사이에 동의를 철회하는 TC가 "평가 전 철회 → 중단·기회 복구" 경로를 운영 코드 그대로 탄다
        control.awaitDownloadRelease();
        // worker는 평가 뒤 받은 파일을 deleteLocal로 지우므로, 원본이 아니라 임시 복사본을 넘긴다
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("lingko-e2e-evaluation-", ".wav");
            Files.copy(resolve(objectKey), tempFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return tempFile;
        } catch (IOException | RuntimeException exception) {
            deleteLocal(tempFile);
            throw new IllegalStateException("Failed to download evaluation audio", exception);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            Files.deleteIfExists(resolve(objectKey));
        } catch (IOException | RuntimeException exception) {
            // 운영 구현처럼 평가 종료 후 정리 실패가 결과를 무효화하지 않게 기록만 남긴다
            log.warn("Failed to delete e2e evaluation audio", exception);
        }
    }

    @Override
    public int deleteAllForUser(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("userId must be positive");
        }
        Path userDir = root.resolve(userPrefix(userId)).normalize();
        if (!Files.exists(userDir)) {
            return 0;
        }
        try (Stream<Path> files = Files.walk(userDir)) {
            int deleted = 0;
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                if (Files.isRegularFile(path)) {
                    deleted++;
                }
                Files.deleteIfExists(path);
            }
            return deleted;
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to delete account audio", exception);
        }
    }

    @Override
    public void deleteLocal(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            log.warn("Failed to delete local evaluation audio: path={}", path, exception);
        }
    }

    private void validateUploadMetadata(String fileName, String contentType, long contentLength) {
        if (fileName == null
                || !fileName.toLowerCase(Locale.ROOT).endsWith(".wav")
                || !CONTENT_TYPE.equalsIgnoreCase(contentType)
                || contentLength < MIN_WAV_BYTES
                || contentLength > MAX_AUDIO_BYTES) {
            throw new IllegalArgumentException("Only WAV audio up to 10 MiB can be uploaded");
        }
    }

    /**
     * "audio/wav; charset=UTF-8"처럼 매개변수가 붙은 Content-Type에서 미디어 타입만 꺼낸다. 없으면 빈 문자열이다.
     * HTTP 클라이언트에 따라 매개변수를 덧붙이는데, S3 presigned PUT도 미디어 타입만 맞으면 받으므로 같게 맞춘다.
     */
    private static String mediaTypeOnly(String contentType) {
        if (contentType == null) {
            return "";
        }
        int semicolon = contentType.indexOf(';');
        return (semicolon < 0 ? contentType : contentType.substring(0, semicolon)).trim();
    }

    private void requireKnownKey(String objectKey) {
        if (objectKey == null || !OBJECT_KEY.matcher(objectKey).matches()) {
            throw new IllegalArgumentException("Unknown upload key");
        }
    }

    private Path resolve(String objectKey) {
        Path path = root.resolve(objectKey).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("Unknown upload key");
        }
        return path;
    }

    private static UriComponentsBuilder currentBaseUrl() {
        return ServletUriComponentsBuilder.fromCurrentContextPath();
    }

    private static String userPrefix(Long userId) {
        return "evaluation-audio/" + userId + "/";
    }
}
