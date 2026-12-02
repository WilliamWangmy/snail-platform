import { fileURLToPath, URL } from 'node:url';

import vue from '@vitejs/plugin-vue';
import AutoImport from 'unplugin-auto-import/vite';
import Components from 'unplugin-vue-components/vite';
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers';
import { defineConfig, loadEnv } from 'vite';

/**
 * 默认部署配置:.env.production / .env.local(或进程环境变量)配了就用配置值,
 * 没配一律回落到这里——默认值只住这一处,别再散到 constants 或 env 文件里。
 */
const DEFAULT_CONFIG = {
  /** 部署 base:dev/直连部署占站点根;生产子路径由 .env.production 的 VITE_BASE=/workflow/ 覆盖 */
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
    // 同域子路径部署:产物挂在网关的 /workflow/ 下,资源一律带前缀
    base,
    plugins: [
      vue(),
      AutoImport({
        imports: ['vue', 'vue-router', 'pinia'],
        resolvers: [ElementPlusResolver()],
        dts: 'src/auto-imports.d.ts',
      }),
      Components({
        resolvers: [ElementPlusResolver()],
        dts: 'src/components.d.ts',
      }),
    ],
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
      port: 8002,
      strictPort: true,
      proxy: {
        // 与生产同口径:接口一律带 /api 前缀(默认值见上方 DEFAULT_CONFIG,nginx 侧 /api 反代),
        // dev 在这里剥掉前缀转发后端。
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
