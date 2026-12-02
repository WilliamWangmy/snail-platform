import { defineConfig, loadEnv, type Plugin } from 'vite';
import vue from '@vitejs/plugin-vue';
import { fileURLToPath, URL } from 'node:url';

/**
 * 构建期向 index.html 注入 CSP meta:全站此前没有任何内容安全策略,
 * meta 覆盖 frame-ancestors 不生效,真正的响应头(frame-ancestors 等)仍应由网关下发,
 * 这里是应用自身的第一道兜底。dev 模式不注入——HMR 依赖 inline/eval,注入会打断热更新。
 *
 * apiBase 是直连部署下的后端绝对地址:connect-src 的 'self' 含协议与端口,不显式放行接口源
 * 会让跨端口 XHR 全被这道兜底拦死(同源反代形态留空即保持最严的 'self')。
 */
function cspMeta(apiBase?: string): Plugin {
  const apiOrigin = apiBase && /^https?:\/\//.test(apiBase) ? new URL(apiBase).origin : '';
  const connectSrc = apiOrigin ? `'self' ${apiOrigin}` : "'self'";
  return {
    name: 'inject-csp-meta',
    apply: 'build',
    transformIndexHtml: {
      order: 'pre',
      handler(html) {
        return html.replace(
          '<head>',
          '<head>\n'
          + '    <meta http-equiv="Content-Security-Policy" content="'
          + "default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline' data:; "
          + `img-src 'self' data: blob:; font-src 'self' data:; connect-src ${connectSrc}; `
          + "object-src 'none'; base-uri 'self'; form-action 'self'\">",
        );
      },
    },
  };
}

/**
 * 默认部署配置:.env.production / .env.local(或进程环境变量)配了就用配置值,
 * 没配一律回落到这里——默认值只住这一处,别再散到 http.ts 或 env 文件里。
 */
const DEFAULT_CONFIG = {
  /** 部署 base:管理端占站点根 */
  base: '/',
  /** 后端接口前缀:同源反代形态,nginx 剥掉 /api 转给后端(deploy/nginx/snail-subpath.conf) */
  apiBase: '/api',
};

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), 'VITE_');
  // 空串视同未配置:env 文件里写 "VITE_API_BASE=" 不该把默认值顶掉
  const base = env.VITE_BASE?.trim() || DEFAULT_CONFIG.base;
  const apiBase = env.VITE_API_BASE?.trim() || DEFAULT_CONFIG.apiBase;
  return {
    // 同域子路径部署:站点根 '/' 归管理端(见 .env.production 可覆盖)
    base,
    plugins: [vue(), cspMeta(apiBase)],
    // 把解析结果(含默认值)烧进 import.meta.env.VITE_API_BASE:业务代码只管读它,
    // env 未配置时默认值也能到达运行时,不用各处再写一遍兜底
    define: {
      'import.meta.env.VITE_API_BASE': JSON.stringify(apiBase),
    },
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      port: 8000,
      strictPort: true,
      proxy: {
        // 与生产同口径:接口一律带 /api 前缀(默认值见上方 DEFAULT_CONFIG,nginx 侧 /api 反代),
        // dev 在这里剥掉前缀转发后端。站内路由 /system/** 由 SPA 兜底,不再需要代理与 bypass 判定。
        '/api': {
          target: 'http://localhost:8080',
          changeOrigin: true,
          rewrite: (path) => path.replace(/^\/api/, ''),
        },
      },
    },
    build: {
      target: 'es2022',
      outDir: 'dist',
    },
  };
});
