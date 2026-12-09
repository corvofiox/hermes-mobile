/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** CI 注入的构建标记（github.sha），本地构建为 undefined */
  readonly VITE_BUILD_ID?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
