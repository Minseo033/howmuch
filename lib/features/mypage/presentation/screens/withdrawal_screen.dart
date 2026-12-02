import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:howmuch/shared/widgets/howmuch_snack_bar.dart';
import 'package:howmuch/shared/widgets/howmuch_dialog.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';
import 'package:howmuch/app/app_routes.dart';
import 'package:howmuch/core/network/api_client.dart';
import 'package:howmuch/features/auth/presentation/state/kakao_login_service.dart';
import 'package:howmuch/shared/widgets/figma_mobile_canvas.dart';
import 'package:howmuch/shared/widgets/howmuch_top_bar.dart';
import 'package:howmuch/core/theme/app_colors.dart';
import 'package:http/http.dart' as http;

/// The server acknowledges a durable job; deletion continues independently.
const withdrawalRequestTimeout = Duration(seconds: 60);

enum _WithdrawalStatus { completed, pending, notStarted, unknown }

class WithdrawalScreen extends ConsumerStatefulWidget {
  const WithdrawalScreen({super.key});

  static const red = AppColors.error;
  // Red used for text or behind white text must meet AA.
  static const redText = AppColors.errorText;
  static const ink = AppColors.ink;
  static const black = AppColors.black;
  static const muted = AppColors.muted;
  static const surface = AppColors.surface;
  static const border = AppColors.border;
  static const fontFamily = 'Noto Sans KR';
  static const fontFallback = [
    'Noto Sans KR',
    'Apple SD Gothic Neo',
    'AppleGothic',
    'Arial Unicode MS',
    'Malgun Gothic',
    'sans-serif',
  ];

  @override
  ConsumerState<WithdrawalScreen> createState() => _WithdrawalScreenState();
}

class _WithdrawalScreenState extends ConsumerState<WithdrawalScreen> {
  final _reasons = const [
    '원하는 매장 정보가 부족해요',
    '가격 정보가 정확하지 않아요',
    '자주 사용하지 않아요',
    '유사한 다른 서비스를 이용해요',
    '기타',
  ];
  // No preselected answer: the choice is optional and only the user's own.
  int? _selectedReason;
  bool _confirmed = false;
  bool _asking = false;
  bool _isWithdrawing = false;
  String? _withdrawalRequestId;

  String _newRequestId() {
    final random = Random.secure();
    final bytes = List.generate(16, (_) => random.nextInt(256));
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    final hex = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
    return '${hex.substring(0, 8)}-${hex.substring(8, 12)}-'
        '${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}';
  }

  void _leave() {
    if (_asking || _isWithdrawing) return;
    if (context.canPop()) {
      context.pop();
    } else {
      context.go(AppRoutes.accountManagement);
    }
  }

