// 파일 의도: AdMob 보상형 광고의 설정, 개인정보 동의, load/show callback을 앱 계약으로 정규화한다.
// 선택 이유: 화면과 quota 로직이 플랫폼 SDK 객체와 callback 수명주기에 직접 의존하지 않게 한다.

import 'dart:async';
import 'dart:io';

import 'package:google_mobile_ads/google_mobile_ads.dart';

import 'mobile_ads_privacy_service.dart';

/// Mobile Ads가 지원하는 앱 플랫폼만 명시적으로 구분한다.
enum RewardedAdPlatform { android, ios, unsupported }

/// 광고가 닫혔을 때 실제 reward callback이 있었는지를 나타낸다.
enum RewardedAdResult { earned, dismissed }

// Ad Unit ID는 광고 요청에 포함되는 공개 식별자다. Xcode가 `.env.local`을 읽지 않아
// 운영 iOS 빌드의 충전 버튼이 비활성화되지 않도록 앱 기본값으로 보존한다.
const _productionIosRewardedAdUnitId = 'ca-app-pub-5081228614816629/3927267131';

/// 광고 단위 ID가 설정되지 않은 빌드에서 SDK를 호출하려 할 때 발생한다.
class RewardedAdNotConfigured implements Exception {
  const RewardedAdNotConfigured();

  @override
  String toString() => 'Rewarded ad unit ID is not configured';
}

/// 플랫폼별 Rewarded Ad Unit ID를 빌드 설정에서 읽는다.
///
/// Ad Unit ID는 Secret이 아니며 환경 override로 운영 기본값을 test ID와 교체할 수 있다.
class RewardedAdConfiguration {
  const RewardedAdConfiguration({
    required this.androidAdUnitId,
    required this.iosAdUnitId,
  });

  const RewardedAdConfiguration.fromEnvironment()
    : androidAdUnitId = const String.fromEnvironment(
        'ADMOB_ANDROID_REWARDED_AD_UNIT_ID',
      ),
      iosAdUnitId = const String.fromEnvironment(
        'ADMOB_IOS_REWARDED_AD_UNIT_ID',
        defaultValue: _productionIosRewardedAdUnitId,
      );

  final String androidAdUnitId;
  final String iosAdUnitId;

  String? adUnitIdFor(RewardedAdPlatform platform) {
    final raw = switch (platform) {
      RewardedAdPlatform.android => androidAdUnitId,
      RewardedAdPlatform.ios => iosAdUnitId,
      RewardedAdPlatform.unsupported => '',
    };
    final trimmed = raw.trim();
    return trimmed.isEmpty ? null : trimmed;
  }

  bool isConfiguredFor(RewardedAdPlatform platform) {
    return adUnitIdFor(platform) != null;
  }
}

/// Home의 광고 진입점이 의존하는 최소 계약이다.
abstract interface class PracticeRewardAdService {
  bool get isConfigured;

  /// 다음 [show]가 기다리지 않도록 광고 한 편을 미리 불러 둔다. 이미 불러 뒀거나 불러오는 중이면 아무것도 하지 않는다.
  /// 실패는 삼키고(다음 [show]가 그 자리에서 다시 불러온다) 화면 흐름을 막지 않는다.
  Future<void> preload();

  Future<RewardedAdResult> show({required String customData});
}

/// SDK 초기화와 광고 load를 테스트 가능한 경계로 감싼다.
abstract interface class RewardedAdGateway {
  /// testDeviceId가 있을 때만 해당 기기의 운영 Ad Unit 요청을 test mode로 보낸다.
  Future<void> initialize({String? testDeviceId});

  /// 광고 한 편을 불러온다. 서버 검증용 customData는 불러온 뒤 [RewardedAdPresentation.setCustomData]로 넣는다.
  /// 보상 세션은 사용자가 버튼을 누른 뒤에야 만들어지므로, 미리 불러온 광고에 나중에 붙일 수 있어야 한다.
  Future<RewardedAdPresentation> load({required String adUnitId});
}

