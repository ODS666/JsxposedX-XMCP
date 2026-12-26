import 'package:JsxposedX/common/pages/toast.dart';
import 'package:JsxposedX/core/extensions/context_extensions.dart';
import 'package:device_info_plus/device_info_plus.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_hooks/flutter_hooks.dart';
import 'package:package_info_plus/package_info_plus.dart';
import 'package:storage_space/storage_space.dart';

class InfoCard extends HookWidget {
  const InfoCard({super.key});

  @override
  Widget build(BuildContext context) {
    final infos = useState<List<Map<String, dynamic>>>([]);
    final failed = useState(false);
    final attempt = useState(0);
    final locale = Localizations.localeOf(context);
    useEffect(() {
      var active = true;
      Future.microtask(() async {
        final deviceInfo = DeviceInfoPlugin();
        final packageInfo = await PackageInfo.fromPlatform();
        final androidInfo = await deviceInfo.androidInfo;
        if (!active || !context.mounted) return;
        String storageInfo =
            "${context.l10n.totalStorage} -- G (-- G ${context.l10n.available})";
        try {
          final space = await getStorageSpace(
            lowOnSpaceThreshold: 100 * 1024 * 1024,
            fractionDigits: 0,
          );
          if (!active || !context.mounted) return;
          storageInfo =
              "${context.l10n.totalStorage} ${space.totalSize} (${space.freeSize} ${context.l10n.available})";
        } catch (e) {
          // Fallback if plugin fails
        }

        if (!active || !context.mounted) return;
        infos.value = [
          {
            "title": context.l10n.systemVersion,
            "content": "Android ${androidInfo.version.release}",
          },
          {
            "title": context.l10n.sdkVersion,
            "content":
                "API ${androidInfo.version.sdkInt}",
          },
          {
            "title": context.l10n.deviceModel,
            "content": "${androidInfo.manufacturer} ${androidInfo.model}",
          },
          {"title": context.l10n.systemStorage, "content": storageInfo},
          {
            "title": context.l10n.cpuArchitecture,
            "content": androidInfo.supportedAbis.isEmpty ? "—" : androidInfo.supportedAbis.first,
          },
          {
            "title": context.l10n.frameworkPackageName,
            "content": packageInfo.packageName,
          },
        ];
      }).catchError((Object _) {
        if (active && context.mounted) failed.value = true;
      });
      return () => active = false;
    }, [locale, attempt.value]);
    final cs = Theme.of(context).colorScheme;
    if (failed.value) {
      return TextButton.icon(
        icon: const Icon(Icons.refresh),
        label: Text(locale.languageCode == 'zh' ? '重新读取设备信息' : 'Retry device info'),
        onPressed: () {
          failed.value = false;
          attempt.value++;
        },
      );
    }
    if (infos.value.isEmpty) return const LinearProgressIndicator();
    return DecoratedBox(
      decoration: BoxDecoration(
        color: cs.surfaceContainerLowest,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: cs.outlineVariant.withValues(alpha: .55)),
      ),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 6, 16, 2),
        child: Column(children: [
          for (final info in infos.value) ...[
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 11),
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Expanded(flex: 2, child: Text(info['title'] as String,
                      style: TextStyle(color: cs.onSurfaceVariant, fontSize: 13))),
                  const SizedBox(width: 8),
                  Expanded(flex: 3, child: Text(info['content'] as String,
                      textAlign: TextAlign.end,
                      style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w600))),
                ],
              ),
            ),
            Divider(height: 1, color: cs.outlineVariant.withValues(alpha: .5)),
          ],
          TextButton.icon(
            icon: const Icon(Icons.copy_rounded, size: 16),
            label: Text(context.l10n.copy),
            onPressed: () async {
              final text = infos.value.map((e) => "${e['title']}: ${e['content']}").join('\n');
              await Clipboard.setData(ClipboardData(text: text));
              if (context.mounted) ToastMessage.show(context.l10n.success);
            },
          ),
        ]),
      ),
    );
  }
}
