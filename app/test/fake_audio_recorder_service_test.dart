// E2E 빌드의 가짜 녹음기가 서버 WAV 검증(16-bit mono PCM, 48kHz 이하, 44B~10MiB)을 통과하는 파일을 만드는지 보장한다.
// 형식이 깨지면 E2E 스모크가 업로드·평가 단계에서 엉뚱한 이유로 실패하므로 header 값을 직접 확인한다.

import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:lingko_app/e2e/fake_audio_recorder_service.dart';

void main() {
  test('fakeWavBytes는 16kHz 16-bit mono PCM header와 길이에 맞는 data를 쓴다', () {
    final bytes = fakeWavBytes(const Duration(seconds: 1));
    final data = ByteData.sublistView(bytes);

    expect(String.fromCharCodes(bytes.sublist(0, 4)), 'RIFF');
    expect(String.fromCharCodes(bytes.sublist(8, 12)), 'WAVE');
    expect(data.getUint16(20, Endian.little), 1, reason: 'PCM');
    expect(data.getUint16(22, Endian.little), 1, reason: 'mono');
    expect(data.getUint32(24, Endian.little), 16000, reason: 'sample rate');
    expect(data.getUint16(34, Endian.little), 16, reason: 'bits per sample');
    expect(data.getUint32(40, Endian.little), 32000, reason: '1초 = 16000 sample × 2 byte');
    expect(bytes.length, 44 + 32000);
    expect(data.getUint32(4, Endian.little), bytes.length - 8, reason: 'RIFF chunk 크기');
  });

  test('길이는 0.1초~10초로 제한해 서버 크기 제한(10MiB) 안에 둔다', () {
    expect(fakeWavBytes(Duration.zero).length, 44 + 3200);
    expect(fakeWavBytes(const Duration(minutes: 5)).length, 44 + 320000);
  });
}