/// 한 번만 표시할 수 있는 RewardedAd의 수명주기다.
abstract interface class RewardedAdPresentation {
  /// Google SSV callback이 인증 사용자 보상 세션을 찾도록 show 전에 반드시 설정한다.
  Future<void> setCustomData(String customData);

  Future<RewardedAdResult> show();

  void dispose();
}

/// 설정된 플랫폼 ID로 광고 한 편을 load하고 reward 여부를 반환한다.
class GooglePracticeRewardAdService implements PracticeRewardAdService {
  GooglePracticeRewardAdService({
    this.configuration = const RewardedAdConfiguration.fromEnvironment(),
    RewardedAdPlatform? platform,
    RewardedAdGateway? gateway,
    this.testDeviceId = const String.fromEnvironment('ADMOB_TEST_DEVICE_ID'),
    DateTime Function()? now,
  }) : platform = platform ?? _currentPlatform(),
       gateway = gateway ?? GoogleMobileAdsRewardedAdGateway(),
       _now = now ?? DateTime.now;

  // AdMob 보상형 광고는 불러온 뒤 1시간이 지나면 보여 줄 수 없다. 경계에서 실패하지 않게 여유를 두고 새로 불러온다
  static const _preloadedAdLifetime = Duration(minutes: 50);

  final RewardedAdConfiguration configuration;
  final RewardedAdPlatform platform;
  final RewardedAdGateway gateway;
  // Google SDK가 출력한 test device ID는 보상 세션과 무관한 공개 요청 설정이다.
  // 소스에 기기 식별자를 남기지 않고 로컬 빌드에서만 dart-define으로 주입한다.
  final String testDeviceId;
  final DateTime Function() _now;
  Future<void>? _initialization;

  /// 미리 불러 둔 광고(불러오는 중 포함). null이면 미리 불러 둔 것이 없다. 실패한 load는 null로 되돌린다.
  Future<_LoadedRewardedAd>? _preloaded;

  @override
  bool get isConfigured => configuration.isConfiguredFor(platform);

  @override
  Future<void> preload() async {
    final adUnitId = configuration.adUnitIdFor(platform);
    if (adUnitId == null || _preloaded != null) {
      return;
    }
    final pending = _load(adUnitId);
    _preloaded = pending;
    try {
      await pending;
    } catch (_) {
      // 미리 불러오기 실패는 사용자에게 알리지 않는다. 다음 show가 그 자리에서 다시 불러와 원래 오류를 드러낸다
      if (identical(_preloaded, pending)) {
        _preloaded = null;
      }
    }
  }

  /// 미리 불러 둔 광고가 있으면 그것을, 없거나 만료가 가까우면 새로 불러 보여 준다. 끝나면 다음 광고를 미리 불러 둔다.
  @override
  Future<RewardedAdResult> show({required String customData}) async {
    final adUnitId = configuration.adUnitIdFor(platform);
    if (adUnitId == null) {
      throw const RewardedAdNotConfigured();
    }

    final pending = _preloaded;
    _preloaded = null;
    var loaded = await _takePreloaded(pending) ?? await _load(adUnitId);
    if (_now().difference(loaded.loadedAt) >= _preloadedAdLifetime) {
      loaded.presentation.dispose();
      loaded = await _load(adUnitId);
    }
    final presentation = loaded.presentation;
    try {
      await presentation.setCustomData(customData);
      return await presentation.show();
    } finally {
      presentation.dispose();
      // 광고 한 편은 한 번만 보여 줄 수 있으므로 다음 탭을 위해 바로 다음 광고를 불러 둔다
      unawaited(preload());
    }
  }

  /// 미리 불러오기가 실패했으면 null을 돌려 show가 새로 불러오게 한다.
  Future<_LoadedRewardedAd?> _takePreloaded(
    Future<_LoadedRewardedAd>? pending,
  ) async {
    if (pending == null) {
      return null;
    }
    try {
      return await pending;
    } catch (_) {
      return null;
    }
  }

  Future<_LoadedRewardedAd> _load(String adUnitId) async {
    await _ensureInitialized();
    final presentation = await gateway.load(adUnitId: adUnitId);
    return _LoadedRewardedAd(presentation, _now());
  }

