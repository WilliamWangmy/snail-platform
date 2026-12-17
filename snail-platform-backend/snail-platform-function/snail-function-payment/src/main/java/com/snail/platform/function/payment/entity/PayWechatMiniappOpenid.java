package com.snail.platform.function.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 职责:pay_wechat_miniapp_openid 表 PO。微信小程序 openid 与平台用户绑定(ignore 表),
 * 唯一约束 (app_id, open_id) 与 (app_id, user_id),不存 session_key,不改变现有登录会话。
 */
@Getter
@Setter
@TableName("pay_wechat_miniapp_openid")
public class PayWechatMiniappOpenid {

    /** 绑定主键 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 微信小程序 appId */
    private String appId;

    /** 微信 openid */
    private String openId;

    /** 平台用户 ID */
    private Long userId;

    /** 用户归属租户 ID 快照 */
    private Long tenantId;
}
