import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// Hermes Mobile — Vite config
// 壳化后本地只编译「服务器地址引导页」，不再有 /api 调用（业务全部由远端 Webapp SPA 承担），
// 因此不需要任何后端代理。dev server 仅用于调试引导页样式。
export default defineConfig({
  plugins: [react()],
  server: {
    host: true,
    port: 5173,
  },
  build: {
    outDir: "dist",
  },
});
