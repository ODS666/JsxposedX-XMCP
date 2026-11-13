import 'dart:io';

import 'package:drift/drift.dart';
import 'package:drift/native.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';

part 'script_log_database.g.dart';

/// 脚本运行记录（只保留 Xposed 编辑器的 logcat 面板所需的两张表）。
///
/// 原 `AiDatabase` 里混着 AI 供应商/模型/会话等表；剥离 AI 功能后只留下
/// ScriptRuns / ScriptLogs，schema 版本从 3 重置为 1（新库文件，不继承旧库）。
class ScriptRuns extends Table {
  TextColumn get runId => text()();
  TextColumn get conversationId => text()();
  TextColumn get source => text()();
  TextColumn get scriptName => text()();
  DateTimeColumn get startedAt => dateTime()();
  DateTimeColumn get finishedAt => dateTime().nullable()();
  TextColumn get status => text()();

  @override
  Set<Column<Object>> get primaryKey => {runId};
}

class ScriptLogs extends Table {
  IntColumn get id => integer().autoIncrement()();
  TextColumn get runId => text()();
  TextColumn get conversationId => text()();
  TextColumn get source => text()();
  TextColumn get scriptName => text()();
  TextColumn get level => text()();
  TextColumn get message => text()();
  TextColumn get stackTrace => text()();
  DateTimeColumn get timestamp => dateTime()();
}

@DriftDatabase(tables: [ScriptRuns, ScriptLogs])
class ScriptLogDatabase extends _$ScriptLogDatabase {
  ScriptLogDatabase() : super(_open());

  @override
  int get schemaVersion => 1;
}

LazyDatabase _open() {
  return LazyDatabase(() async {
    final dir = await getApplicationDocumentsDirectory();
    final file = File(p.join(dir.path, 'script_logs.sqlite'));
    return NativeDatabase.createInBackground(file);
  });
}
