import 'package:JsxposedX/features/overlay_window/presentation/models/overlay_scene_definition.dart';
import 'package:riverpod_annotation/riverpod_annotation.dart';

part 'overlay_scene_registry_provider.g.dart';

/// 悬浮窗场景注册表。
///
/// 原实现只注册「内存工具（MemoryToolOverlay）」一个场景；剥离该功能后
/// 场景表为空，悬浮窗能力保留（宿主页/气泡逻辑仍在），只是暂无内置场景。
@riverpod
Map<int, OverlaySceneDefinition> overlaySceneRegistry(Ref ref) {
  return <int, OverlaySceneDefinition>{};
}
