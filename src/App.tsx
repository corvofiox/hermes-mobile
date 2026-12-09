import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { clearBaseUrl, getBaseUrl, setBaseUrl } from "./lib/server";
import { probeCandidates } from "./lib/probe";

/**
 * Webapp 壳化的本地引导页。
 *
 * 职责只有三件事：填地址 → 探测可达性 → 跳转到服务端自带的 Webapp SPA。
 * 登录、会话、模型、附件等全部由远端 SPA 承担（与后端同一份代码，不会漂移）。
 *
 * 地址能力全部保留（逻辑在 lib/server.ts 的 baseCandidates）：
 * - 无端口自动补 :9119
 * - 未写协议时 https / http 双候选并行探测
 * - 支持路径前缀（host:9119/hermes）与裸 IPv6
 *
 * 探测失败**不清除**已存地址：服务器临时离线时把地址抹掉，用户得重新输入，
 * 这是纯损失。地址只在用户显式点「清除已保存地址」或成功探测后被覆盖。
 */
export default function App() {
  const [serverUrl, setServerUrl] = useState<string>(() => getBaseUrl());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [okMsg, setOkMsg] = useState("");
  /** 冷启动自动探测只跑一次（StrictMode 双执行保护） */
  const autoRan = useRef(false);
  /** 组件卸载后不再 setState（探测最长 6s，期间用户可能已离开） */
  const alive = useRef(true);

  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);

  /** 进入远端 SPA：先落盘地址，再整页跳转（WebView 内导航，allowNavigation 已放行） */
  const enter = useCallback((base: string) => {
    setBaseUrl(base);
    // 用 replace 而不是 assign：不在历史里留下引导页，返回键直接进 SPA 自己的历史栈
    window.location.replace(`${base}/`);
  }, []);

  const run = useCallback(
    async (input: string, thenEnter: boolean) => {
      setBusy(true);
      setError("");
      setOkMsg("");
      try {
        const res = await probeCandidates(input);
        if (!alive.current) return;
        if (!res.ok) {
          setError(`无法连接服务器：${res.detail}`);
          return;
        }
        setOkMsg(`已连接 ${res.base}`);
        if (thenEnter) enter(res.base);
      } finally {
        if (alive.current) setBusy(false);
      }
    },
    [enter],
  );

  // 冷启动：已有地址则自动探测并进入（?setup=1 是「我就是要改地址」的显式信号，跳过自动进入）
  useEffect(() => {
    if (autoRan.current) return;
    autoRan.current = true;
    const forcedSetup = window.location.search.includes("setup=1");
    const saved = getBaseUrl();
    if (saved && !forcedSetup) {
      setServerUrl(saved);
      void run(saved, true);
    }
  }, [run]);

  const onSubmit = (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    void run(serverUrl, true);
  };

  const forget = () => {
    clearBaseUrl();
    setServerUrl("");
    setError("");
    setOkMsg("");
  };

  return (
    <div className="boot-screen">
      <form className="boot-card" onSubmit={onSubmit}>
        <div className="boot-logo">◈</div>
        <h1>Hermes Mobile</h1>
        <p className="boot-sub">连接你的 Hermes 实例</p>

        <div className="boot-row">
          <input
            type="text"
            className="boot-input"
            placeholder="192.168.x.x 或 https://example.com"
            autoCapitalize="none"
            autoCorrect="off"
            spellCheck={false}
            inputMode="url"
            value={serverUrl}
            onChange={(e) => setServerUrl(e.target.value)}
          />
          <button
            type="button"
            className="btn btn-ghost"
            disabled={busy || !serverUrl.trim()}
            onClick={() => void run(serverUrl, false)}
          >
            {busy ? "测试中…" : "测试"}
          </button>
        </div>

        {okMsg && <div className="boot-ok">{okMsg} ✓</div>}
        {error && <div className="boot-error">{error}</div>}

        <button className="btn btn-primary" type="submit" disabled={busy || !serverUrl.trim()}>
          {busy ? "连接中…" : "进入"}
        </button>

        {getBaseUrl() && (
          <button type="button" className="boot-link" onClick={forget}>
            清除已保存地址
          </button>
        )}

        <p className="boot-hint">
          支持 http / https · 内网或公网 · 未填端口自动使用 9119
          <br />
          界面由服务端提供，与后端版本自动保持一致
        </p>
      </form>
    </div>
  );
}
