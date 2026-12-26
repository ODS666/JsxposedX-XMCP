import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:JsxposedX/common/pages/toast.dart';
import 'package:JsxposedX/core/extensions/context_extensions.dart';
import 'package:JsxposedX/features/home/presentation/widgets/connection_panel.dart';
import 'package:JsxposedX/core/transport/jsxposed_protocol.dart';
import 'package:JsxposedX/core/utils/url_helper.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_hooks/flutter_hooks.dart';
import 'package:flutter_screenutil/flutter_screenutil.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';

/// MCP 接入指南页。
///
/// HTTP 统计近期活动，WebSocket 统计打开的连接，FRP 单独展示。
class McpGuidePage extends HookConsumerWidget {
  const McpGuidePage({super.key});

  static const _tokenPath = '/data/local/tmp/jsx.token';

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final ips = useState<List<String>>(const []);
    final selectedIp = useState<String?>(null);
    final token = useState<String?>('');
    final showToken = useState(false);
    // 内网穿透状态：null = 还没读到
    final tunnel = useState<Map<String, dynamic>?>(null);
    final downloading = useState(false);
    final revision = useRef(0);
    final refreshing = useState(true);
    final changing = useState(false);

    Future<void> refresh() async {
      if (!context.mounted) return;
      final current = ++revision.value;
      refreshing.value = true;
      final next = await _tunnelCall(
        {'action': 'status'},
        timeout: const Duration(seconds: 15),
      );
      if (context.mounted && current == revision.value) {
        tunnel.value = next ?? {'error': 'NO_RESPONSE'};
        refreshing.value = false;
      }
    }

    final addressRequest = useRef(0);
    final tokenRequest = useRef(0);
    final readingToken = useState(true);
    final scanning = useState(true);

    Future<void> scanAddresses() async {
      final request = ++addressRequest.value;
      scanning.value = true;
      final next = await _localIps();
      if (!context.mounted || request != addressRequest.value) return;
      if (!next.contains(selectedIp.value)) {
        selectedIp.value = next.isEmpty ? null : next.first;
      }
      ips.value = next;
      scanning.value = false;
    }

    Future<void> readToken() async {
      final request = ++tokenRequest.value;
      showToken.value = false;
      readingToken.value = true;
      final next = await _readToken();
      if (!context.mounted || request != tokenRequest.value) return;
      token.value = next;
      readingToken.value = false;
    }

    useEffect(() {
      unawaited(scanAddresses());
      unawaited(readToken());
      unawaited(refresh());
      final lifecycle = AppLifecycleListener(
        onInactive: () => showToken.value = false,
        onResume: () {
          unawaited(scanAddresses());
          if (!refreshing.value && !changing.value) unawaited(refresh());
        },
      );
      return lifecycle.dispose;
    }, const []);

    final host = selectedIp.value ?? '127.0.0.1';
    final wsUrl = 'ws://$host:$jsxposedWebSocketPort';
    final ipList = ips.value;

    // HTTP 直连：客户端只填一个 URL，不需要电脑上跑任何脚本
    final httpUrl = 'http://$host:$jsxposedWebSocketPort/mcp';
    final variants = <_ConnVariant>[
      if (ipList.isNotEmpty)
        _ConnVariant(
          label: '局域网 HTTP',
          url: httpUrl,
          json: _buildHttpConfigJson(httpUrl),
        ),
      _ConnVariant(
        label: 'USB 转发',
        url: 'http://127.0.0.1:8765/mcp',
        json: _buildHttpConfigJson('http://127.0.0.1:8765/mcp'),
      ),
      if (!readingToken.value && (token.value ?? '').isNotEmpty)
        _ConnVariant(
          label: ipList.isEmpty ? 'USB 带鉴权' : '带鉴权',
          sensitive: true,
          url: httpUrl,
          json: _buildHttpConfigJson(httpUrl, tokenValue: token.value),
        ),
    ];

