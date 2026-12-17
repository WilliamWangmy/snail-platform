package com.snail.platform.function.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.snail.platform.function.payment.entity.PayOrderIdem;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 职责:pay_order_idem 表数据访问;幂等行按 (tenant_id, caller, biz_no) 查询与 CAS 替换指向的 pay_no。
 */
public interface PayOrderIdemMapper extends BaseMapper<PayOrderIdem> {

    /**
     * 已关闭重建 CAS:仅当幂等行仍指向旧支付单时替换为新支付单号。
     *
     * @param tenantId 租户 ID
     * @param caller   调用方标识
     * @param bizNo    业务单号
     * @param oldPayNo 原支付单号
     * @param newPayNo 新支付单号
     * @return 影响行数,1 表示替换成功,0 表示已被并发更新
     */
    @Update("UPDATE pay_order_idem SET pay_no = #{newPayNo} "
            + "WHERE tenant_id = #{tenantId} AND caller = #{caller} AND biz_no = #{bizNo} AND pay_no = #{oldPayNo}")
    int compareAndSetPayNo(@Param("tenantId") Long tenantId, @Param("caller") String caller,
                           @Param("bizNo") String bizNo, @Param("oldPayNo") String oldPayNo,
                           @Param("newPayNo") String newPayNo);

    /**
     * 当前读幂等行(锁定读):MySQL REPEATABLE READ 下普通 SELECT 使用旧 read view,
     * 并发 CAS 失败或唯一键冲突后必须用 FOR UPDATE 读取最新已提交的胜出映射。
     *
     * @param tenantId 租户 ID
     * @param caller   调用方标识
     * @param bizNo    业务单号
     * @return 最新幂等行或 null
     */
    @Select("SELECT tenant_id, caller, biz_no, pay_no FROM pay_order_idem "
            + "WHERE tenant_id = #{tenantId} AND caller = #{caller} AND biz_no = #{bizNo} FOR UPDATE")
    PayOrderIdem selectByKeyForUpdate(@Param("tenantId") Long tenantId, @Param("caller") String caller,
                                      @Param("bizNo") String bizNo);
}
