/** 本地存储 key(集中管理):监控端独立命名空间,不与 admin/workflow 互写。 */
export const STORAGE_KEY_TOKEN = 'snail_monitor_token';
/** 主题键:首读回落 admin 键(老用户沿用既有偏好),写入只写 monitor 键(不反向写 admin)。 */
export const STORAGE_KEY_THEME = 'snail_monitor_theme_v1';
export const STORAGE_KEY_THEME_ADMIN = 'snail_admin_theme_v1';

/** 后端接口前缀：运行时 public/config.js 优先（改它不用重打产物），其次构建期 VITE_API_BASE，最后同源 /api。 */
function resolveApiBase(): string {
  const runtime = (window as unknown as { __SNAIL_CONFIG__?: { apiBase?: string } }).__SNAIL_CONFIG__?.apiBase;
  return (runtime ?? '').trim() || import.meta.env.VITE_API_BASE || '/api';
}

/** axios 实例 baseURL：形如 /api/monitor/**，与网关把本端静态目录挂在 /monitor/ 不冲突。 */
export const API_BASE = resolveApiBase();

/** 请求超时(毫秒)。 */
export const REQUEST_TIMEOUT = 20_000;
