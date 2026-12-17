import type { PayOrderStatus } from '@/api/payment';

/**
 * 职责:移动端支付页面共享展示工具——支付状态文案/样式与时间格式化集中单点,
 * 避免收银台、结果页、记录页、详情页各自复制导致状态映射漂移。
 */

/** 后端状态字符串枚举到中文文案的唯一映射 */
const STATUS_LABEL: Record<PayOrderStatus, string> = {
  PENDING: '待支付',
  PAID: '已支付',
  CLOSED: '已关闭',
};

/**
 * 取状态中文文案;未知值原样回显兜底。
 *
 * @param status 后端返回的支付单状态
 * @returns 展示文案
 */
export function paymentStatusLabel(status: PayOrderStatus): string {
  return STATUS_LABEL[status] ?? status;
}

/**
 * 取状态样式类名:已支付 paid、待支付 pending、其余 closed。
 *
 * @param status 后端返回的支付单状态
 * @returns 样式类名后缀
 */
export function paymentStatusClass(status: PayOrderStatus): string {
  if (status === 'PAID') return 'paid';
  if (status === 'PENDING') return 'pending';
  return 'closed';
}

/**
 * 格式化后端 ISO 局部日期时间为展示文本(yyyy-MM-dd HH:mm:ss),空值显示破折号。
 *
 * @param value 后端时间字符串,可空
 * @returns 展示时间文本
 */
export function formatPaymentTime(value: string | null | undefined): string {
  return value ? value.replace('T', ' ').slice(0, 19) : '—';
}
