import 'package:JsxposedX/core/extensions/context_extensions.dart';
import 'package:JsxposedX/core/services/script_log/script_log_database.dart';
import 'package:JsxposedX/core/services/script_log/script_log_providers.dart';
import 'package:flutter/material.dart';
import 'package:flutter_hooks/flutter_hooks.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';

class LogHealthSheet extends HookConsumerWidget {
  const LogHealthSheet({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final zh = context.isChinese;
    final db = ref.watch(scriptLogDatabaseProvider);
    final revision = useState(0);
    final request = useMemoized(db.readHealth, [db, revision.value]);
    final snapshot = useFuture<LogHealth>(request, preserveState: false);
    final result = snapshot.data;
    final busy = snapshot.connectionState != ConnectionState.done;
    final latest = result?.latest;
    final local = MaterialLocalizations.of(context);
    final time = latest == null
        ? (zh ? '暂无记录' : 'No records')
        : '${local.formatShortDate(latest)} ${local.formatTimeOfDay(TimeOfDay.fromDateTime(latest))}';
    final cs = Theme.of(context).colorScheme;
    Widget metric(String label, String value) => Padding(
      padding: const EdgeInsets.symmetric(vertical: 8),
      child: Row(children: [
        Expanded(child: Text(label)),
        Flexible(child: Text(value, textAlign: TextAlign.end,
            style: const TextStyle(fontWeight: FontWeight.w700))),
      ]),
    );

    return SafeArea(
      top: false,
      child: SingleChildScrollView(
        padding: const EdgeInsets.fromLTRB(24, 0, 24, 24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(children: [
              Expanded(child: Text(zh ? '本地日志诊断' : 'Local log diagnostics',
                  style: Theme.of(context).textTheme.titleLarge)),
              IconButton(
                tooltip: zh ? '刷新' : 'Refresh',
                onPressed: busy ? null : () => revision.value++,
                icon: const Icon(Icons.refresh_rounded),
              ),
            ]),
            const SizedBox(height: 10),
            if (busy)
              const LinearProgressIndicator()
            else if (snapshot.hasError || result == null)
              Text(zh ? '无法读取日志库，请点刷新重试。' : 'Cannot read log storage. Tap refresh to retry.',
                  style: TextStyle(color: cs.error))
            else ...[
              metric(zh ? '日志总条数' : 'Log entries', '${result.logs}'),
              metric(zh ? '运行记录' : 'Runs', '${result.runs}'),
              metric(zh ? '标记运行中' : 'Marked running', '${result.running}'),
              metric(zh ? '已中断' : 'Interrupted', '${result.interrupted}'),
              metric(zh ? '最新日志时间' : 'Latest log', time),
              if (result.interrupted > 0)
                Text(zh ? '有运行记录未正常结束。应用退出也可能导致中断，不代表脚本一定出错。'
                    : 'Some runs did not finish normally. This can also happen when the app exits.'),
            ],
            const Divider(height: 28),
            Text(zh ? '仅统计本机当前日志库，不读取正文。原生历史接口使用旧库，数量可能不同。'
                : 'Local counts only, without message content. The native history endpoint uses a separate legacy store.',
                style: TextStyle(color: cs.onSurfaceVariant, fontSize: 13)),
          ],
        ),
      ),
    );
  }
}
