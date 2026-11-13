import 'package:JsxposedX/core/services/script_log/script_log_repository.dart';

/// 脚本运行与日志记录的会话绑定。
///
/// 原定义在 AI 模块（附带了 lastGeneratedCode 等 AI 生成缓存字段）；
/// 剥离 AI 功能后只保留 logcat 面板真正需要的部分。
class ScriptConversationBinding {
  ScriptConversationBinding(this.logs);

  final ScriptLogRepository logs;

  /// 当前绑定的会话 id；为空时 logcat 面板退回 standalone 查询。
  String? conversationId;
}
