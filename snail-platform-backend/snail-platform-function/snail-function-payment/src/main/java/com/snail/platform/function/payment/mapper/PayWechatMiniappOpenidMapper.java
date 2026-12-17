package com.snail.platform.function.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.snail.platform.function.payment.entity.PayWechatMiniappOpenid;

/**
 * 职责:pay_wechat_miniapp_openid 表数据访问((app_id, open_id) / (app_id, user_id) 唯一键由数据库兜底)。
 */
public interface PayWechatMiniappOpenidMapper extends BaseMapper<PayWechatMiniappOpenid> {
}
