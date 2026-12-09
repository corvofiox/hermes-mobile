/**
 * 服务器可达性探测。
 *
 * 走 CapacitorHttp（原生通道）而不是页面 fetch：跨域到 http://<host>:9119 时
 * 浏览器 fetch 会被 CORS 拦截，原生 HTTP 不受限制，且能给出更明确的失败原因。
 *
 * 探测端点用 GET /api/auth/providers：这是 Webapp 的公开端点（无需认证），
 * 返回 {"providers":[{"name":"basic","supports_password":true}]}——既能确认
 * "端口上活着的是 HTTP 服务"，也能确认"这家伙确实是 Hermes"，避免把别的服务当成目标。
 */
import { CapacitorHttp } from "@capacitor/core";
import { baseCandidates } from "./server";

export type ProbeOk = { ok: true; base: string };
export type ProbeFail = { ok: false; detail: string };
export type ProbeResult = ProbeOk | ProbeFail;

/** 单候选超时（毫秒） */
const PROBE_TIMEOUT_MS = 6000;

/** 单个候选地址探测 */
async function probeOne(base: string): Promise<ProbeResult> {
  try {
    const res = await CapacitorHttp.get({
      url: `${base}/api/auth/providers`,
      connectTimeout: PROBE_TIMEOUT_MS,
      readTimeout: PROBE_TIMEOUT_MS,
    });
    if (res.status !== 200) {
      return { ok: false, detail: `${base} → HTTP ${res.status}` };
    }
    let data: unknown = res.data;
    if (typeof data === "string") {
      try {
        data = JSON.parse(data);
      } catch {
        return { ok: false, detail: `${base} → 响应不是 JSON` };
      }
    }
    const providers = (data as { providers?: unknown } | null)?.providers;
    if (!Array.isArray(providers)) {
      return { ok: false, detail: `${base} → 不是 Hermes 服务` };
    }
    return { ok: true, base };
  } catch (e) {
    return { ok: false, detail: `${base} → ${e instanceof Error ? e.message : String(e)}` };
  }
}

/**
 * 探测候选地址（https 与 http 同时发出，谁先通算谁）。
 *
 * 并行而不是串行：手输 "192.168.10.5" 时若串行先试 https，局域网无 TLS，
 * 就要白等一个完整超时（6s）才回退 http。并行后最坏只等最快那个。
 * 全部失败时返回最后一个失败原因。
 */
export async function probeCandidates(input: string): Promise<ProbeResult> {
  const candidates = baseCandidates(input);
  if (candidates.length === 0) {
    return { ok: false, detail: "请输入服务器地址" };
  }
  if (candidates.length === 1) {
    return probeOne(candidates[0]);
  }
  return new Promise<ProbeResult>((resolve) => {
    let failed = 0;
    let lastFail: ProbeResult = { ok: false, detail: "无可用地址" };
    for (const base of candidates) {
      void probeOne(base).then((r) => {
        if (r.ok) {
          resolve(r);
          return;
        }
        failed += 1;
        lastFail = r;
        if (failed === candidates.length) {
          resolve(lastFail);
        }
      });
    }
  });
}
