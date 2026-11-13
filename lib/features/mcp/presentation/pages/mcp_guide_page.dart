import 'dart:convert';
import 'dart:io';

import 'package:JsxposedX/common/pages/toast.dart';
import 'package:JsxposedX/core/extensions/context_extensions.dart';
import 'package:JsxposedX/core/transport/android_desktop_bridge_server.dart';
import 'package:JsxposedX/core/transport/jsxposed_protocol.dart';
import 'package:JsxposedX/core/utils/url_helper.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_hooks/flutter_hooks.dart';
import 'package:flutter_screenutil/flutter_screenutil.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';

/// MCP 接入指南页。
///
/// 设备端的 WebSocket 桥（8765）就是 MCP 的传输层；电脑端跑一个
/// 转接进程把 stdio 上的 MCP 请求翻译成这套协议。这里把 agent 需要
/// 的几项信息（局域网地址、端口、鉴权 token、可用工具）直接摊在 UI 上，
/// 不用再去翻日志。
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

    useEffect(() {
      var alive = true;
      _localIps().then((v) {
        if (!alive) return;
        ips.value = v;
        selectedIp.value = v.isEmpty ? null : v.first;
      });
      _readToken().then((v) {
        if (alive) token.value = v;
      });
      _fetchTunnel().then((v) {
        if (alive) tunnel.value = v;
      });
      return () => alive = false;
    }, const []);

    final host = selectedIp.value ?? '127.0.0.1';
    final wsUrl = 'ws://$host:$jsxposedWebSocketPort';
    final ipList = ips.value;

    // HTTP 直连：客户端只填一个 URL，不需要电脑上跑任何脚本
    final httpUrl = 'http://$host:$jsxposedWebSocketPort/mcp';
    final variants = <_ConnVariant>[
      _ConnVariant(
        label: '局域网 HTTP',
        url: httpUrl,
        json: _buildHttpConfigJson(httpUrl),
      ),
      _ConnVariant(
        label: 'USB 转发',
        url: 'http://127.0.0.1:8765/mcp',
        json: _buildHttpConfigJson(
          'http://127.0.0.1:8765/mcp',
          comment: '先执行 adb forward tcp:8765 tcp:8765',
        ),
      ),
      if ((token.value ?? '').isNotEmpty)
        _ConnVariant(
          label: '带鉴权',
          url: httpUrl,
          json: _buildHttpConfigJson(httpUrl, tokenValue: token.value),
        ),
    ];

    return Scaffold(
      appBar: AppBar(title: const Text('MCP 接入')),
      body: ListView(
        padding: EdgeInsets.fromLTRB(16.w, 12.h, 16.w, 32.h),
        children: [
          _SectionCard(
            title: '连接地址',
            subtitle: '电脑端 agent 用这个地址连手机',
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                ValueListenableBuilder<int>(
                  valueListenable: AndroidDesktopBridgeServer.instance.clientCount,
                  builder: (context, count, _) => _StatusRow(
                    ok: count > 0,
                    text: count > 0 ? '已连接 $count 个客户端' : '暂无客户端连接',
                  ),
                ),
                SizedBox(height: 12.h),
                if (ipList.length > 1) ...[
                  DropdownButtonFormField<String>(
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
                _CopyRow(label: 'MCP (HTTP)', value: 'http://$host:$jsxposedWebSocketPort/mcp'),
                SizedBox(height: 8.h),
                _CopyRow(label: 'WebSocket', value: wsUrl),
                if (ipList.isEmpty) ...[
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
            title: '鉴权令牌',
            subtitle: '可选。设置后所有请求必须带 __token 字段',
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                _StatusRow(
                  ok: (token.value ?? '').isNotEmpty,
                  text: (token.value ?? '').isEmpty ? '未启用（局域网内任何人可连）' : '已启用',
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
                      onPressed: () => showToken.value = !showToken.value,
                    ),
                  ),
                SizedBox(height: 10.h),
                Text(
                  '设置方式（需 root）：\n'
                  'echo 你的随机串 > $_tokenPath\n'
                  '然后电脑端设置 JSX_TOKEN=同样的串',
                  style: TextStyle(
                    fontSize: 12.sp,
                    height: 1.6,
                    color: context.theme.hintColor,
                  ),
                ),
                SizedBox(height: 10.h),
                Row(
                  children: [
                    OutlinedButton.icon(
                      onPressed: () async {
                        final v = await _readToken();
                        if (!context.mounted) return;
                        token.value = v;
                        ToastMessage.show(
                          (v ?? '').isEmpty ? '当前未设置 token' : '已刷新',
                        );
                      },
                      icon: const Icon(Icons.refresh_rounded, size: 16),
                      label: const Text('刷新'),
                    ),
                    SizedBox(width: 8.w),
                    TextButton.icon(
                      onPressed: () {
                        Clipboard.setData(
                          const ClipboardData(text: _tokenPath),
                        );
                        ToastMessage.show('路径已复制');
                      },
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
                          onPressed: () {
                            Clipboard.setData(ClipboardData(text: v.json));
                            ToastMessage.show('已复制 ${v.label} 配置');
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
                          'HTTP 直连：客户端只填 url，电脑上不用装 node、'
                          '不用跑脚本。换 IP 只改 JSON 里这一行。',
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
            title: '内网穿透',
            subtitle: '手机不在同一 WiFi 时，用公网地址连',
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                // 真实状态：页面加载 / 点刷新时请求本机 8765 的 tunnel.status
                _StatusRow(
                  ok: tunnel.value?['connected'] == true,
                  text: tunnel.value == null
                      ? '读取中…'
                      : (tunnel.value!['connected'] == true
                          ? '已连接${_addrSuffix(tunnel.value!)}'
                          : (tunnel.value!['running'] == true
                              ? 'frpc 已启动，但隧道未建立'
                              : (tunnel.value!['configSaved'] == true
                                  ? '配置已保存，未启动'
                                  : '未配置（局域网外无法连接）'))),
                ),
                SizedBox(height: 8.h),
                Row(
                  children: [
                    TextButton.icon(
                      onPressed: () => _refreshTunnel(tunnel),
                      icon: Icon(Icons.refresh_rounded, size: 15.sp),
                      label: Text('刷新', style: TextStyle(fontSize: 12.sp)),
                      style: TextButton.styleFrom(
                        visualDensity: VisualDensity.compact,
                      ),
                    ),
                    if (tunnel.value?['binaryInstalled'] == true) ...[
                      SizedBox(width: 6.w),
                      TextButton.icon(
                        onPressed: () async {
                          await _tunnelAction(
                            tunnel.value?['running'] == true ? 'stop' : 'start',
                          );
                          _refreshTunnel(tunnel);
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
                if (tunnel.value?['binaryInstalled'] != true)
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
                                  : () => _downloadFrpc(tunnel, downloading),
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
                Row(
                  children: [
                    FilledButton.icon(
                      onPressed: () => _importTunnelConfig(tunnel),
                      icon: Icon(Icons.file_upload_outlined, size: 15.sp),
                      label: Text('导入配置', style: TextStyle(fontSize: 12.sp)),
                      style: FilledButton.styleFrom(
                        visualDensity: VisualDensity.compact,
                      ),
                    ),
                    SizedBox(width: 8.w),
                    FilledButton.tonalIcon(
                      onPressed: () {
                        Clipboard.setData(
                          const ClipboardData(text: _tunnelTemplate),
                        );
                        ToastMessage.show('模板已复制');
                      },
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
                    await _refreshTunnel(tunnel);
                    if (v) {
                      await _tunnelCall({'action': 'start'});
                      await _refreshTunnel(tunnel);
                    }
                  },
                  title: Text(
                    '启动时自动连接',
                    style: TextStyle(fontSize: 13.sp),
                  ),
                  subtitle: Text(
                    '打开 App 自动拉起 frpc，无需手动操作',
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
            title: '可用工具',
            subtitle: '共 ${_tools.length} 个',
            child: Column(
              children: [
                for (final t in _tools)
                  Padding(
                    padding: EdgeInsets.symmetric(vertical: 5.h),
                    child: Row(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        SizedBox(
                          width: 176.w,
                          child: Text(
                            t.$1,
                            style: TextStyle(
                              fontSize: 12.sp,
                              fontFamily: 'monospace',
                              fontWeight: FontWeight.w600,
                              color: context.colorScheme.primary,
                            ),
                          ),
                        ),
                        Expanded(
                          child: Text(
                            t.$2,
                            style: TextStyle(fontSize: 12.sp, height: 1.45),
                          ),
                        ),
                      ],
                    ),
                  ),
              ],
            ),
          ),
          SizedBox(height: 14.h),
          _SectionCard(
            title: '协议方法',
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
    ('jsx_projects', '已建项目列表'),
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
    ('jsx_so_info', 'SO 的 ELF 头信息'),
    ('jsx_so_symbols', 'SO 导出/导入符号'),
    ('jsx_so_strings', 'SO 字符串提取'),
    ('jsx_so_jni', 'SO 的 JNI 函数'),
    ('jsx_screenshot', '截屏（需 root）'),
    ('jsx_shell', 'root / shell 执行命令'),
    ('jsx_console', '控制台 logcat 采集控制'),
    ('jsx_logs', '拉历史日志'),
    ('jsx_events', '设备主动推送的事件'),
    ('jsx_scope', 'LSPosed 作用域增删查'),
    ('jsx_hook_status', '注入状态汇总'),
    ('jsx_mcp_config', '生成可粘贴的 MCP 客户端配置'),
    ('jsx_tunnel', '内网穿透：状态/模板/保存/启停'),
    ('jsx_diagnose', '「为什么没注入」诊断'),
  ];

  /// HTTP 模式的客户端配置：只有 url，没有 command/args
  String _buildHttpConfigJson(
    String url, {
    String? comment,
    String? tokenValue,
  }) {
    final sb = StringBuffer();
    if (comment != null) sb.writeln('// $comment');
    sb.writeln('{');
    sb.writeln('  "mcpServers": {');
    sb.writeln('    "jsxposedx": {');
    sb.writeln('      "type": "streamable-http",');
    sb.writeln('      "url": "$url"');
    if (tokenValue != null && tokenValue.isNotEmpty) {
      sb.writeln('      ,"headers": { "Authorization": "Bearer $tokenValue" }');
    }
    sb.writeln('    }');
    sb.writeln('  }');
    sb.write('}');
    return sb.toString();
  }

  /// 生成可直接粘进 MCP 客户端的 JSON
  String _buildConfigJson(
    String url, {
    String? comment,
    String? tokenValue,
  }) {
    final sb = StringBuffer();
    if (comment != null) sb.writeln('// $comment');
    sb.writeln('{');
    sb.writeln('  "mcpServers": {');
    sb.writeln('    "jsxposedx": {');
    sb.writeln('      "command": "node",');
    sb.writeln('      "args": ["/path/to/jsxposedx-mcp/pc-bridge/mcp-server.mjs"],');
    sb.writeln('      "env": {');
    sb.writeln('        "JSX_WS_URL": "$url"');
    if (tokenValue != null && tokenValue.isNotEmpty) {
      sb.writeln('        ,"JSX_TOKEN": "$tokenValue"');
    }
    sb.writeln('      }');
    sb.writeln('    }');
    sb.writeln('  }');
    sb.write('}');
    return sb.toString();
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

  /// 直接请求本机 8765 的 /mcp 端点（HTTP 模式下 App 自己也是客户端）
  static const _localMcpUrl = 'http://127.0.0.1:8765/mcp';

  Future<Map<String, dynamic>?> _fetchTunnel() async {
    try {
      final client = HttpClient()
        ..connectionTimeout = const Duration(seconds: 4);
      final req = await client.postUrl(Uri.parse(_localMcpUrl));
      req.headers.contentType = ContentType.json;
      req.write(jsonEncode({
        'jsonrpc': '2.0',
        'id': 't1',
        'method': 'tools/call',
        'params': {'name': 'jsx_tunnel', 'arguments': {'action': 'status'}},
      }));
      final resp = await req.close();
      final body = await resp.transform(utf8.decoder).join();
      client.close();
      final json = jsonDecode(body) as Map<String, dynamic>;
      final result = json['result'] as Map<String, dynamic>?;
      final list = result?['content'] as List?;
      final content = (list != null && list.isNotEmpty) ? list.first : null;
      final text = (content as Map?)?['text'] as String?;
      if (text == null) return null;
      return jsonDecode(text) as Map<String, dynamic>;
    } catch (_) {
      return null;
    }
  }

  Future<void> _refreshTunnel(ValueNotifier<Map<String, dynamic>?> state) async {
    state.value = await _fetchTunnel();
  }

  Future<void> _tunnelAction(String action) async {
    try {
      final client = HttpClient()
        ..connectionTimeout = const Duration(seconds: 4);
      final req = await client.postUrl(Uri.parse(_localMcpUrl));
      req.headers.contentType = ContentType.json;
      req.write(jsonEncode({
        'jsonrpc': '2.0',
        'id': 't2',
        'method': 'tools/call',
        'params': {'name': 'jsx_tunnel', 'arguments': {'action': action}},
      }));
      final resp = await req.close();
      await resp.drain<void>();
      client.close();
    } catch (_) {}
  }

  /// 下载 frpc 并安装到 /data/local/tmp/jsx-frpc/frpc
  Future<void> _downloadFrpc(
    ValueNotifier<Map<String, dynamic>?> state,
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
        await _refreshTunnel(state);
        // 装好就顺手启动
        await _tunnelCall({'action': 'start'});
        await _refreshTunnel(state);
      } else {
        final reason = r['reason'] ?? 'UNKNOWN';
        ToastMessage.show('安装失败：$reason');
      }
    } finally {
      busy.value = false;
    }
  }

  /// 通用隧道调用：action + 额外参数
  Future<Map<String, dynamic>?> _tunnelCall(
    Map<String, dynamic> args, {
    Duration timeout = const Duration(seconds: 20),
  }) async {
    try {
      final client = HttpClient()
        ..connectionTimeout = timeout
        ..idleTimeout = timeout;
      final req = await client.postUrl(Uri.parse(_localMcpUrl));
      req.headers.contentType = ContentType.json;
      req.write(jsonEncode({
        'jsonrpc': '2.0',
        'id': 't3',
        'method': 'tools/call',
        'params': {'name': 'jsx_tunnel', 'arguments': args},
      }));
      final resp = await req.close();
      final body = await resp.transform(utf8.decoder).join();
      client.close();
      final json = jsonDecode(body) as Map<String, dynamic>;
      final result = json['result'] as Map<String, dynamic>?;
      final list = result?['content'] as List?;
      final content = (list != null && list.isNotEmpty) ? list.first : null;
      final text = (content as Map?)?['text'] as String?;
      if (text == null) return null;
      return jsonDecode(text) as Map<String, dynamic>;
    } catch (_) {
      return null;
    }
  }

  /// 导入配置：从剪贴板读，弹确认后写入
  Future<void> _importTunnelConfig(
    ValueNotifier<Map<String, dynamic>?> state,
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

    final r = await _tunnelCall({'action': 'import', 'content': text});
    if (r == null) {
      ToastMessage.show('导入失败：服务未响应');
      return;
    }
    final endpoint = r['endpoint'] as String?;
    final started = (r['startResult'] as Map?)?['started'] == true;
    ToastMessage.show(
      endpoint != null
          ? '已导入${started ? "并启动" : ""}：$endpoint'
          : '已导入配置',
    );
    await _refreshTunnel(state);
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
      final v = (p.stdout as String).trim();
      return v;
    } catch (_) {
      return null;
    }
  }

  /// 取所有非回环 IPv4，优先 192.168 / 10. / 172.
  /// 注意 NetworkInterface.list() 是异步的（返回 Future）。
  static Future<List<String>> _localIps() async {
    final out = <String>[];
    try {
      final nifs = await NetworkInterface.list(
        type: InternetAddressType.IPv4,
        includeLoopback: false,
      );
      for (final nif in nifs) {
        for (final a in nif.addresses) {
          if (a.isLoopback) continue;
          out.add(a.address);
        }
      }
    } catch (_) {}
    int rank(String ip) {
      if (ip.startsWith('192.168.')) return 0;
      if (ip.startsWith('10.')) return 1;
      if (ip.startsWith('172.')) return 2;
      return 3;
    }
    out.sort((a, b) => rank(a).compareTo(rank(b)));
    return out;
  }
}

class _SectionCard extends StatelessWidget {
  const _SectionCard({
    required this.title,
    this.subtitle,
    required this.child,
  });

  final String title;
  final String? subtitle;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    final cs = context.colorScheme;
    return Container(
      width: double.infinity,
      padding: EdgeInsets.all(14.w),
      decoration: BoxDecoration(
        color: cs.surfaceContainerHighest.withValues(alpha: 0.08),
        borderRadius: BorderRadius.circular(16.r),
        border: Border.all(color: cs.outlineVariant.withValues(alpha: 0.5)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            title,
            style: TextStyle(fontSize: 15.sp, fontWeight: FontWeight.w700),
          ),
          if (subtitle != null) ...[
            SizedBox(height: 2.h),
            Text(
              subtitle!,
              style: TextStyle(fontSize: 11.5.sp, color: context.theme.hintColor),
            ),
          ],
          SizedBox(height: 12.h),
          child,
        ],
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
        Text(text, style: TextStyle(fontSize: 12.5.sp, color: color)),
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
          SizedBox(
            width: 74.w,
            child: Text(
              label,
              style: TextStyle(fontSize: 11.sp, color: context.theme.hintColor),
            ),
          ),
          Expanded(
            child: SelectableText(
              value,
              style: TextStyle(
                fontSize: 12.sp,
                fontFamily: 'monospace',
                height: 1.4,
              ),
            ),
          ),
          trailing ??
              IconButton(
                visualDensity: VisualDensity.compact,
                icon: Icon(Icons.copy_rounded, size: 16.sp),
                onPressed: () {
                  Clipboard.setData(ClipboardData(text: value));
                  ToastMessage.show('已复制');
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
  });

  final String label;
  final String url;
  final String json;
}
