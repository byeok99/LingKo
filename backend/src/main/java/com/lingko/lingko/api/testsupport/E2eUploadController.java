package com.lingko.lingko.api.testsupport;

import com.lingko.lingko.infra.storage.E2eLocalEvaluationAudioStorage;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * E2E 전용 음성 업로드 endpoint. 운영의 S3 presigned PUT URL 자리를 대신한다.
 *
 * <p>{@link E2eLocalEvaluationAudioStorage}가 업로드 티켓의 {@code uploadUrl}로 이 경로를 내려주고, 앱은 운영과 똑같이
 * 인증 헤더 없이 WAV를 PUT한다. 그래서 이 경로도 인증하지 않는다. key는 저장소가 발급한 형식만 받는다.
 * 다른 test-support 경로처럼 {@code e2e} 프로필에서만 등록되고, 프로필이 없으면 404다. 운영 의존성을 줄이려고 test-support
 * 경계에서만 infra 구현을 직접 쓴다.</p>
 */
@Profile("e2e")
@RestController
@RequiredArgsConstructor
class E2eUploadController {

    private final E2eLocalEvaluationAudioStorage storage;

    /** 음성을 저장하고 S3 PUT처럼 200 빈 본문으로 응답한다. key·형식·크기가 맞지 않으면 400이다. */
    @PutMapping("/test-support/uploads")
    public ResponseEntity<Void> upload(
            @RequestParam String key,
            @RequestHeader(value = "Content-Type", required = false) String contentType,
            @RequestBody byte[] body
    ) {
        storage.store(key, contentType, body);
        return ResponseEntity.ok().build();
    }
}
