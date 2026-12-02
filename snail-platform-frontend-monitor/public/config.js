/**
 * 部署期配置（运行时读取，不参与打包）：随 dist 发布到 /monitor/ 下，
 * 服务器上直接改这个文件、刷新页面即生效，不用重新构建前端产物。
 *
 * apiBase —— 后端接口前缀，本端 axios 的唯一出口（请求形如 /api/monitor/**，
 *   与网关把本端静态目录挂在 /monitor/ 不冲突）。
 *   同源反代形态（推荐）：'/api'，由网关剥掉 /api 转给后端（见 deploy/nginx/snail-subpath.conf）。
 *   留空 ''：回落到构建期注入的 VITE_API_BASE，再回落到 '/api'。
 *   ⚠️ 填成 http://<ip>:<port> 属于"浏览器直连后端"形态，光改这里不够：
 *      本端构建期注入的 CSP meta 里 connect-src 只含 'self'，绝对地址必须写进
 *      VITE_API_BASE 重新构建才能生效；后端还需放行该来源（SNAIL_CORS_ALLOWED_ORIGINS）。
 *
 * 本文件刻意写成全局赋值而非模块：它在 index.html 里以同步 <script> 预加载，
 * 早于任何 module 脚本执行，业务代码读 window.__SNAIL_CONFIG__ 时必定已就绪。
 */
window.__SNAIL_CONFIG__ = {
  apiBase: '/api',
};
