import { get, post } from '@/adapter/request';
import type { PageParams, PageResult } from './types';

/**
 * 职责:移动端支付接口封装与类型——最小创建、收银台详情、发起支付、我的支付记录、openid 绑定。
 * 口径:全部经 src/adapter/request.ts 唯一出口;status 为 PENDING/PAID/CLOSED;记录分页 pageNum/rows。
 */

export type PaymentTerminal = 'H5' | 'MINIAPP' | 'APP';
export type PayOrderStatus = 'PENDING' | 'PAID' | 'CLOSED';
export type PaymentPayloadType = 'H5_REDIRECT' | 'ALIPAY_APP' | 'WECHAT_APP' | 'WECHAT_MINIAPP';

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

export interface AvailableChannelVO {
  channelCode: string;
  channelName: string;
}

export interface MobileOrderDetailVO {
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
  availableChannels: AvailableChannelVO[];
  wxMiniappOpenidBound: boolean;
}

export interface PaymentLaunchVO {
  channelCode: string;
  terminal: PaymentTerminal;
  payloadType: PaymentPayloadType;
  payUrl: string | null;
  orderStr: string | null;
  appId: string | null;
  partnerId: string | null;
  prepayId: string | null;
  packageValue: string | null;
  nonceStr: string | null;
  timeStamp: string | null;
  signType: string | null;
  paySign: string | null;
  sign: string | null;
}

export interface MobileOpenidBindVO {
  bound: boolean;
  appId: string;
}

/** 移动端最小创建支付单 */
export function createMobileOrder(payload: { title: string; amount: string }): Promise<PayOrderVO> {
  return post<PayOrderVO>('/system/payment/mobile/orders', payload);
}

/** 移动端订单/收银台详情(含可用渠道与 openid 绑定状态) */
export function getMobileOrder(payNo: string, terminal: PaymentTerminal): Promise<MobileOrderDetailVO> {
  return get<MobileOrderDetailVO>(`/system/payment/mobile/orders/${encodeURIComponent(payNo)}`, { terminal });
}

/** 发起支付并获取按端拉起载荷 */
export function initiatePayment(
  payNo: string,
  body: { channelCode: string; terminal: PaymentTerminal },
): Promise<PaymentLaunchVO> {
  return post<PaymentLaunchVO>(`/system/payment/mobile/orders/${encodeURIComponent(payNo)}/pay`, body);
}

/** 我的支付记录分页(pageNum/pageSize -> rows/total) */
export function pageMyOrders(query: PageParams): Promise<PageResult<PayOrderVO>> {
  return get<PageResult<PayOrderVO>>('/system/payment/mobile/orders', query);
}

/** 绑定微信小程序 openid(code 来自 uni.login) */
export function bindWechatMiniappOpenid(payload: { code: string }): Promise<MobileOpenidBindVO> {
  return post<MobileOpenidBindVO>('/system/payment/mobile/wx/miniapp/openid', payload);
}
