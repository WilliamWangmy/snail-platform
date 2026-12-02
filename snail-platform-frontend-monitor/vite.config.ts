import { fileURLToPath, URL } from 'node:url';

import vue from '@vitejs/plugin-vue';
import { defineConfig, loadEnv, type Plugin } from 'vite';

/**
 * 构建期向 index.html 注入 CSP meta(照 admin 同式),追加 frame-src 白名单:
 * Arthas tunnel 在线诊断以 iframe 嵌入,构建期以 VITE_MONITOR_ARTHAS_ORIGIN 放行其 origin;
 * 未配置时仅 'self'(iframe 被拦,页面有提示引导补配置后重建)。
 * connect-src 同式放行 VITE_API_BASE 的 origin:直连后端是异端口,而 'self' 含端口,不放行则 XHR 全拦。
 */
function cspMeta(): Plugin {
  const arthasOrigin = process.env.VITE_MONITOR_ARTHAS_ORIGIN ?? '';
  const frameSrc = arthasOrigin ? `frame-src 'self' ${arthasOrigin}; ` : "frame-src 'self'; ";
  const apiBase = process.env.VITE_API_BASE ?? '';
  const apiOrigin = /^https?:\/\//.test(apiBase) ? new URL(apiBase).origin : '';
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
          + frameSrc
          + "object-src 'none'; base-uri 'self'; form-action 'self'\">",
        );
      },
    },
  };
}

export default defineConfig(({ mode }) => {
  return {
    // 同域子路径部署:产物挂在网关的 /monitor/ 下,资源一律带前缀
    base: loadEnv(mode, process.cwd(), 'VITE_').VITE_BASE ?? '/',
    plugins: [vue(), cspMeta()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      port: 8003,
      strictPort: true,
      proxy: {
        // 与生产同口径:接口一律带 /api 前缀(见 public/config.js 与 nginx 的 /api 反代),
        // dev 在这里剥掉前缀转发后端。站内路由 /monitor/** 由 SPA 兜底,不再需要 bypass 判定。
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