    return Scaffold(
      appBar: AppBar(
        centerTitle: true,
        title: const Text('MCP 接入'),
        actions: [
          IconButton(
            tooltip: '重新检测网络地址',
            onPressed: scanning.value ? null : scanAddresses,
            icon: const Icon(Icons.refresh_rounded),
          ),
        ],
      ),
      body: ListView(
        padding: EdgeInsets.fromLTRB(16.w, 12.h, 16.w, 32.h),
        children: [
          const ConnectionPanel(),
          Padding(
            padding: const EdgeInsets.fromLTRB(4, 10, 4, 16),
            child: Text(
              '统计包含局域网、USB 和穿透。未回传会话 ID 时按来源估算，不代表设备数。',
              style: TextStyle(fontSize: 12, height: 1.5, color: context.colorScheme.onSurfaceVariant),
            ),
          ),
          _SectionCard(
            title: '连接地址',
            icon: Icons.link_rounded,
            open: true,
            subtitle: scanning.value
                ? '正在检测网络地址…'
                : (ipList.isEmpty ? '未找到局域网地址，仅显示 USB 转发地址' : '点击右侧图标复制地址'),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                if (scanning.value) const LinearProgressIndicator(),
                if (ipList.length > 1) ...[
                  DropdownButtonFormField<String>(
                    key: ValueKey(ipList.join(',')),
                    value: selectedIp.value,
                    decoration: const InputDecoration(
                      labelText: '网卡地址',
                      isDense: true,
                      border: OutlineInputBorder(),
                    ),
                    items: [
                      for (final ip in ipList)
                        DropdownMenuItem(value: ip, child: Text(ip)),
                    ],
                    onChanged: (v) => selectedIp.value = v,
                  ),
                  SizedBox(height: 12.h),
                ],
                // MCP 主入口：HTTP（客户端只填这个）
                if (!scanning.value) ...[
                  _CopyRow(label: 'MCP (HTTP)', value: httpUrl),
                  SizedBox(height: 8.h),
                  _CopyRow(label: 'WebSocket', value: wsUrl),
                ],
                if (!scanning.value && ipList.isEmpty) ...[
                  SizedBox(height: 10.h),
                  Text(
                    '没有取到局域网地址，请确认已连 WiFi。也可用 USB 转发：\n'
                    'adb forward tcp:$jsxposedWebSocketPort tcp:$jsxposedWebSocketPort\n'
                    '然后用 ws://127.0.0.1:$jsxposedWebSocketPort',
                    style: TextStyle(
                      fontSize: 12.sp,
                      height: 1.5,
                      color: context.theme.hintColor,
                    ),
                  ),
                ],
              ],
            ),
          ),
          SizedBox(height: 14.h),
          _SectionCard(
            title: '内网穿透',
            icon: Icons.public_rounded,
            subtitle: _tunnelSummary(tunnel.value),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                // 隧道状态通过原生通道读取，不计入 HTTP 会话。
                _StatusRow(
                  ok: tunnel.value?['connected'] == true,
                  text: '状态来自 frpc 日志，不代表已有客户端。请勿将未鉴权服务暴露到公网。',
                ),
                SizedBox(height: 8.h),
                Wrap(
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    TextButton.icon(
                      onPressed: refreshing.value || changing.value ? null : refresh,
                      icon: Icon(Icons.refresh_rounded, size: 15.sp),
                      label: Text(refreshing.value ? '刷新中…' : '刷新',
                          style: TextStyle(fontSize: 12.sp)),
                      style: TextButton.styleFrom(
                        visualDensity: VisualDensity.compact,
                      ),
                    ),
                    if (tunnel.value?['binaryInstalled'] == true) ...[
                      SizedBox(width: 6.w),
                      TextButton.icon(
                        onPressed: changing.value || refreshing.value
                            ? null
                            : () async {
                                if (changing.value || refreshing.value) return;
                                changing.value = true;
                                try {
                                  await _tunnelAction(
                                    tunnel.value?['running'] == true ? 'stop' : 'start',
                                  );
                                  if (context.mounted) await refresh();
                                } finally {
                                  if (context.mounted) changing.value = false;
                                }
                              },
                        icon: Icon(
                          tunnel.value?['running'] == true
                              ? Icons.stop_rounded
                              : Icons.play_arrow_rounded,
                          size: 15.sp,
                        ),
                        label: Text(
                          tunnel.value?['running'] == true ? '停止' : '启动',
                          style: TextStyle(fontSize: 12.sp),
                        ),
                        style: TextButton.styleFrom(
                          visualDensity: VisualDensity.compact,
                        ),
                      ),
                    ],
                  ],
                ),
                SizedBox(height: 8.h),
                Text(
                  '1. 打开 panel.chmlfrp.net → 隧道管理 → 添加隧道',
                  style: TextStyle(fontSize: 12.5.sp, height: 1.6),
                ),
                Text(
                  '2. 类型 TCP，本地 IP 127.0.0.1，内网端口 8765',
                  style: TextStyle(fontSize: 12.5.sp, height: 1.6),
                ),
                Text(
                  '3. 生成配置文件，把内容粘到下面的模板里保存',
                  style: TextStyle(fontSize: 12.5.sp, height: 1.6),
                ),
                SizedBox(height: 10.h),
                _CodeBlock(code: _tunnelTemplate),
                SizedBox(height: 10.h),
                // frpc 二进制状态 + 一键下载
                if (tunnel.value?['binaryInstalled'] == false)
                  Container(
                    margin: EdgeInsets.only(bottom: 10.h),
                    padding: EdgeInsets.all(10.w),
                    decoration: BoxDecoration(
                      color: context.colorScheme.errorContainer.withValues(alpha: 0.35),
                      borderRadius: BorderRadius.circular(10.r),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            Icon(Icons.warning_amber_rounded,
                                size: 16.sp, color: context.colorScheme.error),
                            SizedBox(width: 6.w),
                            Expanded(
                              child: Text(
                                '缺少 frpc 二进制（内网穿透必需）',
                                style: TextStyle(
                                  fontSize: 12.sp,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                            ),
                          ],
                        ),
                        SizedBox(height: 8.h),
                        Row(
                          children: [
                            FilledButton.icon(
                              onPressed: downloading.value
                                  ? null
                                  : () => _downloadFrpc(context, refresh, downloading),
                              icon: downloading.value
                                  ? SizedBox(
                                      width: 13.w,
                                      height: 13.w,
                                      child: CircularProgressIndicator(
                                        strokeWidth: 2,
                                        color: context.colorScheme.onPrimary,
                                      ),
                                    )
                                  : Icon(Icons.download_rounded, size: 15.sp),
                              label: Text(
                                downloading.value ? '下载中…' : '下载 frpc',
                                style: TextStyle(fontSize: 12.sp),
                              ),
                              style: FilledButton.styleFrom(
                                visualDensity: VisualDensity.compact,
                              ),
                            ),
                            SizedBox(width: 8.w),
                            Text(
                              '约 6MB，来自本项目 Release',
                              style: TextStyle(
                                fontSize: 10.5.sp,
                                color: context.theme.hintColor,
                              ),
                            ),
                          ],
                        ),
                      ],
                    ),
                  ),
                Wrap(
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    FilledButton.icon(
                      onPressed: () => _importTunnelConfig(context, refresh),
                      icon: Icon(Icons.file_upload_outlined, size: 15.sp),
                      label: Text('导入配置', style: TextStyle(fontSize: 12.sp)),
                      style: FilledButton.styleFrom(
                        visualDensity: VisualDensity.compact,
                      ),
                    ),
                    SizedBox(width: 8.w),
                    FilledButton.tonalIcon(
                      onPressed: () => _copyText(context, _tunnelTemplate, '模板已复制'),
                      icon: Icon(Icons.copy_rounded, size: 15.sp),
                      label: Text('模板', style: TextStyle(fontSize: 12.sp)),
                      style: FilledButton.styleFrom(
                        visualDensity: VisualDensity.compact,
                      ),
                    ),
                    SizedBox(width: 8.w),
                    OutlinedButton.icon(
                      onPressed: () {
                        UrlHelper.openUrlInBrowser(
                          url: 'https://panel.chmlfrp.net/tunnel/list',
                        );
                      },
                      icon: Icon(Icons.open_in_new, size: 15.sp),
                      label: Text('打开面板', style: TextStyle(fontSize: 12.sp)),
                      style: OutlinedButton.styleFrom(
                        visualDensity: VisualDensity.compact,
                      ),
                    ),
                  ],
                ),
                SizedBox(height: 10.h),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  value: tunnel.value?['autoStart'] != false,
                  onChanged: (v) async {
                    await _tunnelCall({
                      'action': 'setAutoStart',
                      'enabled': v,
                    });
                    await refresh();
                  },
                  title: Text(
                    '启动时自动连接',
                    style: TextStyle(fontSize: 13.sp),
                  ),
                  subtitle: Text(
                    '下次服务启动时生效，不会立即连接',
                    style: TextStyle(fontSize: 11.sp),
                  ),
                ),
                Text(
                  '需要把 frpc 二进制推到 /data/local/tmp/jsx-frpc/frpc 并 chmod 755，'
                  '然后才能启动。',
                  style: TextStyle(
                    fontSize: 11.sp,
                    height: 1.5,
                    color: context.theme.hintColor,
                  ),
                ),
              ],
            ),
          ),
          SizedBox(height: 14.h),
          _SectionCard(
            title: '鉴权令牌',
            icon: Icons.lock_outline_rounded,
            onExpansionChanged: (expanded) {
              if (!expanded) showToken.value = false;
            },
            subtitle: readingToken.value ? '正在读取…'
                : token.value == null ? '无法读取令牌，请检查权限'
                : token.value!.isEmpty ? '未读到令牌，请勿开放公网访问' : '已读取令牌文件，服务状态待确认',
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                _StatusRow(
                  ok: !readingToken.value && (token.value ?? '').isNotEmpty,
                  text: readingToken.value ? '正在读取…' : token.value == null
                      ? '无法读取令牌，请检查权限'
                      : token.value!.isEmpty
                          ? '未读到令牌，请勿开放公网访问'
                          : '已读取令牌文件，服务重启后生效',
                ),
                SizedBox(height: 12.h),
                if ((token.value ?? '').isNotEmpty)
                  _CopyRow(
                    label: 'Token',
                    value: showToken.value ? token.value! : '•' * 16,
                    trailing: IconButton(
                      icon: Icon(
                        showToken.value
                            ? Icons.visibility_off_rounded
                            : Icons.visibility_rounded,
                        size: 18.sp,
                      ),
                      tooltip: showToken.value ? '隐藏令牌' : '显示令牌',
                      onPressed: readingToken.value ? null : () => showToken.value = !showToken.value,
                    ),
                  ),
                SizedBox(height: 10.h),
                Text(
                  '设置方式（需 root）：\n'
                  'echo 你的随机串 > $_tokenPath\n'
                  '修改后需重启服务。刷新只检查文件，不验证服务是否已启用鉴权。',
                  style: TextStyle(
                    fontSize: 12.sp,
                    height: 1.6,
                    color: context.theme.hintColor,
                  ),
                ),
                SizedBox(height: 10.h),
                Wrap(
                  crossAxisAlignment: WrapCrossAlignment.center,
                  children: [
                    OutlinedButton.icon(
                      onPressed: readingToken.value ? null : () async {
                        await readToken();
                        if (!context.mounted) return;
                        final v = token.value;
                        ToastMessage.show(
                          v == null ? '读取失败' : (v.isEmpty ? '未读到令牌' : '已刷新'),
                        );
                      },
                      icon: const Icon(Icons.refresh_rounded, size: 16),
                      label: const Text('刷新'),
                    ),
                    SizedBox(width: 8.w),
                    TextButton.icon(
                      onPressed: () => _copyText(context, _tokenPath, '路径已复制'),
                      icon: const Icon(Icons.copy_rounded, size: 16),
                      label: const Text('复制路径'),
                    ),
                  ],
                ),
              ],
            ),
          ),
          SizedBox(height: 14.h),
          _SectionCard(
            title: '一键复制配置',
            icon: Icons.content_copy_rounded,
            subtitle: 'HTTP 直连，客户端只填 URL，无需电脑端脚本',
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                _StatusRow(
                  ok: true,
                  text: '已生成 ${variants.length} 种连接方式',
                ),
                SizedBox(height: 12.h),
                for (final v in variants)
                  Padding(
                    padding: EdgeInsets.only(bottom: 8.h),
                    child: Row(
                      children: [
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(
                                v.label,
                                style: TextStyle(
                                  fontSize: 13.sp,
                                  fontWeight: FontWeight.w600,
                                ),
                              ),
                              SizedBox(height: 2.h),
                              Text(
                                v.url,
                                style: TextStyle(
                                  fontSize: 11.sp,
                                  fontFamily: 'monospace',
                                  color: context.theme.hintColor,
                                ),
                              ),
                            ],
                          ),
                        ),
                        FilledButton.tonalIcon(
                          onPressed: scanning.value ? null : () async {
                            if (v.sensitive) {
                              final confirm = await showDialog<bool>(
                                context: context,
                                builder: (dialog) => AlertDialog(
                                  title: const Text('复制含令牌的配置？'),
                                  content: const Text('明文令牌会进入系统剪贴板，可能同步到其他设备。'),
                                  actions: [
                                    TextButton(onPressed: () => Navigator.pop(dialog, false),
                                        child: const Text('取消')),
                                    FilledButton(onPressed: () => Navigator.pop(dialog, true),
                                        child: const Text('仍然复制')),
                                  ],
                                ),
                              );
                              if (!context.mounted || confirm != true) return;
                            }
                            await _copyText(context, v.json, '配置已复制');
                          },
                          icon: Icon(Icons.copy_rounded, size: 15.sp),
                          label: Text('复制', style: TextStyle(fontSize: 12.sp)),
                          style: FilledButton.styleFrom(
                            visualDensity: VisualDensity.compact,
                          ),
                        ),
                      ],
                    ),
                  ),
                SizedBox(height: 6.h),
                Container(
                  padding: EdgeInsets.all(10.w),
                  decoration: BoxDecoration(
                    color: context.colorScheme.primary.withValues(alpha: 0.07),
                    borderRadius: BorderRadius.circular(10.r),
                  ),
                  child: Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Icon(
                        Icons.tips_and_updates_rounded,
                        size: 16.sp,
                        color: context.colorScheme.primary,
                      ),
                      SizedBox(width: 8.w),
                      Expanded(
                        child: Text(
                          'USB 转发需先执行 adb forward tcp:8765 tcp:8765。'
                          '带鉴权的配置含明文令牌，请勿分享剪贴板内容。',
                          style: TextStyle(fontSize: 11.5.sp, height: 1.5),
                        ),
                      ),
                    ],
                  ),
                ),
                SizedBox(height: 10.h),
                _CodeBlock(code: variants.first.json),
              ],
            ),
          ),
          SizedBox(height: 14.h),
          _SectionCard(
            title: '可用工具',
            icon: Icons.grid_view_rounded,
            subtitle: '共 ${_tools.length} 个',
            child: const _ToolList(_tools),
          ),
          SizedBox(height: 14.h),
          _SectionCard(
            title: '协议方法',
            icon: Icons.code_rounded,
            subtitle: 'PC 端直接发 JSON 也能用',
            child: _CodeBlock(
              code: '{"type":"request","id":"r1","version":"1.0",\n'
                  ' "method":"script.push",\n'
                  ' "params":{"packageName":"com.example",\n'
                  '           "name":"hook.js","content":"..."}}',
            ),
          ),
        ],
      ),
    );
  }

  static const List<(String, String)> _tools = [
    ('jsx_ping', '连通性检查，返回设备信息'),
    ('jsx_capabilities', 'xposed / root / shell 能力位'),
    ('jsx_api_manual', '读内置 JsXposedX API 手册（写脚本前必查）'),
    ('jsx_projects', '已添加的应用列表'),
    ('jsx_scripts', '脚本列表与启停状态'),
    ('jsx_script_read', '读脚本源码'),
    ('jsx_script_write', '写脚本（不启用）'),
    ('jsx_script_push', '写 + 启用 + 重建快照'),
    ('jsx_script_toggle', '启用 / 停用脚本'),
    ('jsx_script_delete', '删除脚本'),
    ('jsx_run', '拉起目标应用'),
    ('jsx_app_restart', '强制重启目标应用'),
    ('jsx_manifest', 'APK Manifest：权限、组件、SDK'),
    ('jsx_apk_files', 'APK 内文件/目录'),
    ('jsx_apk_packages', 'dex 里的包名'),
    ('jsx_apk_classes', '包下的类列表'),
    ('jsx_apk_search', '按关键字搜类名'),
    ('jsx_smali', '取类的 Smali 字节码'),
    ('jsx_decompile', 'jadx 反编译成 Java'),
    ('jsx_so_crash_report', '脱敏崩溃栈分析、核对 SO Build ID'),
    ('jsx_so_info', 'SO 的 ELF 头信息'),
    ('jsx_so_symbols', 'SO 导出/导入符号'),
    ('jsx_so_strings', 'SO 字符串提取'),
    ('jsx_so_jni', 'SO 的 JNI 函数'),
    ('jsx_screenshot', '截屏（需 root）'),
    ('jsx_shell', 'root / shell 执行命令'),
    ('jsx_console', '控制台 logcat 采集控制'),
    ('jsx_logs', '旧版日志（需旧会话 ID）'),
    ('jsx_scope', 'LSPosed 作用域增删查'),
    ('jsx_hook_status', '注入状态汇总'),
    ('jsx_mcp_config', '生成可粘贴的 MCP 客户端配置'),
    ('jsx_tunnel', '内网穿透：状态/模板/保存/启停'),
    ('jsx_diagnose', '状态查询别名，同 jsx_hook_status'),
  ];

  String _tunnelSummary(Map<String, dynamic>? state) {
    if (state == null) return '读取中…';
    if (state['error'] != null) return '状态读取失败，请刷新重试';
    if (state['connected'] == true) return '日志显示隧道已建立${_addrSuffix(state)}';
    if (state['running'] == true) return 'frpc 运行中，暂未确认隧道建立';
    return state['configSaved'] == true ? '配置已保存，未启动' : '未配置';
  }

  String _buildHttpConfigJson(String url, {String? tokenValue}) {
    return const JsonEncoder.withIndent('  ').convert({
      'mcpServers': {
        'jsxposedx': {
          'type': 'streamable-http',
          'url': url,
          if (tokenValue != null && tokenValue.isNotEmpty)
            'headers': {'Authorization': 'Bearer $tokenValue'},
        },
      },
    });
  }

  /// frpc 配置模板（TOML，frp v0.52+；ChmlFrp 面板给的就是这个格式）
  static const String _tunnelTemplate = """serverAddr = "你的节点地址"
serverPort = 7200
user = "你的用户ID"
dnsServer = "223.6.6.6"

[auth]
method = "token"
token = "你的令牌"

[transport]
tcpMux = true
protocol = "tcp"
tls.enable = false

[[proxies]]
name = "jsxposedx-mcp"
type = "tcp"
localIP = "127.0.0.1"
localPort = 8765
remotePort = 你的外网端口

[proxies.transport]
useEncryption = false
useCompression = false""";

  /// 原生通道：直连 Kotlin，不走网络栈
  static const _tunnelChannel = MethodChannel('com.jsxposed.xmcp/tunnel');

  Future<void> _tunnelAction(String action) async {
    final response = await _tunnelCall({'action': action});
    if (response == null || response['error'] != null ||
        (action == 'start' && response['started'] == false)) {
      ToastMessage.show('操作未成功，请检查配置和服务状态');
    }
  }


  /// 下载 frpc 并安装到 /data/local/tmp/jsx-frpc/frpc
  Future<void> _downloadFrpc(
    BuildContext context,
    Future<void> Function() refresh,
    ValueNotifier<bool> busy,
  ) async {
    if (busy.value) return;
    busy.value = true;
    ToastMessage.show('开始下载 frpc（约 6MB）…');
    try {
      // 下载 6MB + 解压 + 分块推 root 目录，慢的话要一两分钟
      final r = await _tunnelCall(
        {'action': 'installFrpc'},
        timeout: const Duration(minutes: 5),
      );
      if (r == null) {
        ToastMessage.show('下载失败：服务未响应');
        return;
      }
      if (r['installed'] == true) {
        ToastMessage.show('frpc 已安装');
        await refresh();
      } else {
        final reason = r['reason'] ?? 'UNKNOWN';
        ToastMessage.show('安装失败：$reason');
      }
    } finally {
      if (context.mounted) busy.value = false;
    }
  }

  /// 通用隧道调用：action + 额外参数
  Future<Map<String, dynamic>?> _tunnelCall(
    Map<String, dynamic> args, {
    Duration timeout = const Duration(minutes: 5),
  }) async {
    try {
      final action = args['action'] as String? ?? 'status';
      // 方法名与原生侧对齐
      final method = switch (action) {
        'installFrpc' => 'installFrpc',
        'checkFrpc' => 'checkFrpc',
        'import' => 'importConfig',
        'read' => 'readConfig',
        'template' => 'template',
        'start' => 'start',
        'stop' => 'stop',
        'setAutoStart' => 'setAutoStart',
        _ => 'status',
      };

      final raw = await _tunnelChannel
          .invokeMethod<String>(method, args)
          .timeout(timeout);
      if (raw == null || raw.isEmpty) return null;
      return jsonDecode(raw) as Map<String, dynamic>;
    } on PlatformException catch (e) {
      // 把原生异常转成可读结果，不再静默 null
      return {'error': '${e.code}: ${e.message}'};
    } on TimeoutException {
      return {'error': 'TIMEOUT', 'reason': 'TIMEOUT'};
    } catch (e) {
      return {'error': e.toString()};
    }
  }

  /// 导入配置：从剪贴板读，弹确认后写入
  Future<void> _importTunnelConfig(
    BuildContext context,
    Future<void> Function() refresh,
  ) async {
    final data = await Clipboard.getData(Clipboard.kTextPlain);
    final text = data?.text?.trim() ?? '';
    if (text.isEmpty) {
      ToastMessage.show('剪贴板是空的，先把面板生成的配置复制过来');
      return;
    }
    // 粗校验：TOML 要有 [[proxies]] 或 serverAddr
    final looksValid = text.contains('[[proxies]]') ||
        text.contains('serverAddr') ||
        text.contains('[common]');
    if (!looksValid) {
      ToastMessage.show('这段内容不像 frpc 配置，检查是否复制完整');
      return;
    }

    if (!context.mounted) return;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (dialog) => AlertDialog(
        title: const Text('导入隧道配置？'),
        content: const Text('将覆盖已有配置。若开启自动连接，导入后可能立即启动隧道。请确认配置来源可信且服务已启用鉴权。'),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(dialog, false),
            child: const Text('取消'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(dialog, true),
            child: const Text('确认导入'),
          ),
        ],
      ),
    );
    if (confirmed != true || !context.mounted) return;
    final r = await _tunnelCall({'action': 'import', 'content': text});
    if (r == null || r['saved'] != true) {
      ToastMessage.show('导入失败，请检查格式与写入权限');
      return;
    }
    final endpoint = r['endpoint'] as String?;
    final started = (r['startResult'] as Map?)?['started'] == true;
    ToastMessage.show(
      endpoint != null
          ? '已导入${started ? "并启动" : ""}：$endpoint'
          : '已导入配置',
    );
    await refresh();
  }

  static String _addrSuffix(Map<String, dynamic> t) {
    final addrs = (t['addresses'] as List?)?.whereType<String>().toList() ?? [];
    return addrs.isEmpty ? '' : '  ${addrs.first}';
  }

  Future<String?> _readToken() async {
    try {
      final f = File(_tokenPath);
      if (!await f.exists()) return '';
      final p = await Process.run('su', ['-c', 'cat $_tokenPath']);
      if (p.exitCode != 0) return null;
      final v = (p.stdout as String).trim();
      return v;
    } catch (_) {
      return null;
    }
  }

  /// 取所有非回环 IPv4，优先 192.168 / 10. / 172.
  /// 注意 NetworkInterface.list() 是异步的（返回 Future）。
  static Future<List<String>> _localIps() async {
    final addresses = <String>{};
    try {
      final nifs = await NetworkInterface.list(
        type: InternetAddressType.IPv4,
        includeLoopback: false,
      );
      for (final nif in nifs) {
        for (final a in nif.addresses) {
          if (a.isLoopback) continue;
          addresses.add(a.address);
        }
      }
    } catch (_) {}
    int rank(String ip) {
      if (ip.startsWith('192.168.')) return 0;
      if (ip.startsWith('10.')) return 1;
      if (ip.startsWith('172.')) {
        final second = int.tryParse(ip.split('.')[1]) ?? 0;
        if (second >= 16 && second <= 31) return 2;
      }
      return 3;
    }
    final out = addresses.toList();
    out.sort((a, b) {
      final diff = rank(a).compareTo(rank(b));
      return diff == 0 ? a.compareTo(b) : diff;
    });
    return out;
  }
}

