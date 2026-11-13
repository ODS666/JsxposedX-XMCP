import 'dart:async';

import 'package:JsxposedX/common/widgets/loading.dart';
import 'package:JsxposedX/common/widgets/ref_error.dart';
import 'package:JsxposedX/core/extensions/context_extensions.dart';
import 'package:JsxposedX/core/providers/status_management_provider.dart';
import 'package:JsxposedX/core/routes/routes/home_route.dart';
import 'package:JsxposedX/core/transport/android_desktop_bridge_server.dart';
import 'package:JsxposedX/features/home/presentation/widgets/activation_card.dart';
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

    return CustomScrollView(
      slivers: [
        SliverPadding(
          padding: EdgeInsets.fromLTRB(0, 8.h, 0, 24.h),
          sliver: SliverList(
            delegate: SliverChildListDelegate([
              _titleArea(context),
              SizedBox(height: 8.h),
              isRootAsync.when(
                data: (isRoot) =>
                    ActivationCard(isActivated: isRoot, title: 'Root'),
                error: (error, stack) =>
                    RefError(onRetry: () => ref.invalidate(isRootProvider)),
                loading: () => const Loading(),
              ),
              SizedBox(height: 8.h),
              isHookAsync.when(
                data: (isHook) =>
                    ActivationCard(isActivated: isHook, title: 'Xposed'),
                error: (error, stack) =>
                    RefError(onRetry: () => ref.invalidate(isHookProvider)),
                loading: () => const Loading(),
              ),
              SizedBox(height: 8.h),
              ValueListenableBuilder<int>(
                valueListenable:
                    AndroidDesktopBridgeServer.instance.clientCount,
                builder: (context, count, _) {
                  final connected = count > 0;
                  return GestureDetector(
                    onTap: () => context.push(HomeRoute.mcpGuide),
                    child: ActivationCard(
                      isActivated: connected,
                      title: 'MCP',
                      statusText: connected
                          ? context.l10n.desktopConnectionConnected
                          : context.l10n.desktopConnectionDisconnected,
                      statusIcon: Icons.hub_rounded,
                      accentColor: connected ? const Color(0xFF38B26D) : null,
                      subTitle: connected
                          ? context.l10n.homeDesktopCardDeviceCount(count)
                          : 'Tap to view setup',
                    ),
                  );
                },
              ),
              SizedBox(height: 12.h),
              InfoCard(),
            ]),
          ),
        ),
      ],
    );
  }

  Widget _titleArea(BuildContext context) {
    return Padding(
      padding: EdgeInsets.fromLTRB(10.w, 8.h, 10.w, 12.h),
      child: Row(
        mainAxisAlignment: MainAxisAlignment.center,
        children: [
          ShaderMask(
            shaderCallback: (bounds) => LinearGradient(
              colors: [
                context.colorScheme.primary,
                context.colorScheme.secondary,
              ],
              begin: Alignment.centerLeft,
              end: Alignment.centerRight,
            ).createShader(bounds),
            child: Text(
              context.l10n.appName.toUpperCase(),
              textAlign: TextAlign.center,
              style: TextStyle(
                fontSize: 31.sp,
                fontWeight: FontWeight.w900,
                letterSpacing: 1.2,
                color: Colors.white,
              ),
            ),
          ),
        ],
      ),
    );
  }
}
