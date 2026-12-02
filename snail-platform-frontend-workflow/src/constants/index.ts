/** 本地存储 key（集中管理，避免散落字符串） */
export const STORAGE_KEY_TOKEN = 'snail-workflow-token';

/** 后端接口前缀:构建期由 vite.config.ts 注入——.env.production / .env.local 配了 VITE_API_BASE
 * 用配置值,没配用 vite.config.ts 的 DEFAULT_CONFIG.apiBase(默认 '/api')。 */
export const API_BASE = import.meta.env.VITE_API_BASE || '/api';

/** 请求超时（毫秒） */
export const REQUEST_TIMEOUT = 15_000;
