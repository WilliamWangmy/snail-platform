// @vitest-environment node
import { describe, expect, it } from 'vitest';
import { buildPayOrderQuery } from '@/utils/paymentQuery';

describe('buildPayOrderQuery', () => {
  it('日期范围清空为 null 时仍返回可查询入参且不带起止时间', () => {
    const result = buildPayOrderQuery(
      { payNo: 'PAY1', status: 'PENDING' },
      null,
      { pageNum: 2, pageSize: 20 },
    );
    expect(result.payNo).toBe('PAY1');
    expect(result.status).toBe('PENDING');
    expect(result.beginTime).toBeUndefined();
    expect(result.endTime).toBeUndefined();
    expect(result.pageNum).toBe(2);
    expect(result.pageSize).toBe(20);
  });

  it('日期范围正常时把起止时间带入查询且分页参数覆盖同名字段', () => {
    const result = buildPayOrderQuery(
      { payNo: '' },
      ['2026-12-01T00:00:00', '2026-12-17T23:59:59'],
      { pageNum: 1, pageSize: 10 },
    );
    expect(result.beginTime).toBe('2026-12-01T00:00:00');
    expect(result.endTime).toBe('2026-12-17T23:59:59');
    expect(result.pageNum).toBe(1);
  });
});
