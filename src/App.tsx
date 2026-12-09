import { useCallback, useEffect, useRef, useState, type FormEvent } from "react";
import { clearBaseUrl, getBaseUrl, setBaseUrl } from "./lib/server";
import { probeCandidates } from "./lib/probe";

/** 构建标记：CI 注入 VITE_BUILD_ID（github.sha），本地构建为 dev。显示在引导页页脚。 */
const BUILD_ID = (import.meta.env.VITE_BUILD_ID || "dev").slice(0, 7);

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
  /**
   * 启动直接进 webapp 是原生层的职责（MainActivity.openSavedServer 读 SharedPreferences
   * 直接导航），本地页只在三种情况出现：首次安装、用户显式 ?setup=1、远端连不上
   * （ShellWebViewClient 回退时带 unreachable=1）。
   */
  const [error, setError] = useState<string>(() =>
    window.location.search.includes("unreachable=1")
      ? `无法连接 ${getBaseUrl() || "上次保存的地址"}，请检查服务是否在运行，或改填地址`
      : "",
  );
  const [okMsg, setOkMsg] = useState("");
  /**
   * 冷启动有已存地址时，直接进「正在连接」过渡页而不是渲染地址表单。
   * 原生导航没生效（例如从没有原生副本的旧版升级上来）时走这条路，
   * 至少不会再出现「地址表单被 webapp 顶掉」的双页观感。
   */
  const [phase, setPhase] = useState<"connecting" | "form">(() => {
    const search = window.location.search;
    if (search.includes("unreachable=1")) return "form";
    return getBaseUrl() && !search.includes("setup=1") ? "connecting" : "form";
  });
  /** 冷启动自动探测只跑一次（StrictMode 双执行保护） */
  const autoRan = useRef(false);
  /** 跳转只做一次：自动进入与手动点「进入」不会各跳一遍 */
  const entering = useRef(false);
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
    if (entering.current) return;
    entering.current = true;
    setBaseUrl(base);
    // 用 replace 而不是 assign：不在历史里留下引导页，返回键直接进 SPA 自己的历史栈
    window.location.replace(`${base}/`);
  }, []);

  const run = useCallback(
    async (input: string, thenEnter: boolean): Promise<boolean> => {
      setBusy(true);
      setError("");
      setOkMsg("");
      try {
        const res = await probeCandidates(input);
        if (!alive.current) return false;
        if (!res.ok) {
          setError(`无法连接服务器：${res.detail}`);
          return false;
        }
        setOkMsg(`已连接 ${res.base}`);
        if (thenEnter) enter(res.base);
        return true;
      } finally {
        if (alive.current) setBusy(false);
      }
    },
    [enter],
  );

  // 兜底路径：原生导航没生效（旧版升级上来时原生副本还是空的）才走这里，直接进、不探测
  useEffect(() => {
    if (autoRan.current) return;
    autoRan.current = true;
    if (phase !== "connecting") return;
    const saved = getBaseUrl();
    if (!saved) {
      setPhase("form");
      return;
    }
    setServerUrl(saved);
    // 直接进，不先探测：地址是上次探测成功后才落盘的，再探测只会把这一屏多留几秒。
    // 万一服务真的不可达，ShellWebViewClient 会把我们带回设置页并带上 unreachable=1。
    // 8 秒看门狗：导航既没成功也没报错时（服务端半死、DNS 卡住）不能一直停在空白页。
    const watchdog = window.setTimeout(() => {
      if (!alive.current) return;
      setPhase("form");
      setError(`无法进入 ${saved}，请检查地址或服务状态`);
    }, 8000);
    enter(saved);
    return () => window.clearTimeout(watchdog);
  }, [phase, enter]);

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

  // 过渡态：一个字都不画（只有背景色）。
  // 这一屏只在「原生没能直接导航」时出现（旧版升级首启 / 原生副本为空），
  // 既然不能彻底避免，就让它尽量不可见——不出现标题、不出现地址，避免被当成登录页。
  if (phase === "connecting") {
    return <div className="boot-screen" aria-busy="true" />;
  }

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
          <br />
          <span className="boot-build">构建 {BUILD_ID}</span>
        </p>
      </form>
    </div>
  );
}
