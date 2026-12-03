import 'dart:async';
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:kakao_flutter_sdk_user/kakao_flutter_sdk_user.dart';
import 'package:howmuch/app/app_routes.dart';
import 'package:howmuch/app/startup_location.dart';
import 'package:howmuch/core/network/api_client.dart';
import 'package:howmuch/core/theme/app_colors.dart';
import 'package:howmuch/features/auth/presentation/state/auth_state.dart';
import 'package:howmuch/features/mypage/presentation/state/mypage_state.dart';
import 'package:howmuch/features/mypage/presentation/state/user_profile_api_service.dart';
import 'package:howmuch/features/system/presentation/screens/service_preparation_screen.dart';
import 'package:howmuch/shared/widgets/figma_mobile_canvas.dart';

typedef StartupProfileLoader = Future<Map<String, dynamic>?> Function();

final startupProfileLoaderProvider = Provider<StartupProfileLoader>((ref) {
  return () => UserProfileApiService().fetchProfile(strict: true);
});

class SplashScreen extends ConsumerStatefulWidget {
  const SplashScreen({super.key});

  @override
  ConsumerState<SplashScreen> createState() => _SplashScreenState();
}

class _SplashScreenState extends ConsumerState<SplashScreen>
    with SingleTickerProviderStateMixin {
  late final AnimationController _ctrl;
  late final Animation<double> _fade;
  late final Animation<double> _scale;
  Timer? _preparingTimer;
  bool _startupInFlight = false;
  _StartupView _startupView = _StartupView.brand;

  @override
  void initState() {
    super.initState();
    _ctrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1200),
    );
    _fade = Tween<double>(
      begin: 0.0,
      end: 1.0,
    ).animate(CurvedAnimation(parent: _ctrl, curve: Curves.easeIn));
    _scale = Tween<double>(
      begin: 0.8,
      end: 1.0,
    ).animate(CurvedAnimation(parent: _ctrl, curve: Curves.easeOutBack));

    _ctrl.forward();
    unawaited(_routeAfterSplash());
  }

  Future<void> _routeAfterSplash() async {
    if (!mounted || _startupInFlight) return;
    _startupInFlight = true;

    final prefs = await SharedPreferences.getInstance();
    await ApiClient.restoreSession(preferences: prefs);
    final onboardingDone = prefs.getBool('onboarding_completed') ?? false;
    if (!mounted) {
      _startupInFlight = false;
      return;
    }

    if (!onboardingDone) {
      _startupInFlight = false;
      context.go(AppRoutes.onboardingNearby);
      return;
    }

    if (!ApiClient.isAuthenticated) {
      _markLoggedOut();
      _startupInFlight = false;
      // Guests use the app without an account; a feature that needs one asks
      // for login when it is used.
      context.go(
        guestStartupLocation(ref.read(startupLocationProvider).take()),
      );
      return;
    }

    _preparingTimer?.cancel();
    _preparingTimer = Timer(const Duration(milliseconds: 200), () {
      if (!mounted || !_startupInFlight) return;
      setState(() => _startupView = _StartupView.preparing);
    });

    try {
      // 별도 health probe나 느린 외부 SDK(최대 2초 타임아웃)를 기다리지 않고,
      // 프로필 응답이 오는 즉시 캐시된 카카오 식별 정보로 화면을 전환한다.
      final cachedImageUrl =
          prefs.getString(kakaoProfileImagePreferenceKey)?.trim() ?? '';
      final cachedEmail =
          usableAccountEmail(prefs.getString(kakaoEmailPreferenceKey)) ?? '';
      final profile = await ref.read(startupProfileLoaderProvider)();
      if (!mounted) return;

      if (profile == null) {
        // 저장된 세션에 대응하는 프로필이 없다고 해서 앱 시작 시 곧바로
        // 신규 가입으로 간주하면, 계정 전환·과거 세션 불일치 상황에서 기존
        // 회원에게 빈 가입 화면이 노출되고 중복 프로필을 만들 수 있다.
        // 신규 가입 분기는 사용자가 카카오 로그인을 방금 완료한 경우에만
        // KakaoLoginService에서 처리하고, 자동 로그인은 다시 인증하게 한다.
        await ApiClient.setSessionToken(null);
        if (!mounted) return;
        _markLoggedOut();
        context.go(AppRoutes.login);
        return;
      }

      _applyAuthenticatedProfile(
        profile,
        profileImageUrl: cachedImageUrl.isNotEmpty
            ? cachedImageUrl
            : (profile['profileImageUrl']?.toString().trim() ?? ''),
        kakaoEmail: cachedEmail,
      );
      unawaited(_syncKakaoIdentityInBackground(prefs, profile));
      // A reloaded or typed address reopens that screen instead of home.
      context.go(ref.read(startupLocationProvider).take());
    } on UserProfileAuthException {
      await ApiClient.setSessionToken(null);
      if (!mounted) return;
      _markLoggedOut();
      context.go(AppRoutes.login);
    } catch (e) {
      debugPrint('자동 로그인 프로필 확인 실패: $e');
      if (!mounted) return;
      setState(() => _startupView = _StartupView.delayed);
    } finally {
      _preparingTimer?.cancel();
      _preparingTimer = null;
      _startupInFlight = false;
    }
  }

  void _retryConnection() {
    setState(() => _startupView = _StartupView.preparing);
    _routeAfterSplash();
  }

  Future<void> _syncKakaoIdentityInBackground(
    SharedPreferences prefs,
    Map<String, dynamic> profile,
  ) async {
    final expectedSession = ApiClient.sessionToken;
    if (expectedSession == null || expectedSession.isEmpty) return;
    final kakaoIdentity = await _loadKakaoIdentity(prefs);
    if (ApiClient.sessionToken != expectedSession) return;
    final profileImageUrl = kakaoIdentity.profileImageUrl;
    final kakaoEmail = kakaoIdentity.email;
    if (profileImageUrl.isEmpty && kakaoEmail.isEmpty) return;
    if (mounted) {
      _applyAuthenticatedProfile(
        profile,
        profileImageUrl: profileImageUrl,
        kakaoEmail: kakaoEmail,
      );
    }
    if (ApiClient.sessionToken != expectedSession) return;
    if (profileImageUrl.isNotEmpty &&
        profile['profileImageUrl']?.toString() != profileImageUrl) {
      final rawCategories = profile['favoriteCategories'];
      final categories = rawCategories is List
          ? rawCategories.map((category) => category.toString()).toList()
          : <String>[];
      try {
        await UserProfileApiService().saveProfile(
          nickname: profile['nickname']?.toString() ?? '',
          email: usableAccountEmail(profile['email']) ?? kakaoEmail,
          region: profile['region']?.toString() ?? '',
          favoriteCategories: categories,
          profileImageUrl: profileImageUrl,
          nicknamePublic: profile['nicknamePublic'] as bool?,
          activityPublic: profile['activityPublic'] as bool?,
        );
      } catch (e) {
        debugPrint('백그라운드 프로필 이미지 동기화 실패: $e');
      }
    }
  }

  Future<({String profileImageUrl, String email})> _loadKakaoIdentity(
    SharedPreferences prefs,
  ) async {
    final cachedImageUrl =
        prefs.getString(kakaoProfileImagePreferenceKey)?.trim() ?? '';
    final cachedEmail =
        usableAccountEmail(prefs.getString(kakaoEmailPreferenceKey)) ?? '';
    try {
      final user = await UserApi.instance.me().timeout(
        const Duration(seconds: 2),
      );
      final kakaoProfile = user.kakaoAccount?.profile;
      final currentImageUrl =
          (kakaoProfile?.profileImageUrl ?? kakaoProfile?.thumbnailImageUrl)
              ?.toString()
              .trim() ??
          '';
      final currentEmail =
          usableAccountEmail(user.kakaoAccount?.email) ?? cachedEmail;
      if (currentImageUrl.isNotEmpty) {
        await prefs.setString(kakaoProfileImagePreferenceKey, currentImageUrl);
      }
      if (currentEmail.isNotEmpty) {
        await prefs.setString(kakaoEmailPreferenceKey, currentEmail);
      }
      return (
        profileImageUrl: currentImageUrl.isNotEmpty
            ? currentImageUrl
            : cachedImageUrl,
        email: currentEmail,
      );
    } catch (e) {
      debugPrint('카카오 프로필 정보 갱신 실패: $e');
    }
    return (profileImageUrl: cachedImageUrl, email: cachedEmail);
  }

  void _applyAuthenticatedProfile(
    Map<String, dynamic> profile, {
    required String profileImageUrl,
    required String kakaoEmail,
  }) {
    final rawCategories = profile['favoriteCategories'];
    final categories = rawCategories is List
        ? rawCategories.map((category) => category.toString()).toList()
        : <String>[];
    final email = usableAccountEmail(profile['email']) ?? kakaoEmail;
    final firebaseUid = profile['firebaseUid']?.toString() ?? '';
    final nicknamePublic = profile['nicknamePublic'];
    final activityPublic = profile['activityPublic'];

    ref
        .read(authStateProvider.notifier)
        .update(
          (state) => state.copyWith(
            isLoggedIn: true,
            provider: '카카오',
            email: email,
            firebaseUid: firebaseUid,
            sessionToken: ApiClient.sessionToken ?? '',
            profileImageUrl: profileImageUrl,
          ),
        );
    ref
        .read(userProfileProvider.notifier)
        .update(
          (state) => state.copyWith(
            nickname: profile['nickname']?.toString(),
            email: email.isNotEmpty ? email : state.email,
            region: profile['region']?.toString(),
            favoriteCategories: categories,
            // The profile screen shows these stored visibility choices.
            nicknamePublic: nicknamePublic is bool ? nicknamePublic : null,
            activityPublic: activityPublic is bool ? activityPublic : null,
            profileImageUrl: profileImageUrl,
          ),
        );
  }

  void _markLoggedOut() {
    ref.read(authStateProvider.notifier).state = const AuthState(
      isLoggedIn: false,
      provider: '',
      email: '',
    );
  }

  @override
  void dispose() {
    _preparingTimer?.cancel();
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    if (_startupView == _StartupView.preparing) {
      return const ServicePreparationScreen.preparing();
    }
    if (_startupView == _StartupView.delayed) {
      return ServicePreparationScreen.delayed(onRetry: _retryConnection);
    }
    return FigmaMobileCanvas(
      backgroundColor: AppColors.white,
      child: Center(
        child: AnimatedBuilder(
          animation: _ctrl,
          builder: (context, child) {
            return Opacity(
              opacity: _fade.value,
              child: Transform.scale(
                scale: _scale.value,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Container(
                      width: 140,
                      height: 140,
                      decoration: BoxDecoration(
                        color: AppColors.white,
                        borderRadius: BorderRadius.circular(36),
                        boxShadow: const [
                          BoxShadow(
                            color: Color(0x1A000000),
                            blurRadius: 30,
                            offset: Offset(0, 15),
                          ),
                        ],
                        image: const DecorationImage(
                          image: AssetImage('assets/images/app_logo_ui.png'),
                          fit: BoxFit.cover,
                        ),
                      ),
                    ),
                    const SizedBox(height: 24),
                    const Text(
                      '얼마고?',
                      style: TextStyle(
                        fontFamily: 'Noto Sans KR',
                        fontFamilyFallback: [
                          'Apple SD Gothic Neo',
                          'Noto Sans KR',
                        ],
                        fontSize: 32,
                        fontWeight: FontWeight.w900,
                        color: AppColors.primary, // 브랜드 블루
                        letterSpacing: -1,
                      ),
                    ),
                    const SizedBox(height: 8),
                    const Text(
                      '동네 가성비 매장 지도',
                      style: TextStyle(
                        fontFamily: 'Noto Sans KR',
                        fontFamilyFallback: [
                          'Apple SD Gothic Neo',
                          'Noto Sans KR',
                        ],
                        fontSize: 15,
                        fontWeight: FontWeight.w600,
                        color: AppColors.muted, // 슬레이트 색상
                        letterSpacing: -0.5,
                      ),
                    ),
                  ],
                ),
              ),
            );
          },
        ),
      ),
    );
  }
}

enum _StartupView { brand, preparing, delayed }
