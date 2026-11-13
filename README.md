# JsxposedX-XMCP

JsxposedX 的 MCP 改造分支：把手机端的 LSPosed 模块变成**局域网可调用的 MCP 设备**，让电脑端 agent（Claude Desktop / Cursor / 自研）直接下发脚本、查注入状态、管作用域。

- 基线：`dugongzi/JsxposedX` @ `V6.1.0`（Xposed 能正常注入的那版）
- 包名：`com.jsxposed.xmcp`
- Xposed flavor：`api100` / `api101`（**已删除 api102**）
- Frida：入口下线，源码保留

---

## 为什么不用 6.1.1

`V6.1.0 → V6.1.1` 的 hook 代码一行没改。差别在打包：6.1.1 新增 `api102` flavor，其 `META-INF/xposed/module.prop` 写死 `minApiVersion=102 / targetApiVersion=102`，而三个 APK 共用同一个 `applicationId`。

于是装了 api102 覆盖掉 api101 之后，框架 API 只到 101 的 LSPosed 会在类加载前**静默跳过**整个模块 —— logcat 一行 `MainHook.handleLoadPackage` 都没有。这就是上游 issue #9 的现象。

本仓库直接删掉 api102 flavor，从结构上消灭这个坑。

## 为什么 Frida 一律不可用

Frida 走的是完全独立的链路：

```
/data/adb/modules/jsxposedx-frida                        Magisk 模块
/data/local/tmp/JsxposedXSo/config.json                  目标开关
/data/local/tmp/JsxposedXSo/libs/frida-client-arm64      注入客户端
```

三处 root 路径 + 架构匹配的二进制，任一断裂就全线不可用（上游 issue #3 即模块装不上）。本仓库把入口固定返回 `{status:false, type:-1, disabled:true}`，能力位 `frida.available=false`，调用方会拿到明确的"不可用"而不是超时。

## 为什么申请作用域不弹窗

`requestScope` 是**框架侧**弹 UI，前提四条：模块已启用、Android 13+ 已授 `POST_NOTIFICATIONS`、LSPosed 未关闭作用域申请、框架 API ≥ 93。

上游只实现了 `approved/denied/failed` 三个回调，缺 `onScopeRequestPrompted` 和 `onScopeRequestTimeout` —— 所以「框架压根没弹」和「弹了没人点」在日志里完全一样。本仓库补全 5 个回调，`scope.add` 会等 20 秒并精确回报：

| 返回码 | 含义 |
|---|---|
| `SERVICE_NULL` | 模块没启用 / API 版本错配 |
| `NO_PROMPT` | 请求发出了，框架一个 UI 都没弹（多半是通知权限） |
| `TIMEOUT` | 弹了，没人操作 |
| `DENIED` | 用户拒绝 |
| `REQUEST_FAILED` | 框架明确报错，带原文 |

---

## 目录

```
android/app/src/main/kotlin/com/jsxposed/x/
├── bridge/McpExtras.kt                     ← 新增：scope.* / script.push / hook.status
│                                             / device.network / app.restart
├── bridge/NativeWebSocketServer.kt         ← token 鉴权（默认关）
├── DesktopBridgeForegroundService.kt       ← 挂 McpExtras 分派；Frida 下线
└── core/bridge/lsposed_native/LSPosed.kt   ← scope 5 回调 + apiVersion + listScope
```

电脑端工具在另一个包（`jsxposedx-mcp/pc-bridge`）：`mcp-server.mjs`（18 个 `jsx_*` 工具，零依赖，Node ≥ 22）。

## 连接方式（三种，任选）

### 1. 一键复制配置（推荐）

App 内「设置 → MCP 接入 → 一键复制配置」，点「复制」把整段 JSON 粘进客户端即可。

### 2. mDNS 自动发现（IP 变了也不用改）

手机端会广播 `_jsxposedx._tcp`。电脑端把 `JSX_WS_URL` 设成 `auto`：

```json
"env": { "JSX_WS_URL": "auto" }
```

mcp-server 启动时自动搜索设备，手机换 WiFi、IP 变化都不影响。

也可以手动扫：

```bash
node mdns-discover.mjs            # 扫 3 秒，列出所有设备
node mdns-discover.mjs --json     # 机器可读
```

### 3. 内网穿透（跨网络）

