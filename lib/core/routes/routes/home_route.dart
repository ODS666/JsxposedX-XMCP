import 'package:JsxposedX/common/pages/splash_page.dart';
import 'package:JsxposedX/core/models/app_info.dart';
import 'package:JsxposedX/features/home/presentation/pages/desktop_home_page.dart';
import 'package:JsxposedX/features/so_analysis/presentation/pages/so_analysis_page.dart';
import 'package:JsxposedX/features/home/presentation/pages/home_page.dart';
import 'package:JsxposedX/features/mcp/presentation/pages/mcp_guide_page.dart';
import 'package:JsxposedX/features/project/presentation/pages/crypto/crypto_audit_js_editor_page.dart';
import 'package:JsxposedX/features/project/presentation/pages/crypto/crypto_audit_log_page.dart';
import 'package:JsxposedX/features/frida/presentation/pages/frida_api_manual_page.dart';
import 'package:JsxposedX/features/frida/presentation/pages/frida_editor_page.dart';
import 'package:JsxposedX/features/frida/presentation/pages/frida_project_page.dart';
import 'package:JsxposedX/features/project/presentation/pages/quick_functions_page.dart';
import 'package:JsxposedX/features/xposed/presentation/pages/api_manual_page.dart';
import 'package:JsxposedX/features/xposed/presentation/pages/xposed_editor_page.dart';
import 'package:JsxposedX/features/xposed/presentation/pages/xposed_project_page.dart';
import 'package:JsxposedX/features/xposed/presentation/pages/xposed_visual_editor_page.dart';
import 'package:go_router/go_router.dart';

/// 主要功能路由
///
/// 剥离后删掉了：AI 逆向页（aiReverse）、AI API 手册（aiApiManual）、
/// 脚本详情（社区仓库）、文件查看器（仅 AI 场景使用）。
class HomeRoute {
  HomeRoute._();

  static const splash = '/';
  static const desktop = '/desktop';
  static const home = '/home';

  static const quickFunctions = '/quickFunctions';
  static const mcpGuide = '/mcpGuide';
  static const xposedProject = '/xposedProject/:packageName';
  static const xposedEditor = '/xposedEditor/:packageName';
  static const xposedVisualEditor = '/xposedVisualEditor/:packageName';
  static const fridaProject = '/fridaProject/:packageName';
  static const fridaEditor = '/fridaEditor/:packageName';
  static const cryptoAuditLog = '/cryptoAuditLog/:packageName';
  static const cryptoAuditJsEditor = '/cryptoAuditJsEditor/:packageName';
  static const apiManual = '/apiManual';
  static const fridaApiManual = '/fridaApiManual';
  static const soAnalysis = '/soAnalysis/:packageName';
  static const login = 'login';

  static String toQuickFunctions({required AppInfo app}) => '/quickFunctions';

  static String toXposedProject({required String packageName}) =>
      '/xposedProject/$packageName';

  static String toXposedEditor({required String packageName}) =>
      '/xposedEditor/$packageName';

  static String toXposedVisualEditor({required String packageName}) =>
      '/xposedVisualEditor/$packageName';

  static String toFridaProject({required String packageName}) =>
      '/fridaProject/$packageName';

  static String toFridaEditor({required String packageName}) =>
      '/fridaEditor/$packageName';

  static String toCryptoAuditLog({required String packageName}) =>
      '/cryptoAuditLog/$packageName';

  static String toCryptoAuditJsEditor({required String packageName}) =>
      '/cryptoAuditJsEditor/$packageName';

  static String toSoAnalysis({required String packageName}) =>
      '/soAnalysis/$packageName';
}

List<GoRoute> homeRoutes = [
  GoRoute(
    path: HomeRoute.splash,
    builder: (context, state) => const SplashPage(),
  ),
  GoRoute(
    path: HomeRoute.desktop,
    builder: (context, state) => const DesktopHomePage(),
  ),
  GoRoute(
    path: HomeRoute.home,
    builder: (context, state) => const HomePage(),
  ),
  GoRoute(
    path: HomeRoute.quickFunctions,
    builder: (context, state) {
      final app = state.extra as AppInfo;
      return QuickFunctionsPage(app: app);
    },
  ),
  GoRoute(
    path: HomeRoute.mcpGuide,
    builder: (context, state) => const McpGuidePage(),
  ),
  GoRoute(
    path: HomeRoute.xposedProject,
    builder: (context, state) {
      final packageName = state.pathParameters["packageName"]!;
      return XposedProjectPage(packageName: packageName);
    },
  ),
  GoRoute(
    path: HomeRoute.xposedEditor,
    builder: (context, state) {
      final path = state.extra as String;
      final packageName = state.pathParameters["packageName"]!;
      return XposedEditorPage(path: path, packageName: packageName);
    },
  ),
  GoRoute(
    path: HomeRoute.xposedVisualEditor,
    builder: (context, state) {
      final path = state.extra as String;
      final packageName = state.pathParameters["packageName"]!;
      return XposedVisualEditorPage(path: path, packageName: packageName);
    },
  ),
  GoRoute(
    path: HomeRoute.fridaProject,
    builder: (context, state) {
      final packageName = state.pathParameters["packageName"]!;
      return FridaProjectPage(packageName: packageName);
    },
  ),
  GoRoute(
    path: HomeRoute.fridaEditor,
    builder: (context, state) {
      final path = state.extra as String;
      final packageName = state.pathParameters["packageName"]!;
      return FridaEditorPage(path: path, packageName: packageName);
    },
  ),
  GoRoute(
    path: HomeRoute.cryptoAuditLog,
    builder: (context, state) {
      final packageName = state.pathParameters["packageName"]!;
      return CryptoAuditLogPage(packageName: packageName);
    },
  ),
  GoRoute(
    path: HomeRoute.cryptoAuditJsEditor,
    builder: (context, state) {
      final packageName = state.pathParameters["packageName"]!;
      return CryptoAuditJsEditorPage(packageName: packageName);
    },
  ),
  GoRoute(
    path: HomeRoute.apiManual,
    builder: (context, state) => const ApiManualPage(),
  ),
  GoRoute(
    path: HomeRoute.fridaApiManual,
    builder: (context, state) => const FridaApiManualPage(),
  ),
  GoRoute(
    path: HomeRoute.soAnalysis,
    builder: (context, state) {
      final packageName = state.pathParameters['packageName']!;
      final extra = state.extra as Map<String, String>;
      return SoAnalysisPage(
        sessionId: extra['sessionId']!,
        soPath: extra['soPath']!,
        packageName: packageName,
      );
    },
  ),
];
