import 'dart:async';

import 'package:JsxposedX/common/widgets/loading.dart';
import 'package:JsxposedX/common/widgets/ref_error.dart';
import 'package:JsxposedX/core/extensions/context_extensions.dart';
import 'package:JsxposedX/core/providers/status_management_provider.dart';
import 'package:JsxposedX/core/routes/routes/home_route.dart';
import 'package:JsxposedX/features/home/presentation/widgets/connection_panel.dart';
import 'package:JsxposedX/features/home/presentation/widgets/info_card.dart';
import 'package:flutter/material.dart';
import 'package:flutter_hooks/flutter_hooks.dart';
import 'package:flutter_screenutil/flutter_screenutil.dart';
import 'package:go_router/go_router.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';

/// 首页 Tab
class HomeTab extends HookConsumerWidget {
  const HomeTab({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final isRootAsync = ref.watch(isRootProvider);
    final isHookAsync = ref.watch(isHookProvider);
    // LSPosed service is sometimes bound a bit later than app startup.
    // Keep refreshing hook status for a short window until it turns true.
    useEffect(() {
      Timer? timer;
      var attempts = 0;
      timer = Timer.periodic(const Duration(seconds: 2), (_) {
        final current = ref.read(isHookProvider);
        if (current.value == true || attempts >= 6) {
          timer?.cancel();
          return;
        }
        attempts += 1;
        if (!current.isLoading) {
          ref.invalidate(isHookProvider);
        }
      });
      return () => timer?.cancel();
    }, const []);

    final zh = Localizations.localeOf(context).languageCode == 'zh';
    final root = isRootAsync.when(
      data: (value) => _SystemCard('Root', Icons.shield_outlined, value),
      error: (e, s) => RefError(onRetry: () => ref.invalidate(isRootProvider)),
      loading: () => const Loading(),
    );
    final hook = isHookAsync.when(
      data: (value) => _SystemCard('Xposed', Icons.extension_outlined, value),
      error: (e, s) => RefError(onRetry: () => ref.invalidate(isHookProvider)),
      loading: () => const Loading(),
    );

    return ListView(
      padding: EdgeInsets.fromLTRB(8, 4, 8, 96.h + MediaQuery.paddingOf(context).bottom),
      children: [
        ConnectionPanel(onOpen: () => context.push(HomeRoute.mcpGuide)),
        _Heading(zh ? '运行环境' : 'Runtime'),
        LayoutBuilder(
          builder: (context, box) {
            if (box.maxWidth < 300 || MediaQuery.textScalerOf(context).scale(14) > 19) {
              return Column(crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [root, const SizedBox(height: 10), hook]);
            }
            return Row(
              children: [
                Expanded(child: root),
                const SizedBox(width: 12),
                Expanded(child: hook),
              ],
            );
          },
        ),
        _Heading(zh ? '设备信息' : 'Device'),
        const InfoCard(),
      ],
    );
  }
}

class _Heading extends StatelessWidget {
  const _Heading(this.text);
  final String text;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.fromLTRB(2, 22, 0, 10),
    child: Text(text, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w700)),
  );
}

class _SystemCard extends StatelessWidget {
  const _SystemCard(this.name, this.icon, this.active);
  final String name;
  final IconData icon;
  final bool active;

  @override
  Widget build(BuildContext context) {
    final cs = Theme.of(context).colorScheme;
    final accent = active
        ? (context.isDark ? const Color(0xFF84F4CF) : const Color(0xFF006B57))
        : cs.onSurfaceVariant;
    return DecoratedBox(
      decoration: BoxDecoration(
        border: Border.all(color: cs.outlineVariant.withValues(alpha: .55)),
        color: cs.surfaceContainerLowest,
        borderRadius: BorderRadius.circular(16),
      ),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(children: [
              Icon(icon, size: 21, color: accent),
              const SizedBox(width: 8),
              Expanded(child: Text(name, style: const TextStyle(
                  fontSize: 16, fontWeight: FontWeight.w700))),
            ]),
            const SizedBox(height: 10),
            Text(active ? '●  ${context.l10n.activated}' : '○  ${context.l10n.notActivated}',
                style: TextStyle(fontSize: 13, color: accent)),
          ],
        ),
      ),
    );
  }
}
