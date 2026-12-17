import { get, post, put } from './http';
import type { PageParams, PageResult } from './types';

/**
 * 职责:管理端支付接口封装与类型——渠道配置、平台订单与租户订单,全部经唯一 axios 出口。
 * 口径:status 为字符串枚举 PENDING/PAID/CLOSED;金额展示用后端 amount(两位小数)或 amountFen;
 * 密钥字段仅提交用户新输入的值,不接收/不传递旧明文或密文。
 */

export type ChannelCode = 'ALIPAY' | 'WECHAT';
export type PayOrderStatus = 'PENDING' | 'PAID' | 'CLOSED';

/** 渠道配置脱敏出参 */
export interface ChannelConfigVO {
  channelCode: ChannelCode;
  channelName: string;
  environment: string;
  enabled: boolean;
  appIdH5: string | null;
  appIdMiniapp: string | null;
  appIdApp: string | null;
  merchantId: string | null;
  merchantCertSerial: string | null;
  wechatPublicKeyId: string | null;
  secretConfigured: Record<string, boolean>;
  perEndReady: Record<string, boolean>;
  notifyUrl: string;
  configVersion: number;
}

/** 渠道配置保存入参:密钥字段留空表示保留已存密文 */
export interface ChannelConfigSavePayload {
  environment: string;
  enabled: boolean;
  appIdH5?: string;
  appIdMiniapp?: string;
  appIdApp?: string;
  merchantId?: string;
  merchantCertSerial?: string;
  wechatPublicKeyId?: string;
  merchantPrivateKey?: string;
  alipayPublicKey?: string;
  wechatPublicKey?: string;
  apiV3Key?: string;
  miniappAppSecret?: string;
}

export interface PayOrderListVO {
  payNo: string;
  bizNo: string;
  caller: string;
  title: string;
  amountFen: number;
  amount: string;
  currency: string;
  status: PayOrderStatus;
  channelCode: string | null;
  userId: number;
  username: string | null;
  userNickname: string | null;
  tenantId: number;
  tenantName: string | null;
  paidTime: string | null;
  expireTime: string | null;
  createTime: string | null;
}

export interface ChannelRecordVO {
  channelCode: string;
  recordType: string;
  channelTradeNo: string | null;
  channelStatus: string | null;
  processResult: string;
  errorMessage: string | null;
  createTime: string | null;
}

export interface PayOrderDetailVO {
  payNo: string;
  bizNo: string;
  caller: string;
  title: string;
  amountFen: number;
  amount: string;
  currency: string;
  status: PayOrderStatus;
  channelCode: string | null;
  channelTradeNo: string | null;
  paidTime: string | null;
  expireTime: string | null;
  createTime: string | null;
  userId: number;
  username: string | null;
  userNickname: string | null;
  tenantId: number;
  tenantName: string | null;
  records: ChannelRecordVO[];
}

export interface PayOrderVO {
  payNo: string;
  bizNo: string;
  caller: string;
  title: string;
  amountFen: number;
  amount: string;
  currency: string;
  status: PayOrderStatus;
  channelCode: string | null;
  channelTradeNo: string | null;
  paidTime: string | null;
  expireTime: string | null;
  createTime: string | null;
  userId: number;
  tenantId: number;
}

export interface CloseOrderResultVO {
  status: 'PAID' | 'CLOSED';
  channelResults: string[];
}

export interface PayOrderQuery extends PageParams {
  payNo?: string;
  bizNo?: string;
  channelCode?: string;
  status?: PayOrderStatus | '';
  beginTime?: string;
  endTime?: string;
  userKeyword?: string;
}

/** 查询两渠道脱敏配置 */
export function listChannelConfigs(): Promise<ChannelConfigVO[]> {
  return get<ChannelConfigVO[]>('/platform/payment/channel-config');
}

/** 保存指定渠道配置(密钥留空保留、非空覆盖) */
export function saveChannelConfig(
  channelCode: ChannelCode,
  payload: ChannelConfigSavePayload,
): Promise<ChannelConfigVO> {
  return put<ChannelConfigVO>(`/platform/payment/channel-config/${channelCode}`, payload);
}

/** 平台订单分页(跨租户) */
export function pagePlatformOrders(query: PayOrderQuery): Promise<PageResult<PayOrderListVO>> {
  return get<PageResult<PayOrderListVO>>('/platform/payment/orders', query);
}

/** 平台订单详情 */
export function getPlatformOrder(payNo: string): Promise<PayOrderDetailVO> {
  return get<PayOrderDetailVO>(`/platform/payment/orders/${encodeURIComponent(payNo)}`);
}

/** 平台关闭待支付订单 */
export function closePlatformOrder(payNo: string): Promise<CloseOrderResultVO> {
  return post<CloseOrderResultVO>(`/platform/payment/orders/${encodeURIComponent(payNo)}/close`);
}

/** 平台同步渠道状态 */
export function syncPlatformOrder(payNo: string): Promise<PayOrderVO> {
  return post<PayOrderVO>(`/platform/payment/orders/${encodeURIComponent(payNo)}/sync`);
}

/** 租户订单分页(只读本租户) */
export function pageTenantOrders(query: PayOrderQuery): Promise<PageResult<PayOrderListVO>> {
  return get<PageResult<PayOrderListVO>>('/system/payment/orders', query);
}

/** 租户订单详情(只读本租户) */
export function getTenantOrder(payNo: string): Promise<PayOrderDetailVO> {
  return get<PayOrderDetailVO>(`/system/payment/orders/${encodeURIComponent(payNo)}`);
}
