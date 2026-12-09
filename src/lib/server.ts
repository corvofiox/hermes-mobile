/**
 * 服务器地址管理：用户可自由填写（http/https、内网/公网、IP/域名、端口/路径前缀）。
 *
 * 壳化后本地页面只做两件事——记住地址、算出候选地址去探测。
 * 旧版的 restUrl/wsUrl/isNative 是自研 REST+WS 客户端用的，随业务代码一并删除，
 * 不再保留（业务请求全部由远端 Webapp SPA 自己发）。
 */

const BASE_URL_KEY = "hermes.server.url";

/**
 * 原生侧（ShellBridge）暴露的接口：地址在 SharedPreferences 里再存一份，
 * 供 MainActivity 启动时直接导航——不经过本地引导页。
 */
declare global {
  interface Window {
    HermesShell?: {
      saveServer?: (url: string) => void;
      clearServer?: () => void;
      savedServer?: () => string;
    };
  }
}

export function getBaseUrl(): string {
  const stored = localStorage.getItem(BASE_URL_KEY);
  if (stored) return stored.replace(/\/+$/, "");
  // localStorage 被清空时用原生副本兜底（原生侧启动导航用的也是它）
  try {
    const native = window.HermesShell?.savedServer?.();
    if (native) return native.replace(/\/+$/, "");
  } catch {
    /* 浏览器里没有这个接口，忽略 */
  }
  // 无默认地址：首次使用由用户在引导页填写（公共构建不含内网地址）
  return "";
}

export function setBaseUrl(url: string): void {
  const clean = url.trim().replace(/\/+$/, "");
  if (!clean) return;
  localStorage.setItem(BASE_URL_KEY, clean);
  // 双写原生副本：下次启动由 MainActivity 直接导航到 webapp
  try {
    window.HermesShell?.saveServer?.(clean);
  } catch {
    /* 浏览器里没有这个接口，忽略 */
  }
}

/** 清除已保存的服务器地址（仅在用户显式要求时调用，探测失败不调用——见 App.tsx 说明） */
export function clearBaseUrl(): void {
  localStorage.removeItem(BASE_URL_KEY);
  try {
    window.HermesShell?.clearServer?.();
  } catch {
    /* 浏览器里没有这个接口，忽略 */
  }
}

/**
 * 生成候选服务器地址（协议+端口自动探测）：
 * - 无端口 → 默认补 :9119 探测（Hermes 默认端口）
 * - 带端口 → 使用用户指定端口
 * - 已带协议且写了端口 → 单候选（原样）
 * - 已带协议但没写端口 → :9119 与裸端口（https→443 / http→80）两个候选，
 *   前者保留自动补全，后者兼容挂在标准端口上的反向代理
 * - 无协议 → https 与 http 各补 :9119，共两个候选
 * 所有候选由 probe 并行探测，谁先通算谁。支持路径前缀（如 host:9119/hermes）与裸 IPv6。
 */
export function baseCandidates(input: string): string[] {
  const v = input.trim().replace(/\/+$/, "");
  if (!v) return [];
  const hasProto = /^https?:\/\//i.test(v);
  const host = hasProto ? v.replace(/^https?:\/\//i, "") : v;
  const pathIdx = host.indexOf("/");
  const hostOnly = pathIdx >= 0 ? host.slice(0, pathIdx) : host;
  const rest = pathIdx >= 0 ? host.slice(pathIdx) : "";
  // 裸 IPv6（多冒号、无括号）→ 包上 [ ] 规范化，避免拼出非法 URL。
  // 判定用冒号计数（>2 段即裸 IPv6）而非排除 /:\d+$/：末段纯数字的 ::1 / fe80::1 等
  // 也会被 /:\d+$/ 误判为 host:port 而不加括号，最终拼出 https://::1 非法 URL。
  const isBareIpv6 = !hostOnly.startsWith("[") && hostOnly.split(":").length > 2;
  const hostPart = isBareIpv6 ? `[${hostOnly}]` : hostOnly;
  // 裸 IPv6 的末段也可能是纯数字（::1 / fe80::1 等），不能再用 /:\d+$/ 判 host:port——
  // 否则会把刚加的括号又丢掉，拼出 https://::1 非法 URL。host:port 判定仅对非裸 IPv6 生效。
  const explicitPort = !isBareIpv6 && /:\d+$/.test(hostOnly);
  const withPort = explicitPort ? host : `${hostPart}:9119${rest}`;
  if (hasProto) {
    const proto = /^https/i.test(v) ? "https" : "http";
    if (explicitPort) return [`${proto}://${withPort}`];
    return [`${proto}://${withPort}`, `${proto}://${hostPart}${rest}`];
  }
  return [`https://${withPort}`, `http://${withPort}`];
}