class _ToolList extends HookWidget {
  const _ToolList(this.tools);
  final List<(String, String)> tools;

  @override
  Widget build(BuildContext context) {
    final input = useTextEditingController();
    final query = useState('');
    final matches = tools.where((item) =>
        item.$1.toLowerCase().contains(query.value) ||
        item.$2.toLowerCase().contains(query.value)).toList();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        TextField(
          controller: input,
          onChanged: (text) => query.value = text.trim().toLowerCase(),
          decoration: InputDecoration(
            labelText: '搜索工具名或说明',
            prefixIcon: const Icon(Icons.search),
            suffixIcon: query.value.isEmpty ? null : IconButton(
              tooltip: '清空搜索',
              onPressed: () {
                input.clear();
                query.value = '';
              },
              icon: const Icon(Icons.close),
            ),
          ),
        ),
        if (matches.isEmpty)
          const Padding(
            padding: EdgeInsets.symmetric(vertical: 20),
            child: Text('没有匹配的工具，试试其他关键词。'),
          ),
        for (final item in matches)
          ListTile(
            contentPadding: EdgeInsets.zero,
            title: Text(item.$1, style: const TextStyle(fontFamily: 'monospace', fontSize: 14)),
            subtitle: Text(item.$2),
            trailing: IconButton(
              tooltip: '复制工具名',
              icon: const Icon(Icons.copy_rounded, size: 18),
              onPressed: () => _copyText(context, item.$1, '工具名已复制'),
            ),
          ),
      ],
    );
  }
}