手机与电脑不在同一局域网时，用 [ChmlFrp](https://panel.chmlfrp.net/tunnel/list)：

1. 面板 → 隧道管理 → 添加隧道
   - 类型 `TCP`
   - 本地 IP `127.0.0.1`
   - 内网端口 `8765`
   - 外网端口 自定义
2. 生成配置文件，把内容粘到 App 的「内网穿透」模板里
3. 把对应架构的 frpc 推到 `/data/local/tmp/jsx-frpc/frpc` 并 `chmod 755`
4. 用 `jsx_tunnel start` 启动（或 App 内操作）

连接地址变成 `ws://你的域名:外网端口`。

## 协议

设备侧 WebSocket `ws://<手机IP>:8765`，JSON-RPC 风格，一条连接一个请求一个响应。

```jsonc
// 请求
{ "type":"request", "id":"r1", "version":"1.0", "method":"script.push",
  "params":{ "packageName":"com.example.target", "name":"hook.js", "content":"...", "enabled":true } }

// 响应
{ "type":"response", "id":"r1", "success":true, "result":{ "pushed":true, "snapshotRebuilt":true } }
```

设备还会主动推 `log.entry` / `console.state` / `shell.output` / `shell.exit` 事件帧（`type:"event"`）。

### 新增方法

| 方法 | 参数 | 作用 |
|---|---|---|
| `device.network` | — | 返回 `lanIp` / `wsUrl`，PC 端不用手抄 IP |
| `scope.list` | — | 当前作用域 + service 连接状态 |
| `scope.add` | `packageName` | 走 `requestScope`，阻塞等回调，失败带原因码 |
| `scope.remove` | `packageName` | 删除作用域，失败带原因 |
| `script.push` | `packageName, name, content, enabled?` | 写 + 开关 + 重建注入快照，一步到位 |
| `hook.status` | `packageName?` | `ps` + logcat 实证是否注入，附 `module.prop` |
| `app.restart` | `packageName` | force-stop 后拉起，让新 scope 生效 |

## 构建

### GitHub Actions（推荐）

推 tag 或手动 dispatch 即可。需要的 Secrets：

| Secret | 说明 |
|---|---|
| `ANDROID_STORE_PASSWORD` | **必填**，密钥库口令 |
| `ANDROID_KEYSTORE_BASE64` | 可选。不填则用仓库内 `android/xmcp-release.jks` |
| `ANDROID_KEY_PASSWORD` | 可选，默认同 store password |
| `ANDROID_KEY_ALIAS` | 可选，默认 `com.jsxposed.xmcp` |

工作流会先 `keytool -list` 验一次口令；口令错了在签名步骤就失败，不会白跑完整构建。

### 本地

```bash
flutter pub get
./.buildScript/pigen_watch.sh --once

cat > android/key.properties <<EOF
storePassword=你的口令
keyPassword=你的口令
keyAlias=com.jsxposed.xmcp
storeFile=xmcp-release.jks
EOF

cd android && ./gradlew assembleApi101Release     # 框架 API ≥ 101
# 或
cd android && ./gradlew assembleApi100Release     # 框架 API < 101
```

> 换 flavor 前先 `adb uninstall com.jsxposed.xmcp` —— LSPosed 会缓存旧的 `module.prop` 判定。

## 装机

1. 装 APK → 打开 App
2. 通知栏出现「JsxposedX 桥接服务」（常驻前台，监听 8765）
3. LSPosed 里给目标 app 勾作用域（或用 `jsx_scope add`）
4. force-stop 目标 app → 重开 → 注入

## 安全

- **8765 默认对局域网全开**，同网段任何人都能 `shell.exec`（root）。建议开 token：
  ```bash
  adb shell "su -c 'echo 随机串 > /data/local/tmp/jsx.token'"
  ```
  PC 端设 `JSX_TOKEN=同样的串`。读不到 token 文件时不鉴权，不会把自己锁在外面。
- `key.properties` 永不入仓。`android/xmcp-release.jks` 是否入仓取决于仓库可见性 —— 公开仓库请改用 Secret 注入并删除文件。
- 许可证沿用上游 **GPL-3.0**，二次分发须开源。

## 已知边界

| 项 | 说明 |
|---|---|
| 前台服务存活 | `START_STICKY` 会被部分 ROM 杀，需加电池优化白名单 |
| 无 TLS | 跨网段请走 `adb forward` 或 SSH 隧道，勿直连公网 |
| `scope.add` 降级 | requestScope 不可用时写 `modules_config.db`，LSPosed 内存态不会立刻更新，必须 force-stop 目标 app；某些版本会用内存态覆盖 DB |
| `hook.status` 依据 | `logcat -d -t 800` 只回溯最近 800 行，刷屏 app 可能冲掉注入日志 |
