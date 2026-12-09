import type { CapacitorConfig } from "@capacitor/cli";

/**
 * Hermes Mobile — Capacitor 配置（Webapp 壳化）
 *
 * 架构：APK 只是一个壳。本地只保留「服务器地址配置页」，探测确认可达后直接跳转到
 * 服务端自带的 Webapp SPA —— UI 与后端永远同版本，客户端不再跟随契约迭代。
 *
 * 关键项：
 * - server.hostname = hermes.local：本地引导页 origin 稳定，服务器地址存在 localStorage 不丢。
 *   不能是 localhost：Chromium 把 localhost 视为安全上下文，会拦截明文 ws://（1.0.27/28 踩过）。
 * - server.allowNavigation = ["*"]：**必需**。Capacitor 的 Bridge.launchIntent() 对任何
 *   非本地 host 且不在白名单内的 URL 会 startActivity(ACTION_VIEW) 甩到系统浏览器，
 *   远端 SPA 就根本不在 WebView 里打开。HostMask 支持 "*" 通配。
 * - server.cleartext = true（+ manifest usesCleartextTraffic）：内网 http 直连。
 * - 远端页面 origin == API origin，因此服务端 own_origin_cookie_writes 的 cookie 写校验、
 *   webapp sign-in 绑定 cookie 全部天然通过，不需要手动管理 cookie。
 */
const config: CapacitorConfig = {
  appId: "com.hermesmobile.app",
  appName: "Hermes Mobile",
  webDir: "dist",
  server: {
    androidScheme: "http",
    hostname: "hermes.local",
    allowNavigation: ["*"],
    cleartext: true,
  },
  android: {
    allowMixedContent: true,
  },
};

export default config;