  @override
  Widget build(BuildContext context) {
    final safePadding = FigmaMobileCanvas.designSafePaddingOf(context);
    final topOffset = safePadding.top;
    final bottomOffset = safePadding.bottom;
    final footerHeight = _StickyActions.heightFor(bottomOffset);
    final contentHeight = 876 + topOffset + footerHeight + 24;

    return PopScope(
      canPop: Navigator.of(context).canPop() && !_asking && !_isWithdrawing,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && !_asking && !_isWithdrawing) {
          _leave();
        }
      },
      child: FigmaMobileCanvas(
        backgroundColor: WithdrawalScreen.surface,
        child: Stack(
          children: [
            Positioned.fill(
              child: SingleChildScrollView(
                physics: const AlwaysScrollableScrollPhysics(
                  parent: BouncingScrollPhysics(),
                ),
                child: SizedBox(
                  width: double.infinity,
                  height: contentHeight,
                  child: Stack(
                    children: [
                      Positioned(
                        left: 20,
                        top: 64.8720703125 + topOffset,
                        right: 20,
                        height: 92.94033813476562,
                        child: const _WarningCard(),
                      ),
                      Positioned(
                        left: 23.991455078125,
                        top: 173.806640625 + topOffset,
                        child: const _SectionLabel('탈퇴 시 삭제되는 데이터'),
                      ),
                      Positioned(
                        left: 20,
                        top: 198.29541015625 + topOffset,
                        right: 20,
                        height: 223.1818084716797,
                        child: const _DeletedDataCard(
                          key: ValueKey('withdrawal-deleted-data-card'),
                        ),
                      ),
                      Positioned(
                        left: 20,
                        top: 433.4658203125 + topOffset,
                        right: 20,
                        height: 58.039772033691406,
                        child: const _InfoBox(),
                      ),
                      Positioned(
                        left: 23.991455078125,
                        top: 511.50537109375 + topOffset,
                        child: const _SectionLabel('탈퇴 사유 (선택)'),
                      ),
                      Positioned(
                        left: 20,
                        top: 535.994140625 + topOffset,
                        right: 20,
                        height: 225.3408966064453,
                        child: _ReasonsCard(
                          reasons: _reasons,
                          selectedIndex: _selectedReason,
                          onChanged: (index) {
                            if (!_isWithdrawing) {
                              setState(() => _selectedReason = index);
                            }
                          },
                        ),
                      ),
                      Positioned(
                        left: 20,
                        top: 777.32958984375 + topOffset,
                        right: 20,
                        height: 70.99431610107422,
                        child: _ConsentCard(
                          confirmed: _confirmed,
                          onTap: () {
                            if (!_isWithdrawing) {
                              ScaffoldMessenger.of(context).clearSnackBars();
                              setState(() => _confirmed = !_confirmed);
                            }
                          },
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            ),
            _Header(topOffset: topOffset, title: '회원 탈퇴', onBack: _leave),
            Positioned(
              left: 8,
              bottom: 0,
              right: 0,
              height: footerHeight,
              child: _StickyActions(
                safeBottom: bottomOffset,
                busy: _isWithdrawing,
                onCancel: _leave,
                onWithdraw: _withdraw,
              ),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _withdraw() async {
    if (_asking || _isWithdrawing) return;
    final messenger = ScaffoldMessenger.of(context);
    if (!_confirmed) {
      messenger
        ..clearSnackBars()
        ..showSnackBar(HowmuchSnackBar(content: Text('탈퇴 동의 내용을 확인해주세요.')));
      return;
    }

    setState(() => _asking = true);
    final shouldWithdraw = await showDialog<bool>(
      context: context,
      builder: (dialogContext) {
        return HowmuchDialog(
          title: '회원 탈퇴',
          description: '탈퇴하면 앱 데이터가 삭제돼요.\n계속하려면 아래 버튼을 눌러주세요.',
          destructive: true,
          confirmLabel: '탈퇴하기',
          onConfirm: () => Navigator.of(dialogContext).pop(true),
          child: const Text('계정 정보와 이용 기록은 복구할 수 없어요.'),
        );
      },
    );

    if (!mounted) return;
    setState(() => _asking = false);
    if (shouldWithdraw != true) {
      return;
    }

    setState(() => _isWithdrawing = true);
    _withdrawalRequestId ??= _newRequestId();
    final loginService = ref.read(kakaoLoginServiceProvider);
    final requestHeaders = {
      ...ApiClient.jsonHeaders(auth: true),
      'X-Withdrawal-Request-Id': _withdrawalRequestId!,
    };
    var status = _WithdrawalStatus.unknown;
    var sessionExpired = false;
    try {
      // Keep the receipt available even when this request revokes the session.
      final response = await http
          .delete(ApiClient.uri('/api/user'), headers: requestHeaders)
          .timeout(withdrawalRequestTimeout);

      if (response.statusCode == 401) {
        sessionExpired = true;
        await ApiClient.handleResponseStatus(
          response.statusCode,
          requestHeaders: requestHeaders,
        );
      } else {
        status = _readStatus(response);
      }
    } catch (_) {
      // A timeout is never proof that withdrawal started.
    }
    if (sessionExpired) {
      if (mounted) setState(() => _isWithdrawing = false);
      return;
    }
    if (status == _WithdrawalStatus.unknown) {
      status = await _checkStatusAfterTimeout();
    }
    if (status != _WithdrawalStatus.completed &&
        status != _WithdrawalStatus.pending) {
      if (!mounted) return;
      setState(() => _isWithdrawing = false);
      messenger.showSnackBar(
        HowmuchSnackBar(
          content: Text(
            status == _WithdrawalStatus.notStarted
                ? '탈퇴 접수를 확인하지 못했어요. 네트워크를 확인한 뒤 다시 시도해주세요.'
                : '탈퇴 처리 결과를 확인하지 못했어요. 잠시 후 다시 시도해주세요.',
          ),
        ),
      );
      return;
    }

    // The durable job prevents rejoining until deletion finishes.
    await loginService.unlinkKakaoAfterWithdrawal();
    await loginService.clearLocalSession(unregisterDevice: false);
    if (!mounted) return;

    messenger.clearSnackBars();
    context.go(AppRoutes.home);
    messenger.showSnackBar(
      HowmuchSnackBar(
        content: Text(
          status == _WithdrawalStatus.completed
              ? '회원 탈퇴가 완료되었어요.'
              : '회원 탈퇴 요청이 접수됐어요. 남은 데이터는 서버에서 삭제를 마무리해요.',
        ),
      ),
    );
  }

  _WithdrawalStatus _readStatus(http.Response response) {
    if (response.statusCode != 200 && response.statusCode != 202) {
      return _WithdrawalStatus.unknown;
    }
    try {
      final data = jsonDecode(response.body);
      if (data is! Map ||
          data['success'] != true ||
          data['requestId'] != _withdrawalRequestId) {
        return _WithdrawalStatus.unknown;
      }
      if (data['state'] == 'COMPLETED') return _WithdrawalStatus.completed;
      if (data['state'] == 'PENDING') return _WithdrawalStatus.pending;
    } catch (_) {
      // Malformed responses cannot confirm acceptance.
    }
    return _WithdrawalStatus.unknown;
  }

  Future<_WithdrawalStatus> _checkStatusAfterTimeout() async {
    try {
      final response = await http
          .get(
            ApiClient.uri('/api/user/withdrawal-status'),
            headers: {'X-Withdrawal-Request-Id': _withdrawalRequestId!},
          )
          .timeout(ApiClient.defaultTimeout);
      if (response.statusCode == 404) return _WithdrawalStatus.notStarted;
      return _readStatus(response);
    } catch (_) {
      // Still unreachable: the outcome stays unknown.
    }
    return _WithdrawalStatus.unknown;
  }
}

class _Header extends StatelessWidget {
  const _Header({
    required this.topOffset,
    required this.title,
    required this.onBack,
  });

  final double topOffset;
  final String title;
  final VoidCallback onBack;

  @override
  Widget build(BuildContext context) {
    return Positioned(
      left: 0,
      top: 0,
      right: 0,
      height: HowmuchTopBar.height + topOffset,
      child: Padding(
        padding: EdgeInsets.only(top: topOffset),
        child: HowmuchTopBar(title: title, onBack: onBack),
      ),
    );
  }
}

class _WarningCard extends StatelessWidget {
  const _WarningCard();

  @override
  Widget build(BuildContext context) {
    return DecoratedBox(
      decoration: BoxDecoration(
        color: AppColors.errorLight,
        border: Border.all(
          color: AppColors.error.withValues(alpha: .2),
          width: .909,
        ),
        borderRadius: BorderRadius.circular(22),
      ),
      child: Stack(
        children: [
          const Positioned(
            left: 16.9033203125,
            top: 16.9033203125,
            child: _CircleIcon(
              size: 37.99715805053711,
              background: AppColors.white,
              icon: Icons.warning_amber_rounded,
              iconColor: WithdrawalScreen.red,
              iconSize: 18,
            ),
          ),
          Positioned(
            left: 66.88916015625,
            top: 15.8125,
            width: 251.66192626953125,
            child: const Text('탈퇴 전 꼭 확인해주세요', style: _warningTitleText),
          ),
          Positioned(
            left: 66.88916015625,
            top: 39.29248046875,
            width: 251.66192626953125,
            child: RichText(
              text: const TextSpan(
                style: _warningBodyText,
                children: [
                  TextSpan(text: '탈퇴 후에는 동일 계정으로 재가입해도\n'),
                  TextSpan(
                    text: '이전 데이터는 복구되지 않습니다.',
                    style: TextStyle(fontWeight: FontWeight.w700),
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _DeletedDataCard extends StatelessWidget {
  const _DeletedDataCard({super.key});

  static const items = [
    // Matches the server's deletion: approved reports stay without the author.
    ('내 제보 내역', '승인 제보는 익명 유지', Icons.feed_outlined),
    ('찜한 매장', '전체 삭제', Icons.favorite_border_rounded),
    ('방문 인증 · 절약 리포트', '전체 삭제', Icons.trending_down_rounded),
    ('작성한 리뷰 · 댓글', '전체 삭제', Icons.chat_bubble_outline_rounded),
    ('가격 알림 구독', '전체 삭제', Icons.notifications_none_rounded),
  ];

  @override
  Widget build(BuildContext context) {
    return _RoundedPanel(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16.903, 12.897, 16.904, .909),
        child: Column(
          children: [
            for (var index = 0; index < items.length; index++) ...[
              _DeletedDataRow(
                title: items[index].$1,
                value: items[index].$2,
                icon: items[index].$3,
              ),
              if (index != items.length - 1)
                _CardDivider(
                  key: ValueKey('withdrawal-deleted-divider-$index'),
                ),
            ],
          ],
        ),
      ),
    );
  }
}

class _DeletedDataRow extends StatelessWidget {
  const _DeletedDataRow({
    required this.title,
    required this.value,
    required this.icon,
  });

  final String title;
  final String value;
  final IconData icon;

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      height: 38.75,
      child: Row(
        children: [
          Icon(icon, size: 14, color: WithdrawalScreen.muted),
          const SizedBox(width: 9.999),
          Expanded(
            child: Text(
              title,
              style: _deletedTitleText,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ),
          Text(value, style: _deletedValueText),
        ],
      ),
    );
  }
}

class _InfoBox extends StatelessWidget {
  const _InfoBox();

  @override
  Widget build(BuildContext context) {
    return DecoratedBox(
      decoration: BoxDecoration(
        color: AppColors.background,
        borderRadius: BorderRadius.circular(14),
      ),
      child: Stack(
        children: [
          const Positioned(
            left: 11.988,
            top: 13.977,
            child: Icon(
              Icons.info_outline_rounded,
              size: 12.997,
              color: WithdrawalScreen.muted,
            ),
          ),
          Positioned(
            left: 32.98291015625,
            top: 11.98876953125,
            width: 290.4829406738281,
            child: RichText(
              text: const TextSpan(
                style: _infoText,
                children: [
                  TextSpan(text: '승인된 제보는 '),
                  TextSpan(
                    text: '작성자 정보와 사진을 지운 뒤 매장 정보로 계속 제공',
                    style: TextStyle(
                      color: WithdrawalScreen.ink,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                  TextSpan(text: '돼요. (개인정보 처리방침 8장)'),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _ReasonsCard extends StatelessWidget {
  const _ReasonsCard({
    required this.reasons,
    required this.selectedIndex,
    required this.onChanged,
  });

  final List<String> reasons;
  final int? selectedIndex;
  final ValueChanged<int> onChanged;

  @override
  Widget build(BuildContext context) {
    return _RoundedPanel(
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 16.9033203125),
        child: Column(
          children: [
            for (var index = 0; index < reasons.length; index++) ...[
              _ReasonRow(
                label: reasons[index],
                selected: selectedIndex == index,
                onTap: () => onChanged(index),
              ),
              if (index != reasons.length - 1) const _CardDivider(),
            ],
          ],
        ),
      ),
    );
  }
}

class _ReasonRow extends StatelessWidget {
  const _ReasonRow({
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    // Drawn by hand, so announce it as one choice of a radio group.
    return Semantics(
      inMutuallyExclusiveGroup: true,
      checked: selected,
      button: true,
      label: label,
      excludeSemantics: true,
      child: Material(
        color: AppColors.transparent,
        child: InkWell(
          onTap: onTap,
          child: SizedBox(
            height: 44,
            child: Row(
              children: [
                Text(
                  label,
                  style: selected ? _reasonSelectedText : _reasonText,
                ),
                const Spacer(),
                _RadioMark(selected: selected),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _ConsentCard extends StatelessWidget {
  const _ConsentCard({required this.confirmed, required this.onTap});

  final bool confirmed;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      checked: confirmed,
      child: Material(
        color: AppColors.transparent,
        child: InkWell(
          key: const ValueKey('withdrawal-consent'),
          borderRadius: BorderRadius.circular(22),
          onTap: onTap,
          child: Ink(
            decoration: BoxDecoration(
              color: AppColors.white,
              border: Border.all(
                color: AppColors.error.withValues(alpha: .2),
                width: .909,
              ),
              borderRadius: BorderRadius.circular(22),
            ),
            child: Stack(
              children: [
                Positioned(
                  left: 16.9033203125,
                  top: 17.983,
                  child: _CheckBoxMark(selected: confirmed),
                ),
                Positioned(
                  left: 46.88916015625,
                  top: 15.994,
                  width: 240.24147033691406,
                  child: RichText(
                    text: const TextSpan(
                      style: _consentText,
                      children: [
                        TextSpan(text: '위 내용을 모두 확인했으며,\n'),
                        TextSpan(
                          text: '탈퇴 시 데이터가 영구 삭제됨에 동의합니다.',
                          style: TextStyle(
                            color: WithdrawalScreen.redText,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}

class _StickyActions extends StatelessWidget {
  const _StickyActions({
    required this.safeBottom,
    required this.busy,
    required this.onCancel,
    required this.onWithdraw,
  });

  static const buttonHeight = 50.0;
  static const topGap = 8.0;
  static const bottomGap = 8.0;

  final double safeBottom;
  final bool busy;
  final VoidCallback onCancel;
  final VoidCallback onWithdraw;

  static double effectiveSafeBottom(double safeBottom) {
    return safeBottom;
  }

  static double heightFor(double safeBottom) {
    return topGap + buttonHeight + bottomGap + effectiveSafeBottom(safeBottom);
  }

  @override
  Widget build(BuildContext context) {
    final effectiveBottom = effectiveSafeBottom(safeBottom);

    return DecoratedBox(
      decoration: const BoxDecoration(
        color: AppColors.white,
        border: Border(
          top: BorderSide(color: WithdrawalScreen.border, width: .909),
        ),
      ),
      child: Stack(
        children: [
          Positioned(
            left: 20,
            right: 20,
            bottom: effectiveBottom + bottomGap,
            height: buttonHeight,
            child: Row(
              key: const ValueKey('withdrawal-action-row'),
              children: [
                Expanded(
                  child: _ActionButton(
                    label: '취소',
                    background: AppColors.white,
                    foreground: WithdrawalScreen.ink,
                    borderColor: WithdrawalScreen.border,
                    onTap: onCancel,
                  ),
                ),
                const SizedBox(width: 7.997),
                Expanded(
                  child: _ActionButton(
                    label: busy ? '탈퇴 처리 중…' : '탈퇴하기',
                    background: WithdrawalScreen.redText,
                    foreground: AppColors.white,
                    shadowColor: WithdrawalScreen.redText.withValues(alpha: .3),
                    onTap: onWithdraw,
                  ),
                ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _ActionButton extends StatelessWidget {
  const _ActionButton({
    required this.label,
    required this.background,
    required this.foreground,
    required this.onTap,
    this.borderColor,
    this.shadowColor,
  });

  final String label;
  final Color background;
  final Color foreground;
  final VoidCallback onTap;
  final Color? borderColor;
  final Color? shadowColor;

  @override
  Widget build(BuildContext context) {
    return Material(
      color: AppColors.transparent,
      child: InkWell(
        borderRadius: BorderRadius.circular(14),
        onTap: onTap,
        child: Ink(
          decoration: BoxDecoration(
            color: background,
            border: borderColor == null
                ? null
                : Border.all(color: borderColor!, width: .909),
            borderRadius: BorderRadius.circular(14),
            boxShadow: shadowColor == null
                ? null
                : [
                    BoxShadow(
                      color: shadowColor!,
                      blurRadius: 8,
                      offset: const Offset(0, 6),
                    ),
                  ],
          ),
          child: Center(
            child: Text(
              label,
              style: TextStyle(
                color: foreground,
                fontFamily: WithdrawalScreen.fontFamily,
                fontFamilyFallback: WithdrawalScreen.fontFallback,
                fontSize: 14,
                fontWeight: FontWeight.w700,
                height: 1.5,
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _RadioMark extends StatelessWidget {
  const _RadioMark({required this.selected});

  final bool selected;

  @override
  Widget build(BuildContext context) {
    return Container(
      width: 20,
      height: 20,
      decoration: BoxDecoration(
        color: selected ? WithdrawalScreen.red : AppColors.white,
        border: Border.all(
          color: selected ? WithdrawalScreen.red : AppColors.disabled,
          width: .909,
        ),
        shape: BoxShape.circle,
      ),
      alignment: Alignment.center,
      child: selected
          ? const Icon(Icons.check_rounded, color: AppColors.white, size: 13)
          : null,
    );
  }
}

class _CheckBoxMark extends StatelessWidget {
  const _CheckBoxMark({required this.selected});

  final bool selected;

  @override
  Widget build(BuildContext context) {
    return Container(
      width: 17.99715805053711,
      height: 17.99715805053711,
      decoration: BoxDecoration(
        color: selected ? WithdrawalScreen.red : AppColors.white,
        border: selected
            ? null
            : Border.all(color: AppColors.disabled, width: .909),
        borderRadius: BorderRadius.circular(4),
      ),
      alignment: Alignment.center,
      child: selected
          ? const Icon(Icons.check_rounded, color: AppColors.white, size: 12)
          : null,
    );
  }
}

class _CircleIcon extends StatelessWidget {
  const _CircleIcon({
    required this.size,
    required this.background,
    required this.icon,
    required this.iconColor,
    required this.iconSize,
  });

  final double size;
  final Color background;
  final IconData icon;
  final Color iconColor;
  final double iconSize;

  @override
  Widget build(BuildContext context) {
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(color: background, shape: BoxShape.circle),
      alignment: Alignment.center,
      child: Icon(icon, color: iconColor, size: iconSize),
    );
  }
}

class _RoundedPanel extends StatelessWidget {
  const _RoundedPanel({required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) {
    return DecoratedBox(
      decoration: BoxDecoration(
        color: AppColors.white,
        border: Border.all(color: WithdrawalScreen.border, width: .909),
        borderRadius: BorderRadius.circular(22),
      ),
      child: child,
    );
  }
}

class _CardDivider extends StatelessWidget {
  const _CardDivider({super.key});

  @override
  Widget build(BuildContext context) {
    return const SizedBox(
      width: double.infinity,
      height: .909,
      child: ColoredBox(color: WithdrawalScreen.border),
    );
  }
}

class _SectionLabel extends StatelessWidget {
  const _SectionLabel(this.text);

  final String text;

  @override
  Widget build(BuildContext context) {
    return Text(text, style: _sectionText);
  }
}

const _warningTitleText = TextStyle(
  color: WithdrawalScreen.redText,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 13,
  fontWeight: FontWeight.w800,
  height: 1.5,
);

const _warningBodyText = TextStyle(
  color: WithdrawalScreen.ink,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 11.5,
  fontWeight: FontWeight.w400,
  height: 1.55,
);

const _sectionText = TextStyle(
  color: WithdrawalScreen.muted,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 11,
  fontWeight: FontWeight.w700,
  height: 1.5,
);

const _deletedTitleText = TextStyle(
  color: WithdrawalScreen.ink,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 12.5,
  fontWeight: FontWeight.w500,
  height: 1.5,
);

const _deletedValueText = TextStyle(
  color: WithdrawalScreen.redText,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 11,
  fontWeight: FontWeight.w700,
  height: 1.5,
);

const _infoText = TextStyle(
  color: WithdrawalScreen.muted,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 11,
  fontWeight: FontWeight.w400,
  height: 1.55,
);

const _reasonText = TextStyle(
  color: WithdrawalScreen.ink,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 13,
  fontWeight: FontWeight.w500,
  height: 1.5,
);

const _reasonSelectedText = TextStyle(
  color: WithdrawalScreen.ink,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 13,
  fontWeight: FontWeight.w700,
  height: 1.5,
);

const _consentText = TextStyle(
  color: WithdrawalScreen.ink,
  fontFamily: WithdrawalScreen.fontFamily,
  fontFamilyFallback: WithdrawalScreen.fontFallback,
  fontSize: 12,
  fontWeight: FontWeight.w400,
  height: 1.55,
);
