import 'package:flutter/material.dart';
import 'package:howmuch/shared/widgets/howmuch_snack_bar.dart';
import 'package:go_router/go_router.dart';
import 'package:howmuch/shared/widgets/figma_mobile_canvas.dart';
import 'package:howmuch/core/theme/app_colors.dart';
import 'package:howmuch/core/theme/app_tokens.dart';

import 'package:howmuch/features/mypage/presentation/state/mypage_state.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:howmuch/app/app_routes.dart';
import 'package:howmuch/features/errors/presentation/screens/favorite_cancel_confirm_screen.dart';
import 'package:howmuch/features/home/presentation/screens/home_map_screen.dart';
import 'package:howmuch/features/store/store_model.dart';

class FavoriteStoresScreen extends ConsumerStatefulWidget {
  const FavoriteStoresScreen({super.key});

  @override
  ConsumerState<FavoriteStoresScreen> createState() =>
      _FavoriteStoresScreenState();
}

class _FavoriteStoresScreenState extends ConsumerState<FavoriteStoresScreen> {
  final TextEditingController _searchController = TextEditingController();
  final Set<String> _openingFavoriteIds = <String>{};
  String _searchQuery = '';
  FavoriteStoreSort _sort = FavoriteStoreSort.recent;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      ref.read(favoriteStoresProvider.notifier).loadFavorites();
    });
  }

  @override
  void dispose() {
    _searchController.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final safePadding = FigmaMobileCanvas.designSafePaddingOf(context);
    final topOffset = safePadding.top;
    final bottomOffset = safePadding.bottom;

    final favoritesState = ref.watch(favoriteStoresProvider);
    final allStores =
        favoritesState.valueOrNull ?? const <FavoriteStoreModel>[];
    final query = _searchQuery.trim().toLowerCase();
    final filteredStores = allStores
        .where(
          (store) =>
              query.isEmpty || store.storeName.toLowerCase().contains(query),
        )
        .toList();
    sortFavoriteStores(filteredStores, _sort);

    return FigmaMobileCanvas(
      backgroundColor: AppColors.surface,
      child: Stack(
        children: [
          // Content Scroll
          Positioned.fill(
            child: SingleChildScrollView(
              padding: EdgeInsets.only(
                top: topOffset + 48.878, // Below header
                bottom: 40 + bottomOffset,
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const SizedBox(height: 16),
                  // Search Box
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 20),
                    child: SizedBox(
                      height: 48,
                      child: TextField(
                        controller: _searchController,
                        onChanged: (value) =>
                            setState(() => _searchQuery = value),
                        textAlignVertical: TextAlignVertical.center,
                        decoration: InputDecoration(
                          hintText: '찜한 매장 검색',
                          prefixIcon: const Icon(
                            Icons.search_rounded,
                            color: AppColors.textLight,
                            size: 19,
                          ),
                          suffixIcon: _searchQuery.isEmpty
                              ? null
                              : IconButton(
                                  tooltip: '검색어 지우기',
                                  onPressed: () {
                                    _searchController.clear();
                                    setState(() => _searchQuery = '');
                                  },
                                  icon: const Icon(
                                    Icons.close_rounded,
                                    size: 18,
                                  ),
                                ),
                          filled: true,
                          fillColor: AppColors.white,
                          isDense: true,
                          contentPadding: const EdgeInsets.symmetric(
                            horizontal: 16,
                            vertical: 14,
                          ),
                          enabledBorder: OutlineInputBorder(
                            borderRadius: BorderRadius.circular(22),
                            borderSide: const BorderSide(
                              color: AppColors.border,
                              width: 0.909,
                            ),
                          ),
                          focusedBorder: OutlineInputBorder(
                            borderRadius: BorderRadius.circular(22),
                            borderSide: const BorderSide(
                              color: AppColors.primary,
                              width: 1.2,
                            ),
                          ),
                        ),
                        style: const TextStyle(
                          fontFamily: 'Noto Sans KR',
                          fontFamilyFallback: ['Noto Sans KR'],
                          color: AppColors.ink,
                          fontSize: 13,
                          height: 19.5 / 13,
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(height: 12),
                  // List Header
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 20),
                    // Wraps the sort control under the count when large text
                    // no longer fits both on one line.
                    child: Wrap(
                      alignment: WrapAlignment.spaceBetween,
                      crossAxisAlignment: WrapCrossAlignment.center,
                      spacing: 12,
                      children: [
                        // Text.rich grows with the system text size; RichText
                        // stayed at 12px.
                        Text.rich(
                          TextSpan(
                            style: const TextStyle(
                              fontFamily: 'Noto Sans KR',
                              fontFamilyFallback: ['Noto Sans KR'],
                              fontSize: 12,
                              height: 18 / 12,
                            ),
                            children: [
                              const TextSpan(
                                text: '총 ',
                                style: TextStyle(color: AppColors.muted),
                              ),
                              TextSpan(
                                text: '${filteredStores.length}',
                                style: const TextStyle(
                                  fontWeight: FontWeight.bold,
                                  color: AppColors.ink,
                                ),
                              ),
                              const TextSpan(
                                text: '개의 매장',
                                style: TextStyle(color: AppColors.muted),
                              ),
                            ],
                          ),
                        ),
                        _SortToggle(
                          value: _sort,
                          onChanged: (value) => setState(() => _sort = value),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 12),
                  // List Items
                  favoritesState.when(
                    loading: () => const Padding(
                      padding: EdgeInsets.only(top: 80),
                      child: Center(
                        child: CircularProgressIndicator(
                          color: AppColors.primary,
                        ),
                      ),
                    ),
                    error: (_, _) => Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 20),
                      child: _buildMessageBox(
                        icon: Icons.wifi_off_rounded,
                        title: '찜한 매장을 불러오지 못했어요',
                        message: '잠시 후 다시 시도해 주세요.',
                        actionText: '다시 불러오기',
                        onAction: () {
                          ref
                              .read(favoriteStoresProvider.notifier)
                              .loadFavorites(force: true);
                        },
                      ),
                    ),
                    data: (_) => Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 20),
                      child: filteredStores.isEmpty
                          ? _buildMessageBox(
                              icon: Icons.favorite_border_rounded,
                              title: query.isEmpty
                                  ? '아직 찜한 매장이 없어요'
                                  : '검색 결과가 없어요',
                              message: query.isEmpty
                                  ? '매장 상세 화면에서 하트를 누르면 여기에 모아볼 수 있어요.'
                                  : '다른 매장명으로 검색해 보세요.',
                            )
                          : Column(
                              children: filteredStores.map((store) {
                                return Padding(
                                  padding: const EdgeInsets.only(bottom: 10),
                                  child: _buildFavoriteItem(store),
                                );
                              }).toList(),
                            ),
                    ),
                  ),
                  const SizedBox(height: 10),
                  // Bottom Suggestion Box
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 20),
                    child: Container(
                      padding: const EdgeInsets.symmetric(
                        horizontal: 16,
                        vertical: 16,
                      ),
                      decoration: BoxDecoration(
                        color: AppColors.white,
                        borderRadius: BorderRadius.circular(22),
                      ),
                      child: Row(
                        children: [
                          Container(
                            width: 40,
                            height: 40,
                            decoration: BoxDecoration(
                              color: AppColors.surface,
                              shape: BoxShape.circle,
                            ),
                            child: Center(
                              child: Icon(
                                Icons.add,
                                color: AppColors.ink,
                                size: 18,
                              ),
                            ),
                          ),
                          SizedBox(width: 12),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(
                                  '자주 가는 매장을 더 저장해보세요',
                                  style: TextStyle(
                                    fontFamily: 'Noto Sans KR',
                                    fontFamilyFallback: ['Noto Sans KR'],
                                    fontWeight: FontWeight.bold,
                                    color: AppColors.ink,
                                    fontSize: 13,
                                    height: 19.5 / 13,
                                  ),
                                ),
                                SizedBox(height: 2),
                                Text(
                                  '가격 변동 알림을 받을 수 있어요',
                                  style: TextStyle(
                                    fontFamily: 'Noto Sans KR',
                                    fontFamilyFallback: ['Noto Sans KR'],
                                    color: AppColors.muted,
                                    fontSize: 11,
                                    height: 16.5 / 11,
                                  ),
                                ),
                              ],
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
          // Custom AppBar
          Positioned(
            left: 0,
            right: 0,
            top: 0,
            child: Container(
              height: topOffset + 48.878,
              padding: EdgeInsets.only(top: topOffset),
              decoration: const BoxDecoration(
                color: AppColors.white,
                border: Border(
                  bottom: BorderSide(color: AppColors.border, width: 0.909),
                ),
              ),
              child: Stack(
                children: [
                  Positioned(
                    left: 8,
                    top: 0,
                    width: 48,
                    height: 48,
                    child: IconButton(
                      onPressed: () => context.pop(),
                      icon: const Icon(
                        Icons.arrow_back_rounded,
                        size: 20,
                        color: AppColors.black,
                        // The bare arrow had no name (QA 10/7 #50).
                        semanticLabel: '뒤로가기',
                      ),
                    ),
                  ),
                  const Positioned.fill(
                    child: Center(
                      child: Text(
                        '찜한 매장',
                        style: TextStyle(
                          fontFamily: 'Noto Sans KR',
                          fontFamilyFallback: ['Noto Sans KR'],
                          fontWeight: FontWeight.bold,
                          color: AppColors.black,
                          fontSize: 16,
                          height: 24 / 16,
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }

  Widget _buildMessageBox({
    required IconData icon,
    required String title,
    required String message,
    String? actionText,
    VoidCallback? onAction,
  }) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 32),
      decoration: BoxDecoration(
        color: AppColors.white,
        borderRadius: BorderRadius.circular(22),
        border: Border.all(color: AppColors.border, width: 0.909),
      ),
      child: Column(
        children: [
          Icon(icon, size: 34, color: AppColors.textLight),
          const SizedBox(height: 12),
          Text(
            title,
            textAlign: TextAlign.center,
            style: const TextStyle(
              fontFamily: 'Noto Sans KR',
              fontFamilyFallback: ['Noto Sans KR'],
              fontWeight: FontWeight.bold,
              color: AppColors.black,
              fontSize: 14,
              height: 21 / 14,
            ),
          ),
          const SizedBox(height: 4),
          Text(
            message,
            textAlign: TextAlign.center,
            style: const TextStyle(
              fontFamily: 'Noto Sans KR',
              fontFamilyFallback: ['Noto Sans KR'],
              color: AppColors.muted,
              fontSize: 12,
              height: 18 / 12,
            ),
          ),
          if (actionText != null && onAction != null) ...[
            const SizedBox(height: 16),
            TextButton(onPressed: onAction, child: Text(actionText)),
          ],
        ],
      ),
    );
  }

  Widget _buildFavoriteItem(FavoriteStoreModel store) {
    return Semantics(
      button: true,
      label: '${store.storeName} 매장 상세 보기',
      hint: '탭하여 매장 상세 정보를 확인합니다',
      child: Material(
        color: AppColors.white,
        borderRadius: BorderRadius.circular(16),
        child: InkWell(
          borderRadius: BorderRadius.circular(16),
          onTap: () => _openFavoriteStore(store),
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 14),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(16),
              border: Border.all(color: AppColors.border, width: 0.909),
            ),
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Container(
                  width: 54,
                  height: 54,
                  decoration: BoxDecoration(
                    color: Color(store.iconBgColor),
                    borderRadius: BorderRadius.circular(14),
                  ),
                  child: Center(
                    child: Text(
                      store.iconEmoji,
                      style: const TextStyle(fontSize: 22),
                    ),
                  ),
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Wrap(
                        spacing: 6,
                        runSpacing: 4,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        children: [
                          Container(
                            padding: const EdgeInsets.symmetric(
                              horizontal: 4,
                              vertical: 2,
                            ),
                            decoration: BoxDecoration(
                              color: Color(store.badgeBgColor),
                              borderRadius: BorderRadius.circular(99),
                            ),
                            child: Row(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Container(
                                  width: 6,
                                  height: 6,
                                  decoration: BoxDecoration(
                                    color: Color(store.badgeColor),
                                    shape: BoxShape.circle,
                                  ),
                                ),
                                const SizedBox(width: 4),
                                Flexible(
                                  child: Text(
                                    store.badgeText,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      fontFamily: 'Inter',
                                      fontFamilyFallback: const [
                                        'Noto Sans KR',
                                      ],
                                      fontWeight: FontWeight.w600,
                                      color: Color(store.badgeColor),
                                      fontSize: 10,
                                      height: 15 / 10,
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                          Text(
                            store.distance,
                            style: const TextStyle(
                              fontFamily: 'Inter',
                              fontFamilyFallback: ['Noto Sans KR'],
                              color: AppColors.muted,
                              fontSize: 11,
                              height: 16.5 / 11,
                            ),
                          ),
                        ],
                      ),
                      const SizedBox(height: 4),
                      Text(
                        store.storeName,
                        style: const TextStyle(
                          fontFamily: 'Inter',
                          fontFamilyFallback: ['Noto Sans KR'],
                          fontWeight: FontWeight.bold,
                          color: AppColors.black,
                          fontSize: 14,
                          height: 21 / 14,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Wrap(
                        spacing: 8,
                        runSpacing: 2,
                        children: [
                          Text(
                            store.menu,
                            style: const TextStyle(
                              fontFamily: 'Inter',
                              fontFamilyFallback: ['Noto Sans KR'],
                              color: AppColors.muted,
                              fontSize: 12,
                              height: 18 / 12,
                            ),
                          ),
                          if (store.price.isNotEmpty)
                            Text(
                              store.price,
                              style: TextStyle(
                                fontFamily: 'Inter',
                                fontFamilyFallback: const ['Noto Sans KR'],
                                fontWeight: FontWeight.bold,
                                color: Color(store.priceColor),
                                fontSize: 13,
                                height: 19.5 / 13,
                              ),
                            ),
                        ],
                      ),
                      if (store.alertText != null) ...[
                        const SizedBox(height: 8),
                        Text(
                          store.alertText!,
                          style: TextStyle(
                            fontFamily: 'Inter',
                            fontFamilyFallback: const ['Noto Sans KR'],
                            fontWeight: FontWeight.w600,
                            color: store.alertColor != null
                                ? Color(store.alertColor!)
                                : null,
                            fontSize: 10,
                            height: 15 / 10,
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                TextButton.icon(
                  onPressed: () => _confirmFavoriteRemoval(store),
                  style: TextButton.styleFrom(
                    foregroundColor: Color(store.buttonTextColor),
                    backgroundColor: Color(store.buttonColor),
                    padding: const EdgeInsets.symmetric(
                      horizontal: 10,
                      vertical: 8,
                    ),
                    minimumSize: const Size(0, 44),
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                    shape: RoundedRectangleBorder(
                      borderRadius: BorderRadius.circular(10),
                    ),
                  ),
                  icon: const Icon(Icons.favorite_rounded, size: 15),
                  label: Text(
                    store.buttonText,
                    style: const TextStyle(
                      fontFamily: 'Inter',
                      fontFamilyFallback: ['Noto Sans KR'],
                      fontWeight: FontWeight.bold,
                      fontSize: 11,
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

  Future<void> _confirmFavoriteRemoval(FavoriteStoreModel store) async {
    // 전체 화면으로 이동하면 뒤의 찜 목록이 사라지므로 목록 위에 대화상자로 띄웁니다.
    final removed = await showDialog<bool>(
      context: context,
      builder: (dialogContext) => FavoriteCancelConfirmDialog(
        storeId: store.id,
        storeName: store.storeName,
        onClose: (removed) => Navigator.of(dialogContext).pop(removed),
      ),
    );
    if (removed == true && mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        HowmuchSnackBar(content: Text('${store.storeName} 찜을 해제했어요.')),
      );
    }
  }

  Future<void> _openFavoriteStore(FavoriteStoreModel favorite) async {
    final key = favorite.id.isNotEmpty ? favorite.id : favorite.storeName;
    if (key.isEmpty || _openingFavoriteIds.contains(key)) return;

    setState(() => _openingFavoriteIds.add(key));
    try {
      await context.push<void>(
        AppRoutes.storeDetail,
        extra: resolveFavoriteStore(favorite),
      );
    } finally {
      if (mounted) setState(() => _openingFavoriteIds.remove(key));
    }
  }
}

/// Favorites normally contain an API-enriched detail model, so navigation from
/// MY does not depend on a previous home/search catalog load. Older API
/// responses remain compatible with the in-memory catalog and then the
/// lightweight fallback.
@visibleForTesting
Store resolveFavoriteStore(FavoriteStoreModel favorite) {
  final enriched = favorite.toStore();
  if (enriched.hasValidCoordinates) return enriched;

  final candidates = <Store>[
    ...HomeMapScreen.globalSearchCatalog,
    ...HomeMapScreen.globalAllStores,
  ];
  for (final store in candidates) {
    if (favorite.id.isNotEmpty &&
        store.id == favorite.id &&
        store.hasValidCoordinates) {
      return store;
    }
  }
  // Legacy favorites can lack a stable ID. Never route to an arbitrary branch
  // merely because two stores share a name.
  final sameName = candidates.where(
    (store) =>
        store.hasValidCoordinates &&
        store.storeName.trim() == favorite.storeName.trim(),
  );
  final sameAddress = favorite.address.isEmpty
      ? <Store>[]
      : sameName
            .where((store) => store.address.trim() == favorite.address.trim())
            .toList();
  if (sameAddress.length == 1) return sameAddress.single;
  if (favorite.address.isEmpty && sameName.length == 1) return sameName.single;
  return enriched;
}

enum FavoriteStoreSort { recent, name }

extension on FavoriteStoreSort {
  String get label => switch (this) {
    FavoriteStoreSort.recent => '최근 추가순',
    FavoriteStoreSort.name => '매장 이름순',
  };
}

/// Both sort orders side by side in a pill track, the current one filled.
///
/// Each option takes taps across the full 44px row; the track is drawn 3px
/// around the pills, so it grows with them when the text is larger.
class _SortToggle extends StatelessWidget {
  const _SortToggle({required this.value, required this.onChanged});

  final FavoriteStoreSort value;
  final ValueChanged<FavoriteStoreSort> onChanged;

  @override
  Widget build(BuildContext context) {
    return ConstrainedBox(
      constraints: const BoxConstraints(minHeight: AppSizes.compactTouchTarget),
      child: Stack(
        children: [
          Positioned.fill(
            top: 5,
            bottom: 5,
            child: DecoratedBox(
              decoration: BoxDecoration(
                color: AppColors.white,
                borderRadius: BorderRadius.circular(AppRadii.pill),
                border: Border.all(color: AppColors.border, width: 0.909),
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 3),
            child: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                for (final sort in FavoriteStoreSort.values)
                  _SortOption(
                    label: sort.label,
                    selected: sort == value,
                    onTap: () => onChanged(sort),
                  ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _SortOption extends StatelessWidget {
  const _SortOption({
    required this.label,
    required this.selected,
    required this.onTap,
  });

  final String label;
  final bool selected;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    // Read like radio buttons: which order is on, out of the two.
    return Semantics(
      button: true,
      inMutuallyExclusiveGroup: true,
      selected: selected,
      child: GestureDetector(
        behavior: HitTestBehavior.opaque,
        onTap: onTap,
        child: ConstrainedBox(
          constraints: const BoxConstraints(
            minHeight: AppSizes.compactTouchTarget,
          ),
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 8),
            child: Center(
              child: AnimatedContainer(
                duration: AppMotion.fast,
                curve: AppMotion.standard,
                constraints: const BoxConstraints(minHeight: 28),
                padding: const EdgeInsets.symmetric(
                  horizontal: 12,
                  vertical: 4,
                ),
                alignment: Alignment.center,
                decoration: BoxDecoration(
                  color: selected ? AppColors.primaryLight : AppColors.white,
                  borderRadius: BorderRadius.circular(AppRadii.pill),
                ),
                child: Text(
                  label,
                  style: TextStyle(
                    fontFamily: 'Noto Sans KR',
                    fontFamilyFallback: const ['Noto Sans KR'],
                    fontWeight: selected ? FontWeight.w700 : FontWeight.w600,
                    color: selected ? AppColors.primary : AppColors.muted,
                    fontSize: 12,
                    height: 1.5,
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

@visibleForTesting
void sortFavoriteStores(
  List<FavoriteStoreModel> stores,
  FavoriteStoreSort sort,
) {
  switch (sort) {
    case FavoriteStoreSort.recent:
      stores.sort((a, b) {
        final aTime = a.createdAt ?? DateTime.fromMillisecondsSinceEpoch(0);
        final bTime = b.createdAt ?? DateTime.fromMillisecondsSinceEpoch(0);
        return bTime.compareTo(aTime);
      });
    case FavoriteStoreSort.name:
      stores.sort((a, b) => a.storeName.compareTo(b.storeName));
  }
}