Future<void> _copyText(BuildContext context, String text, String message) async {
  try {
    await Clipboard.setData(ClipboardData(text: text));
    if (context.mounted) ToastMessage.show(message);
  } on PlatformException {
    if (context.mounted) ToastMessage.show('复制失败，请检查剪贴板权限');
  }
}

class _SectionCard extends StatelessWidget {
  const _SectionCard({
    required this.title,
    required this.icon,
    this.open = false,
    this.onExpansionChanged,
    this.subtitle,
    required this.child,
  });

  final String title;
  final IconData icon;
  final bool open;
  final ValueChanged<bool>? onExpansionChanged;
  final String? subtitle;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    final cs = context.colorScheme;
    return Material(
      color: cs.surfaceContainerLowest,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(16),
        side: BorderSide(color: cs.outlineVariant.withValues(alpha: .55)),
      ),
      child: ExpansionTile(
        key: PageStorageKey<String>('mcp/$title'),
        initiallyExpanded: open,
        onExpansionChanged: onExpansionChanged,
        shape: const Border(),
        collapsedShape: const Border(),
        childrenPadding: const EdgeInsets.fromLTRB(16, 4, 16, 16),
        leading: Icon(icon, color: context.isDark
            ? const Color(0xFF84F4CF) : const Color(0xFF006B57)),
        title: Text(title, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w700)),
        subtitle: subtitle == null ? null : Text(subtitle!,
            style: TextStyle(fontSize: 12, height: 1.5, color: cs.onSurfaceVariant)),
        children: [child],
      ),
    );
  }
}

