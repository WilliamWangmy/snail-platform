import { defineConfig, loadEnv } from 'vite';
import vue from '@vitejs/plugin-vue';
import { fileURLToPath, URL } from 'node:url';
import { viteStaticCopy } from 'vite-plugin-static-copy';

// Cesium 运行时所需静态资源（Workers / Assets / Widgets / ThirdParty）。
// 注意：vite-plugin-static-copy 会保留 src 的相对目录结构，
// 因此产物位于 dist/cesium-assets/node_modules/cesium/Build/Cesium/ 下，
// index.html 中的 window.CESIUM_BASE_URL 需与之保持一致。
const cesiumSource = 'node_modules/cesium/Build/Cesium';

export default defineConfig(({ mode }) => {
  // index.html 里的 %BASE_URL% 由 Vite 内置的 htmlEnvHook 替换（dev 与 build 都生效），
  // Cesium 基址与 config.js 的引用都靠它挂到部署前缀下。
  const base = loadEnv(mode, process.cwd(), 'VITE_').VITE_BASE ?? '/';
  return {
    base,
    plugins: [
      vue(),
      viteStaticCopy({
        targets: [
          { src: `${cesiumSource}/Workers`, dest: 'cesium-assets' },
          { src: `${cesiumSource}/ThirdParty`, dest: 'cesium-assets' },
          { src: `${cesiumSource}/Assets`, dest: 'cesium-assets' },
          { src: `${cesiumSource}/Widgets`, dest: 'cesium-assets' },
        ],
      }),
    ],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    define: {
      // Cesium 内部代码依赖 process.env.BASE_URL
      'process.env.BASE_URL': JSON.stringify(base),
    },
    server: {
      port: 8001,
      strictPort: true,
      proxy: {
        // 与生产同口径:接口一律带 /api 前缀(见 public/config.js 与 nginx 的 /api 反代),
        // dev 在这里剥掉前缀转发后端,目标为后端 start 模块端口。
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
