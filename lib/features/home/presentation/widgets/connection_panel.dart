import 'package:JsxposedX/core/transport/android_desktop_bridge_server.dart';
import 'package:flutter/material.dart';

/// HTTP activity and open WebSockets are separate measurements.
class ConnectionPanel extends StatelessWidget {
  const ConnectionPanel({super.key, this.onOpen});

  final VoidCallback? onOpen;
  static const _mint = Color(0xFF84F4CF);

  @override
  Widget build(BuildContext context) {
    final zh = Localizations.localeOf(context).languageCode == 'zh';
    return ValueListenableBuilder(
      valueListenable: AndroidDesktopBridgeServer.instance.activity,
      builder: (context, counts, _) {
        final live = counts.ws > 0;
        final recent = counts.http > 0;
        final status = live
            ? (zh ? '在线' : 'Online')
            : recent
                ? (zh ? '近期活跃' : 'Recent')
                : (zh ? '暂无活动' : 'Idle');
        final http = _Metric(counts.http, 'HTTP', zh ? '近 2 分钟活跃' : 'Last 2 min');
        final ws = _Metric(counts.ws, 'WebSocket', zh ? '当前连接' : 'Connected');
        return Material(
          color: const Color(0xFF102A33),
          borderRadius: BorderRadius.circular(16),
          clipBehavior: Clip.antiAlias,
          child: InkWell(
            onTap: onOpen,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 19),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Wrap(
                    alignment: WrapAlignment.spaceBetween,
                    crossAxisAlignment: WrapCrossAlignment.center,
                    spacing: 8,
                    runSpacing: 4,
                    children: [
                      Wrap(
                        spacing: 10,
                        crossAxisAlignment: WrapCrossAlignment.center,
                        children: [
                          Text(zh ? 'MCP 连接' : 'MCP',
                              style: const TextStyle(color: Colors.white,
                                  fontSize: 17, height: 1.3, fontWeight: FontWeight.w700)),
                          Semantics(
                            liveRegion: true,
                            child: Text('●  $status', style: TextStyle(
                                color: live || recent ? _mint : Colors.white70,
                                fontSize: 12, fontWeight: FontWeight.w500)),
                          ),
                        ],
                      ),
                      if (onOpen != null)
                        Wrap(
                          spacing: 4,
                          crossAxisAlignment: WrapCrossAlignment.center,
                          children: [
                            Text(zh ? '接入与配置' : 'Settings',
                                style: const TextStyle(color: _mint, fontSize: 13)),
                            const Icon(Icons.chevron_right_rounded, color: _mint, size: 18),
                          ],
                        ),
                    ],
                  ),
                  const Divider(height: 30, thickness: 1, color: Colors.white24),
                  LayoutBuilder(
                    builder: (context, box) {
                      final scale = MediaQuery.textScalerOf(context).scale(13) / 13;
                      final digits = counts.http >= 10 || counts.ws >= 10;
                      if (box.maxWidth < (digits ? 300 : 264) * scale ||
                          counts.http > 99 || counts.ws > 99) {
                        return Column(children: [http, const SizedBox(height: 8), ws]);
                      }
                      return Row(children: [
                        Expanded(child: http),
                        const SizedBox(
                          height: 36,
                          child: VerticalDivider(width: 24, color: Colors.white24),
                        ),
                        Expanded(child: ws),
                      ]);
                    },
                  ),
                ],
              ),
            ),
          ),
        );
      },
    );
  }
}

class _Metric extends StatelessWidget {
  const _Metric(this.value, this.title, this.caption);
  final int value;
  final String title;
  final String caption;

  @override
  Widget build(BuildContext context) {
    return Semantics(
      label: '$title, $caption: $value',
      excludeSemantics: true,
      child: Row(children: [
        Text('$value', style: const TextStyle(
            fontSize: 36, height: 1.22, fontWeight: FontWeight.w700, color: Colors.white)),
        const SizedBox(width: 10),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(title, style: const TextStyle(
                  fontSize: 14, height: 1.25, fontWeight: FontWeight.w600, color: Colors.white)),
              const SizedBox(height: 4),
              Text(caption, style: const TextStyle(
                  fontSize: 12, height: 1.3, color: Color(0xFFBCD2D8))),
            ],
          ),
        ),
      ]),
    );
  }
}
