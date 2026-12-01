// 파일 의도: E2E 빌드 전용 녹음기. 마이크 대신 코드로 만든 WAV를 녹음 결과로 돌려준다.
// 주의: lib/main_e2e.dart에서만 import한다. 운영 진입점(lib/main.dart)에 섞이면 실제 녹음이 사라진다.

import 'dart:async';
import 'dart:io';
import 'dart:typed_data';

import 'package:path_provider/path_provider.dart';

import '../services/audio_recorder_service.dart';

/// E2E 빌드용 녹음기.
///
/// CI의 macOS VM에는 마이크 입력 장치가 없어 실제 녹음이 실패할 수 있고, 녹음 내용이 매번 달라 결과가 흔들린다.
/// 그래서 녹음을 멈추면 [fakeWavBytes]로 만든 무음 WAV(16kHz·16-bit·mono)를 녹음 파일로 돌려준다. 이 파일은 운영과
/// 똑같이 업로드되고 서버의 WAV header 검증을 거친다(평가 점수는 e2e 프로필의 고정 점수 평가기가 준다).
///
/// 권한 확인만은 실제 녹음기([permissionSource])에 맡긴다. 마이크 권한 거부 TC가 실제 OS 권한 상태를 보기 때문이다.
class FakeAudioRecorderService implements AudioRecorderService {
  FakeAudioRecorderService({required this.permissionSource});

  /// 마이크 권한 판정을 맡기는 실제 녹음기. 녹음에는 쓰지 않는다.
  final AudioRecorderService permissionSource;

  String? _path;
  DateTime? _startedAt;
  final _levels = StreamController<double>.broadcast();
  Timer? _levelTimer;

  @override
  Future<bool> hasPermission() => permissionSource.hasPermission();

  @override
  Future<String> start() async {
    final directory = await getTemporaryDirectory();
    final path =
        '${directory.path}${Platform.pathSeparator}lingko-e2e-${DateTime.now().millisecondsSinceEpoch}.wav';
    _path = path;
    _startedAt = DateTime.now();
    // 화면의 파형이 "입력이 들어온다"로 보이도록 일정한 가짜 레벨을 흘린다
    _levelTimer = Timer.periodic(
      const Duration(milliseconds: 100),
      (_) => _levels.add(0.4),
    );
    return path;
  }

  @override
  Stream<double> amplitudeStream() => _levels.stream;

  /// 녹음한 시간만큼(최소 0.1초)의 무음 WAV를 써서 그 경로를 돌려준다. 시작하지 않았으면 null이다.
  @override
  Future<String?> stop() async {
    _levelTimer?.cancel();
    final path = _path;
    final startedAt = _startedAt;
    _path = null;
    _startedAt = null;
    if (path == null || startedAt == null) {
      return null;
    }
    final elapsed = DateTime.now().difference(startedAt);
    await File(path).writeAsBytes(fakeWavBytes(elapsed), flush: true);
    return path;
  }

  @override
  Future<void> cancel() async {
    _levelTimer?.cancel();
    _path = null;
    _startedAt = null;
  }

  @override
  Future<void> delete(String path) async {
    final file = File(path);
    if (await file.exists()) {
      await file.delete();
    }
  }

  @override
  Future<void> dispose() async {
    _levelTimer?.cancel();
    await _levels.close();
    await permissionSource.dispose();
  }
}

/// [duration] 길이(최소 0.1초, 최대 10초)의 무음 PCM WAV 바이트. 실제 녹음기 설정(16kHz·16-bit·mono)과 같은 형식이다.
Uint8List fakeWavBytes(Duration duration) {
  const sampleRate = 16000;
  final millis = duration.inMilliseconds.clamp(100, 10000);
  final dataBytes = sampleRate * millis ~/ 1000 * 2;
  final bytes = ByteData(44 + dataBytes);
  void ascii(int offset, String text) {
    for (var i = 0; i < text.length; i++) {
      bytes.setUint8(offset + i, text.codeUnitAt(i));
    }
  }

  ascii(0, 'RIFF');
  bytes.setUint32(4, 36 + dataBytes, Endian.little);
  ascii(8, 'WAVE');
  ascii(12, 'fmt ');
  bytes.setUint32(16, 16, Endian.little); // fmt chunk 크기
  bytes.setUint16(20, 1, Endian.little); // PCM
  bytes.setUint16(22, 1, Endian.little); // mono
  bytes.setUint32(24, sampleRate, Endian.little);
  bytes.setUint32(28, sampleRate * 2, Endian.little); // byte rate
  bytes.setUint16(32, 2, Endian.little); // block align
  bytes.setUint16(34, 16, Endian.little); // bits per sample
  ascii(36, 'data');
  bytes.setUint32(40, dataBytes, Endian.little);
  return bytes.buffer.asUint8List();
}
