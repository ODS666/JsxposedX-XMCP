import 'package:riverpod_annotation/riverpod_annotation.dart';
import 'package:JsxposedX/core/services/script_log/drift_script_log_repository.dart';
import 'package:JsxposedX/core/services/script_log/script_conversation_binding.dart';
import 'package:JsxposedX/core/services/script_log/script_log_database.dart';
import 'package:JsxposedX/core/services/script_log/script_log_repository.dart';

part 'script_log_providers.g.dart';

/// 脚本运行日志的存储与查询（从原 AI 模块剥离出来的独立能力）。
///
/// 供 Xposed 编辑器的 logcat 面板、PC 桥接的 console 使用。
/// 原实现依赖 AiDatabase，剥离 AI 后改为独立的 ScriptLogDatabase。

@Riverpod(keepAlive: true)
ScriptLogDatabase scriptLogDatabase(Ref ref) {
  final database = ScriptLogDatabase();
  ref.onDispose(database.close);
  return database;
}

@Riverpod(keepAlive: true)
ScriptLogRepository scriptLogRepository(Ref ref) {
  return DriftScriptLogRepository(ref.watch(scriptLogDatabaseProvider));
}

/// logcat 面板按「独立会话」查询历史（standalone:<pkg>:<...>），
/// 原 AI 版本用当前对话 id 拼前缀，剥离 AI 后固定为 standalone。
@Riverpod(keepAlive: true)
ScriptConversationBinding scriptConversationBinding(Ref ref) {
  return ScriptConversationBinding(ref.watch(scriptLogRepositoryProvider));
}