class _StatusRow extends StatelessWidget {
  const _StatusRow({required this.ok, required this.text});

  final bool ok;
  final String text;

  @override
  Widget build(BuildContext context) {
    final color = ok ? const Color(0xFF38B26D) : context.theme.hintColor;
    return Row(
      children: [
        Container(
          width: 8.w,
          height: 8.w,
          decoration: BoxDecoration(color: color, shape: BoxShape.circle),
        ),
        SizedBox(width: 8.w),
        Expanded(
          child: Text(text, style: TextStyle(fontSize: 12.5.sp, color: color)),
        ),
      ],
    );
  }
}

class _CopyRow extends StatelessWidget {
  const _CopyRow({required this.label, required this.value, this.trailing});

  final String label;
  final String value;
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    final cs = context.colorScheme;
    return Container(
      padding: EdgeInsets.symmetric(horizontal: 10.w, vertical: 8.h),
      decoration: BoxDecoration(
        color: cs.surface.withValues(alpha: 0.7),
        borderRadius: BorderRadius.circular(10.r),
        border: Border.all(color: cs.outlineVariant.withValues(alpha: 0.4)),
      ),
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(label, style: TextStyle(fontSize: 11, color: cs.onSurfaceVariant)),
                const SizedBox(height: 3),
                SelectableText(value, style: const TextStyle(
                    fontSize: 12, fontFamily: 'monospace', height: 1.4)),
              ],
            ),
          ),
          trailing ??
              IconButton(
                tooltip: '复制 $label',
                icon: const Icon(Icons.copy_rounded, size: 19),
                onPressed: () async {
                  try {
                    await Clipboard.setData(ClipboardData(text: value));
                    if (context.mounted) ToastMessage.show('已复制');
                  } on PlatformException {
                    if (context.mounted) ToastMessage.show('复制失败，请长按地址手动复制');
                  }
                },
              ),
        ],
      ),
    );
  }
}

class _CodeBlock extends StatelessWidget {
  const _CodeBlock({required this.code});

  final String code;

  @override
  Widget build(BuildContext context) {
    final cs = context.colorScheme;
    return Container(
      width: double.infinity,
      padding: EdgeInsets.all(10.w),
      decoration: BoxDecoration(
        color: cs.surfaceContainerHighest.withValues(alpha: 0.22),
        borderRadius: BorderRadius.circular(10.r),
      ),
      child: SelectableText(
        code,
        style: TextStyle(
          fontSize: 11.5.sp,
          fontFamily: 'monospace',
          height: 1.55,
        ),
      ),
    );
  }
}

class _ConnVariant {
  const _ConnVariant({
    required this.label,
    required this.url,
    required this.json,
    this.sensitive = false,
  });

  final String label;
  final String url;
  final String json;
  final bool sensitive;
}
