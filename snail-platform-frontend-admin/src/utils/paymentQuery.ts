import type { PayOrderQuery } from '@/api/payment';
import type { PageParams } from '@/api/types';

/**
 * 职责:管理端支付订单查询参数组装——把筛选表单、日期范围与分页参数合并为接口入参,
 * 集中处理 Element Plus 日期范围清空后运行期为 null 的边界。
 */

/**
 * 组装支付订单查询入参;日期范围可空(清空时不传 beginTime/endTime)。
 *
 * @param query 筛选表单响应式对象
 * @param range 日期范围值,Element Plus 清空时可能为 null
 * @param page 分页参数(pageNum/pageSize)
 * @returns 可直接传给分页接口的查询对象
 */
export function buildPayOrderQuery(
  query: PayOrderQuery,
  range: readonly string[] | null | undefined,
  page: PageParams,
): PayOrderQuery {
  const selected = range ?? [];
  return {
    ...query,
    beginTime: selected[0],
    endTime: selected[1],
    ...page,
  };
}
