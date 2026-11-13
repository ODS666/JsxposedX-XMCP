import 'package:JsxposedX/core/networks/http_service.dart';
import 'package:JsxposedX/features/home/data/models/notice_dto.dart';
import 'package:JsxposedX/features/home/data/models/update_dto.dart';
import 'package:dio/dio.dart';

/// 版本检查数据源。
///
/// 原实现请求 `wy.llua.cn` 上的第三方中转接口（带 appId），那套服务属于上游作者；
/// 本仓库已脱离，改为直接查自己的 GitHub Release。
///
/// 约定：Release 的 tag 形如 `v6.1.2`，正文写更新说明。
class CheckQueryDatasource {
  CheckQueryDatasource({required HttpService httpService, String? repoSlug})
    : _httpService = httpService,
      _repoSlug = repoSlug ?? defaultRepoSlug;

  final HttpService _httpService;
  final String _repoSlug;

  static const String defaultRepoSlug = 'ODS666/JsxposedX-XMCP';

  Future<UpdateDto> getUpdateInfo() async {
    try {
      final response = await _httpService.dio.get<Map<String, dynamic>>(
        'https://api.github.com/repos/$_repoSlug/releases/latest',
        options: Options(
          headers: {
            'Accept': 'application/vnd.github+json',
            'User-Agent': 'JsxposedX-XMCP',
          },
          receiveTimeout: const Duration(seconds: 8),
          sendTimeout: const Duration(seconds: 8),
        ),
      );
      final data = response.data;
      if (data == null) return _empty();

      final tag = (data['tag_name'] as String?)?.trim() ?? '';
      final htmlUrl = (data['html_url'] as String?)?.trim() ?? '';
      final body = (data['body'] as String?)?.trim() ?? '';

      return UpdateDto(
        code: 200,
        msg: UpdateMsgDto(
          version: _tagToBuildNumber(tag),
          url: htmlUrl,
          content: body,
          mustUpdate: '',
        ),
        check: tag,
      );
    } catch (_) {
      // 网络不通 / 仓库没 release / 被限流 —— 都当作「无新版本」，不弹窗
      return _empty();
    }
  }

  UpdateDto _empty() => const UpdateDto(
    code: 500,
    msg: UpdateMsgDto(version: '-1', url: '', content: '', mustUpdate: ''),
    check: '',
  );

  /// v6.1.2 → 60102（与 build number 同量级，便于比较大小）
  String _tagToBuildNumber(String tag) {
    final m = RegExp(r'(\d+)\.(\d+)\.(\d+)').firstMatch(tag);
    if (m == null) return '-1';
    final major = int.parse(m.group(1)!);
    final minor = int.parse(m.group(2)!);
    final patch = int.parse(m.group(3)!);
    return '${major * 10000 + minor * 100 + patch}';
  }

  /// 公告接口已下线（原版从同一中转站取运营公告）。
  /// 保留签名避免牵动上层，固定返回空内容。
  Future<NoticeDto> getNoticeInfo() async =>
      const NoticeDto(code: 200, msg: MsgDto(content: ''), check: '');
}
