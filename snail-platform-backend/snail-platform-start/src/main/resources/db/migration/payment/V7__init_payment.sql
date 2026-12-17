-- =========================================================
-- 支付域全量脚本:建表 + 渠道配置预置 + 菜单权限种子,一个文件装齐
-- 干什么:pay_order / pay_order_idem / pay_order_channel / pay_channel_config /
--         pay_channel_record / pay_wechat_miniapp_openid 六张表与索引;
--         pay_channel_config 预置 ALIPAY(SANDBOX) 与 WECHAT(TEST) 两行默认禁用配置;
--         平台面支付渠道配置/支付订单管理、租户面支付订单菜单与按钮权限;默认租户 admin 平台面补授
-- 能否重跑:不能;Flyway 版本迁移仅执行一次,重放需整库重建
-- 前置条件:先跑 V1(系统域),菜单挂在 sys_menu 的 2 号平台目录与 1 号系统目录下
-- 租户口径:pay_order / pay_order_channel 继承 TenantAuditedEntity(tenant_id + 审计四列)由拦截器托管;
--           pay_channel_config / pay_channel_record / pay_order_idem / pay_wechat_miniapp_openid
--           登记 ignore-tables,pay_order_idem 显式写 tenant_id 并以 (tenant_id, caller, biz_no) 为主键
-- 回调去重:仅 process_result='SUCCESS' 的成功记录写 notify_id 并占用 (channel_code, notify_id) 唯一键;
--           失败/超时/限流/验签失败记录 notify_id=NULL,原始通知 ID 写非唯一 external_notify_id 供审计
-- =========================================================

