# Hermes Mobile

[简体中文] | Android 客户端 for [Hermes Agent](https://hermes-agent.nousresearch.com)（自托管 AI Agent）

**2.0 起是「Webapp 壳」**：APK 不再自带聊天 UI，只保留服务器地址配置页，确认可达后直接加载
服务端自带的 Webapp SPA。界面与后端同版本，客户端不再跟随后端契约迭代。

## 为什么改成壳

1.0.x 是自研移动 UI，每次 Hermes 后端升级（WS 方法、会话写权威、模型切换通道、resume 语义、
桌面契约版本）都要在客户端同步一次，反复出现「后端已改、App 仍按旧契约发请求」的问题。
壳化后 UI 由后端提供，这一类漂移从根上消失。

## 功能

- 🔐 **服务器地址自由配置**：任意地址（http/https、内网/公网、IP/域名、自定义端口/路径前缀）
  - 未写协议 → https 与 http **并行探测**（谁先通算谁，不串行等待）
  - 未写端口 → **自动补 `:9119`**；显式写了 `https://` / `http://` 时同时试标准端口（443/80），兼容挂在反代上的部署
  - 「测试」按钮真实探测（`GET /api/auth/providers`），并校验对面确实是 Hermes
  - 探测失败**不清除**已存地址（离线时不丢配置），另有「清除已保存地址」按钮
- 🖥 **界面**：全部来自服务端 Webapp（会话、消息、图片/文件、模型与思考强度、语音等）
- 📥 **下载**：http(s) 交给系统下载管理器（带 cookie/UA）；`blob:` 由注入垫片分块落盘到系统「下载」
- ⬅️ **返回键**：可后退则后退；远端根页连按两次退出、连按三次回服务器设置页
- ⌨️ **键盘**：`adjustResize`，输入框不被遮挡

## 架构

| 层 | 实现 |
|---|---|
| 本地页面 | React 18 + Vite（仅 `src/App.tsx` 引导页 + `src/lib/server.ts` 地址逻辑 + `src/lib/probe.ts` 探测） |
| 远端 UI | 服务端 Webapp SPA（`http://<host>:<port>/`），与本仓库无关 |
| 原生补充 | `MainActivity`（返回键、下载接管、垫片注入）、`BlobDownloadBridge`（blob 落盘） |
| 打包 | Capacitor 8（Android）；`server.allowNavigation=["*"]` 让远端页留在 WebView 内 |
| 构建 | GitHub Actions → debug APK（固定签名，支持覆盖安装） |

### 为什么需要 `allowNavigation: ["*"]`

Capacitor 的 `Bridge.launchIntent()` 会把任何非本地 host 且不在白名单内的 URL
`startActivity(ACTION_VIEW)` 甩到系统浏览器——不配这一项，点「进入」会跳到 Chrome 而不是在壳里打开。

### 为什么需要 blob 垫片

官方 Webapp 的所有导出/另存都是
`new Blob() → URL.createObjectURL → a.download → click() → revokeObjectURL`，
WebView 的 `DownloadListener` 只认 http/https，blob: 点击必然静默失败。
垫片包住 `createObjectURL` 留住 Blob 引用（SPA 在 click 后立刻 revoke），
点击时按 512KB 分块 base64 交给原生，落临时文件后发布到系统「下载」目录。

## 开发

```bash
npm install
npm run dev            # 仅调试本地引导页样式
npm run build          # 产物 dist/
npx cap sync android   # 同步 dist 与插件到 Android 工程
```

构建 APK：由仓库 `.github/workflows/build-apk.yml` 在 GitHub Actions 上完成
（本机无 JDK/Android SDK）。CI 使用 `.keystore/debug.keystore` 签名，所有版本共享同一签名，可覆盖升级。

## 环境要求

- 服务端 Hermes 启用 Webapp（`webapp.enabled: true`，默认端口 9119），并开启登录保护
- Android 7.0+（`minSdk 24`）

## License

MIT © 2026 Hermes Mobile contributors