  Future<void> _ensureInitialized() async {
    // 성공한 초기화는 process 동안 공유하되, 네트워크·UMP의 일시 오류는 다음 요청에서
    // 다시 시도할 수 있도록 실패한 Future만 cache에서 제거한다.
    final normalizedTestDeviceId = testDeviceId.trim();
    final initialization =
        _initialization ??= gateway.initialize(
          testDeviceId:
              normalizedTestDeviceId.isEmpty ? null : normalizedTestDeviceId,
        );
    try {
      await initialization;
    } catch (_) {
      if (identical(_initialization, initialization)) {
        _initialization = null;
      }
      rethrow;
    }
  }

  static RewardedAdPlatform _currentPlatform() {
    if (Platform.isAndroid) {
      return RewardedAdPlatform.android;
    }
    if (Platform.isIOS) {
      return RewardedAdPlatform.ios;
    }
    return RewardedAdPlatform.unsupported;
  }
}

/// 불러온 광고와 불러온 시각. 시각으로 만료(1시간)가 가까운지 판단한다.
class _LoadedRewardedAd {
  const _LoadedRewardedAd(this.presentation, this.loadedAt);

  final RewardedAdPresentation presentation;
  final DateTime loadedAt;
}

/// UMP 개인정보 선택을 갱신한 뒤 Google Mobile Ads SDK를 초기화한다.
class GoogleMobileAdsRewardedAdGateway implements RewardedAdGateway {
  GoogleMobileAdsRewardedAdGateway({AdvertisingPrivacyService? privacyService})
    : _privacyService = privacyService;

  AdvertisingPrivacyService? _privacyService;

  @override
  Future<void> initialize({String? testDeviceId}) async {
    // 배너와 같은 UMP 상태·SDK instance를 공유한다. 별도 생성 경로에서도 test device
    // 설정을 잃지 않도록 주입값이 없을 때만 전용 privacy service를 지연 생성한다.
    final privacy =
        _privacyService ??= GoogleMobileAdsPrivacyService(
          testDeviceId: testDeviceId ?? '',
        );
    await privacy.initialize();
  }

  @override
  Future<RewardedAdPresentation> load({required String adUnitId}) {
    final loaded = Completer<RewardedAdPresentation>();
    RewardedAd.load(
      adUnitId: adUnitId,
      request: const AdRequest(),
      rewardedAdLoadCallback: RewardedAdLoadCallback(
        onAdLoaded: (ad) {
          loaded.complete(_GoogleRewardedAdPresentation(ad));
        },
        onAdFailedToLoad:
            (error) => loaded.completeError(
              StateError('Unable to load rewarded ad: ${error.code}'),
            ),
      ),
    );
    return loaded.future;
  }
}

class _GoogleRewardedAdPresentation implements RewardedAdPresentation {
  _GoogleRewardedAdPresentation(this.ad);

  final RewardedAd ad;
  bool _didShow = false;

  @override
  Future<void> setCustomData(String customData) {
    // 미리 불러온 광고에도 show 직전에 보상 세션 token을 붙여 Google SSV callback이 사용자 세션을 찾게 한다
    return ad.setServerSideOptions(
      ServerSideVerificationOptions(customData: customData),
    );
  }

  @override
  Future<RewardedAdResult> show() {
    if (_didShow) {
      throw StateError('Rewarded ad can only be shown once');
    }
    _didShow = true;

    final result = Completer<RewardedAdResult>();
    var earned = false;
    ad.fullScreenContentCallback = FullScreenContentCallback(
      onAdDismissedFullScreenContent: (_) {
        if (!result.isCompleted) {
          result.complete(
            earned ? RewardedAdResult.earned : RewardedAdResult.dismissed,
          );
        }
      },
      onAdFailedToShowFullScreenContent: (_, error) {
        if (!result.isCompleted) {
          result.completeError(
            StateError('Unable to show rewarded ad: ${error.code}'),
          );
        }
      },
    );
    ad.show(onUserEarnedReward: (_, _) => earned = true);
    return result.future;
  }

  @override
  void dispose() => ad.dispose();
}
