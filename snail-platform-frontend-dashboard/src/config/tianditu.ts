import { Credit, UrlTemplateImageryProvider } from 'cesium';

/**
 * 天地图密钥：请在项目根目录创建 .env 文件并配置
 *   VITE_TIANDITU_KEY=你的天地图浏览器端密钥
 * 申请入口：https://console.tianditu.gov.cn/api/key （注册 → 创建应用 → 类型选"浏览器端"）
 *
 * 安全口径（必读）：VITE_ 前缀变量会被 Vite 静态内联进产物,密钥对任何访问者可见,
 * 且每个瓦片 URL 都携带 tk= 参数（浏览器历史/代理日志/Referer 链路都有痕迹）。
 * 因此该 key 必须在天地图控制台【绑定域名白名单】并开启配额告警——这是浏览器端 key
 * 的唯一有效防线;被盗用刷配额由白名单挡,泄密本身不构成对后端系统的威胁。
 * 高安全等级部署可改由后端代理瓦片请求注入 key,前端永不接触密钥。
 *
 * 注意：实测本 key 走 DataServer 接口可正常取图；WMTS 接口（/img_w/wmts）会被
 * 服务端以"此级别下无影像"占位图软拦截，因此这里统一使用 DataServer 瓦片模板。
 */
export const TIANDITU_KEY: string = import.meta.env.VITE_TIANDITU_KEY ?? '';

/**
 * 站内绝对路径挂到部署 base 下：同域子路径部署（/dashboard/）时,
 * public 里的 '/3dtiles/...' 会指到站点根（管理端）而不是本端目录。
 * 已经是绝对 URL 或相对路径的原样返回。
 */
export function siteAsset(path: string): string {
  if (!path.startsWith('/')) return path;
  return `${import.meta.env.BASE_URL}${path.slice(1)}`;
}

/** 地图初始视角配置（经纬度中心点 + 相机高度） */
export interface MapCenter {
  /** 经度（十进制度） */
  lon: number;
  /** 纬度（十进制度） */
  lat: number;
  /** 相机高度（米） */
  height: number;
}

function parseNumber(value: string | undefined, fallback: number): number {
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : fallback;
}

/** 初始中心点：默认成都（天府广场），可通过 .env.local 的 VITE_MAP_CENTER_LON/LAT/HEIGHT 覆盖 */
export const MAP_CENTER: MapCenter = {
  lon: parseNumber(import.meta.env.VITE_MAP_CENTER_LON, 104.065735),
  lat: parseNumber(import.meta.env.VITE_MAP_CENTER_LAT, 30.659462),
  height: parseNumber(import.meta.env.VITE_MAP_CENTER_HEIGHT, 200000),
};

/** 3D 模型入口（3D Tiles 的 tileset.json），换地标时改 VITE_MODEL_URL 指向新目录即可 */
export const MODEL_URL: string = siteAsset(import.meta.env.VITE_MODEL_URL ?? '/3dtiles/tileset.json');

/** 3D 模型视角配置（开启"3D 模型"开关时相机飞到的固定机位） */
export interface ModelView {
  /** 机位经度（十进制度） */
  lon: number;
  /** 机位纬度（十进制度） */
  lat: number;
  /** 机位高度（米） */
  height: number;
  /** 水平朝向（度，0=正北，90=东，270=西） */
  headingDeg: number;
  /** 俯仰角（度，0=平视，-90=垂直向下） */
  pitchDeg: number;
}

/**
 * 模型固定机位：五个 VITE_MODEL_VIEW_* 环境变量全部有效时启用；
 * 任一缺失则回退到 Cesium 自动包围盒取景（viewer.flyTo(tileset)）。
 */
export const MODEL_VIEW: ModelView | null = (() => {
  const env = import.meta.env;
  const lon = Number(env.VITE_MODEL_VIEW_LON);
  const lat = Number(env.VITE_MODEL_VIEW_LAT);
  const height = Number(env.VITE_MODEL_VIEW_HEIGHT);
  const headingDeg = Number(env.VITE_MODEL_VIEW_HEADING ?? 0);
  const pitchDeg = Number(env.VITE_MODEL_VIEW_PITCH ?? 0);
  if (![lon, lat, height, headingDeg, pitchDeg].every(Number.isFinite)) return null;
  return { lon, lat, height, headingDeg, pitchDeg };
})();

/** 天地图 DataServer 图层类型（_w = Web 墨卡托投影） */
export type TiandituLayerType =
  | 'vec' // 矢量底图
  | 'cva' // 矢量注记（中文地名）
  | 'img' // 影像底图
  | 'cia' // 影像注记
  | 'ter' // 地形晕渲
  | 'cta'; // 地形注记

/**
 * 创建天地图影像图层（DataServer 接口，EPSG:3857 / Web 墨卡托）
 * @param type 图层类型，如 img + cia（影像+注记）或 vec + cva（矢量+注记）
 * @param maximumLevel 最大缩放级别（天地图支持到 18 级）
 */
export function createTiandituImagery(
  type: TiandituLayerType,
  maximumLevel = 18,
): UrlTemplateImageryProvider {
  if (!TIANDITU_KEY) {
    throw new Error(
      '未配置天地图密钥：请在项目根目录创建 .env 文件，设置 VITE_TIANDITU_KEY=你的密钥（https://console.tianditu.gov.cn/api/key 申请）',
    );
  }

  return new UrlTemplateImageryProvider({
    url: `https://t{s}.tianditu.gov.cn/DataServer?T=${type}_w&x={x}&y={y}&l={z}&tk=${TIANDITU_KEY}`,
    subdomains: ['0', '1', '2', '3', '4', '5', '6', '7'],
    maximumLevel,
    credit: new Credit('© 国家地理信息公共服务平台 天地图'),
  });
}