CREATE TABLE pay_order (
    id                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '支付单主键',
    pay_no            VARCHAR(32)  NOT NULL COMMENT '全局唯一支付单号,同时作为渠道 out_trade_no(6~32 字符)',
    caller            VARCHAR(64)  NOT NULL COMMENT '调用方标识',
    biz_no            VARCHAR(64)  NOT NULL COMMENT '调用方业务单号',
    tenant_id         BIGINT       NOT NULL DEFAULT 1 COMMENT '归属租户ID,租户拦截器注入',
    user_id           BIGINT       NOT NULL COMMENT '付款用户ID',
    title             VARCHAR(200) NOT NULL COMMENT '订单标题',
    amount            BIGINT       NOT NULL COMMENT '金额,单位分,>0',
    currency          CHAR(3)      NOT NULL DEFAULT 'CNY' COMMENT '币种,本期固定 CNY',
    status            TINYINT      NOT NULL DEFAULT 0 COMMENT '状态:0 待支付 1 已支付 2 已关闭',
    channel_code      VARCHAR(16)  DEFAULT NULL COMMENT '成功渠道:ALIPAY/WECHAT',
    channel_trade_no  VARCHAR(64)  DEFAULT NULL COMMENT '渠道交易号',
    paid_time         DATETIME     DEFAULT NULL COMMENT '渠道支付时间或确认支付时间',
    expire_time       DATETIME     NOT NULL COMMENT '过期时间,创建时间 + 30 分钟',
    notify_state      TINYINT      NOT NULL DEFAULT 0 COMMENT '通知状态:0 无需/未触发 1 待发送 2 已发送 3 失败待重试 4 发送中',
    notify_retry_count INT         NOT NULL DEFAULT 0 COMMENT '通知重试次数',
    notify_next_time  DATETIME     DEFAULT NULL COMMENT '下次通知补偿时间',
    create_by         BIGINT       DEFAULT NULL COMMENT '创建人用户ID',
    create_time       DATETIME     DEFAULT NULL COMMENT '创建时间',
    update_by         BIGINT       DEFAULT NULL COMMENT '修改人用户ID',
    update_time       DATETIME     DEFAULT NULL COMMENT '修改时间',
    deleted           TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除:0 正常 1 已删',
    PRIMARY KEY (id),
    UNIQUE KEY uk_pay_order_pay_no (pay_no),
    KEY idx_pay_order_biz (caller, biz_no),
    KEY idx_pay_order_tenant_user (tenant_id, user_id, create_time),
    KEY idx_pay_order_status_expire (status, expire_time),
    KEY idx_pay_order_channel_trade (channel_code, channel_trade_no),
    KEY idx_pay_order_notify (notify_state, notify_next_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付单:平台统一商户支付订单,租户托管';

CREATE TABLE pay_order_idem (
    tenant_id BIGINT      NOT NULL COMMENT '归属租户ID,显式写入(ignore 表)',
    caller    VARCHAR(64) NOT NULL COMMENT '调用方标识',
    biz_no    VARCHAR(64) NOT NULL COMMENT '调用方业务单号',
    pay_no    VARCHAR(32) NOT NULL COMMENT '指向该租户+调用方+业务单号的最新支付单号',
    PRIMARY KEY (tenant_id, caller, biz_no),
    KEY idx_pay_order_idem_pay_no (pay_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付单业务幂等映射:平台级 ignore 表,显式租户列';

CREATE TABLE pay_order_channel (
    id                BIGINT      NOT NULL AUTO_INCREMENT COMMENT '渠道尝试主键',
    tenant_id         BIGINT      NOT NULL DEFAULT 1 COMMENT '租户ID,租户拦截器注入',
    pay_no            VARCHAR(32) NOT NULL COMMENT '支付单号',
    channel_code      VARCHAR(16) NOT NULL COMMENT '渠道:ALIPAY/WECHAT',
    terminal          VARCHAR(16) NOT NULL COMMENT '最近发起端:H5/MINIAPP/APP',
    channel_trade_no  VARCHAR(64) DEFAULT NULL COMMENT '渠道交易号',
    status            TINYINT     NOT NULL DEFAULT 0 COMMENT '尝试状态:0 进行中/未关闭 1 已确认支付 2 已关闭',
    last_query_time   DATETIME    DEFAULT NULL COMMENT '最近查单时间,主动查单节流',
    create_by         BIGINT      DEFAULT NULL COMMENT '创建人用户ID',
    create_time       DATETIME    DEFAULT NULL COMMENT '创建时间',
    update_by         BIGINT      DEFAULT NULL COMMENT '修改人用户ID',
    update_time       DATETIME    DEFAULT NULL COMMENT '修改时间',
    deleted           TINYINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除:0 正常 1 已删',
    PRIMARY KEY (id),
    UNIQUE KEY uk_pay_channel_attempt (pay_no, channel_code),
    KEY idx_pay_order_channel_tenant (tenant_id, pay_no),
    KEY idx_pay_order_channel_scan (status, last_query_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付单渠道尝试:每支付单每渠道一行,支持切换渠道重试与逐渠道查/关';

CREATE TABLE pay_channel_config (
    id                              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '配置主键',
    channel_code                    VARCHAR(16)  NOT NULL COMMENT '渠道:ALIPAY/WECHAT',
    environment                     VARCHAR(16)  NOT NULL COMMENT '环境:支付宝 SANDBOX/PROD,微信 PROD/TEST',
    enabled                         TINYINT      NOT NULL DEFAULT 0 COMMENT '启用开关:0 禁用 1 启用',
    app_id_h5                       VARCHAR(64)  DEFAULT NULL COMMENT 'H5 应用标识',
    app_id_miniapp                  VARCHAR(64)  DEFAULT NULL COMMENT '小程序应用标识',
    app_id_app                      VARCHAR(64)  DEFAULT NULL COMMENT 'App 应用标识',
    merchant_id                     VARCHAR(64)  DEFAULT NULL COMMENT '商户号/商户标识',
    platform_public_key_id          VARCHAR(128) DEFAULT NULL COMMENT '微信支付公钥ID(PUB_KEY_ID_ 前缀)',
    merchant_cert_serial            VARCHAR(128) DEFAULT NULL COMMENT '商户API证书序列号',
    merchant_private_key_ciphertext TEXT         DEFAULT NULL COMMENT '商户私钥密文,enc:v1:Base64(iv||ciphertext||tag)',
    platform_public_key_ciphertext  TEXT         DEFAULT NULL COMMENT '支付宝公钥/微信支付公钥密文',
    api_v3_key_ciphertext           TEXT         DEFAULT NULL COMMENT '微信 APIv3 密钥密文',
    miniapp_app_secret_ciphertext   TEXT         DEFAULT NULL COMMENT '小程序 appSecret 密文',
    config_version                  INT          NOT NULL DEFAULT 1 COMMENT '配置版本,每次变更递增',
    PRIMARY KEY (id),
    UNIQUE KEY uk_pay_channel_config_code (channel_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付渠道配置:平台级单生效配置,V7 预置两行默认禁用';

CREATE TABLE pay_channel_record (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '记录主键',
    pay_no             VARCHAR(32)  DEFAULT NULL COMMENT '支付单号;回调入口防护失败时尚未解析可为空',
    channel_code       VARCHAR(16)  NOT NULL COMMENT '渠道:ALIPAY/WECHAT',
    record_type        VARCHAR(16)  NOT NULL COMMENT '记录类型:NOTIFY/QUERY/CLOSE/SYNC',
    notify_id          VARCHAR(128) DEFAULT NULL COMMENT '渠道通知ID;仅成功处理记录写入并占唯一键,失败记录为 NULL',
    external_notify_id VARCHAR(128) DEFAULT NULL COMMENT '原始渠道通知ID快照(非唯一),失败记录与成功记录均保留审计',
    channel_trade_no   VARCHAR(64)  DEFAULT NULL COMMENT '渠道交易号',
    channel_status     VARCHAR(32)  DEFAULT NULL COMMENT '渠道原始状态/交易状态',
    process_result     VARCHAR(16)  NOT NULL COMMENT '处理结果:SUCCESS/SIGN_FAILED/NOTIFY_ID_MISSING/RATE_LIMITED/TIMEOUT/FAILED/IGNORED 等',
    error_message      VARCHAR(500) DEFAULT NULL COMMENT '失败/异常摘要,不含密钥与回调原文',
    tenant_id          BIGINT       DEFAULT NULL COMMENT '租户快照',
    create_time        DATETIME     NOT NULL COMMENT '记录时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_pay_record_channel_notify (channel_code, notify_id),
    KEY idx_pay_record_pay_no (pay_no, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付渠道处理摘要:只增不删,回调/查单/关闭/同步留痕';

CREATE TABLE pay_wechat_miniapp_openid (
    id        BIGINT       NOT NULL AUTO_INCREMENT COMMENT '绑定主键',
    app_id    VARCHAR(64)  NOT NULL COMMENT '微信小程序 appid,必须等于当前配置 app_id_miniapp',
    open_id   VARCHAR(128) NOT NULL COMMENT '微信小程序 openid',
    user_id   BIGINT       NOT NULL COMMENT '平台用户ID',
    tenant_id BIGINT       NOT NULL COMMENT '用户归属租户ID快照',
    PRIMARY KEY (id),
    UNIQUE KEY uk_wx_miniapp_appid_openid (app_id, open_id),
    UNIQUE KEY uk_wx_miniapp_appid_user (app_id, user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '微信小程序 openid 与平台用户绑定:不得跨用户/跨 appid 复用,不存 session_key';

-- ---------- 渠道配置预置 ----------
-- 空库首次加载即有配置可编辑;默认禁用、默认环境 ALIPAY=SANDBOX / WECHAT=TEST,其余字段空
INSERT INTO pay_channel_config (channel_code, environment, enabled, config_version)
VALUES ('ALIPAY', 'SANDBOX', 0, 1),
       ('WECHAT', 'TEST', 0, 1);

-- ---------- 菜单与权限码种子 ----------
-- 平台面(scope=1):支付渠道配置 / 支付订单管理;租户面(scope=2):支付订单只读
-- 菜单 ID 接在平台 2xx 与租户 16x 之后,250/260/190 及子节点无冲突
INSERT INTO sys_menu
(menu_id, parent_id, menu_name, menu_type, target, scope, path, component, perm_code, icon, sort, visible, is_system, create_time)
VALUES
(250,  2,   '支付渠道配置', 2, 1, 1, '/platform/payment/channel', 'platform/payment/channel/index', 'platform:payment:channel:list',   'Coin',   7, 0, 1, NOW()),
(2501, 250, '修改渠道配置', 3, 1, 1, NULL, NULL, 'platform:payment:channel:update', NULL,     1, 0, 1, NOW()),
(260,  2,   '支付订单管理', 2, 1, 1, '/platform/payment/order',   'platform/payment/order/index',   'platform:payment:order:list',     'Money',  8, 0, 1, NOW()),
(2601, 260, '关闭订单',     3, 1, 1, NULL, NULL, 'platform:payment:order:close',    NULL,     1, 0, 1, NOW()),
(2602, 260, '同步渠道状态', 3, 1, 1, NULL, NULL, 'platform:payment:order:sync',     NULL,     2, 0, 1, NOW()),
(2603, 260, '通用创建支付单', 3, 1, 1, NULL, NULL, 'platform:payment:order:create', NULL,     3, 0, 1, NOW()),
(190,  1,   '支付订单',     2, 1, 2, '/system/payment/order',     'system/payment/order/index',     'system:payment:order:list',       'Money', 10, 0, 1, NOW());

-- ---------- 默认租户 admin 的平台面授权 ----------
-- 与 V2/V4/V5 同口径:INSERT IGNORE 保幂等,只补 scope=1 平台面;租户面按 A 语义隐式全量
INSERT IGNORE INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM sys_role r
JOIN sys_menu m ON m.scope = 1 AND m.deleted = 0
WHERE r.tenant_id = 1
  AND r.role_code = 'admin'
  AND r.deleted = 0;
