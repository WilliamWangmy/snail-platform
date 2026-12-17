/**
 * 职责:移动端登录 redirect 回跳工具——仅保存/校验/消费内部 /pages/ 路由,登录成功回到原入口与参数。
 * 口径:仅允许站内页面路径,拒绝外部 URL 与登录页本身;消费即清理防重复回跳;不改变现有登录体系。
 */

const STORAGE_KEY = 'snail_mobile_auth_redirect_v1';
const ROUTE_PREFIX = '/pages/';
const LOGIN_ROUTE = '/pages/login/login';

/** 判断是否为允许回跳的站内页面路由(协议、登录页、路径穿越一律拒绝) */
export function isInternalRoute(route: string | null | undefined): route is string {
  if (!route || typeof route !== 'string') return false;
  const value = route.trim();
  if (!value.startsWith(ROUTE_PREFIX)) return false;
  if (value.startsWith(LOGIN_ROUTE)) return false;
  if (value.includes('://') || value.includes('..')) return false;
  return true;
}

/** 读取当前页面完整路由(路径 + 查询参数),用于未登录/401 时保存回跳目标 */
export function currentRoute(): string {
  try {
    const pages = getCurrentPages();
    const page = pages[pages.length - 1] as
      | { route?: string; options?: Record<string, string | undefined> }
      | undefined;
    if (!page?.route) return '';
    const query = Object.entries(page.options ?? {})
      .filter(([, value]) => value !== undefined && value !== null && value !== '')
      .map(([key, value]) => `${encodeURIComponent(key)}=${encodeURIComponent(String(value))}`)
      .join('&');
    return `/${page.route}${query ? `?${query}` : ''}`;
  } catch {
    return '';
  }
}

/** 保存回跳目标(非法目标直接清理) */
export function save(route: string): void {
  if (!isInternalRoute(route)) {
    uni.removeStorageSync(STORAGE_KEY);
    return;
  }
  uni.setStorageSync(STORAGE_KEY, route);
}

/** 保存当前页面为回跳目标 */
export function saveCurrent(): void {
  const route = currentRoute();
  if (route) save(route);
}

/** 读取并消费回跳目标(取出即清理,非法返回 null) */
export function consume(): string | null {
  const stored = uni.getStorageSync(STORAGE_KEY) as string | undefined;
  uni.removeStorageSync(STORAGE_KEY);
  return isInternalRoute(stored) ? stored : null;
}

/** 清理已保存的回跳目标 */
export function clear(): void {
  uni.removeStorageSync(STORAGE_KEY);
}

/** 待登录页跳转:保存目标并携带 redirect 参数跳登录 */
export function redirectToLogin(target?: string): void {
  const route = target && isInternalRoute(target) ? target : currentRoute();
  if (route) save(route);
  const redirect = isInternalRoute(route) ? `?redirect=${encodeURIComponent(route)}` : '';
  uni.reLaunch({ url: `${LOGIN_ROUTE}${redirect}` });
}
