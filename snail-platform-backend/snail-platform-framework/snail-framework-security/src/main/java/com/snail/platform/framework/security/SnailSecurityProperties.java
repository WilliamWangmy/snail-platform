package com.snail.platform.framework.security;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 职责:认证构件的配置单点。密钥与有效期在 yml 声明,生产用环境变量覆盖,代码不落真实口令;
 * 跨域来源默认留空(不启用 CORS),只在前后端分域部署时按名白名单放开。
 * 上游:application*.yml 的 snail.security 段;下游:SnailSecurityConfig、JwtTokenService。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "snail.security")
public class SnailSecurityProperties {

    /** JWT 签发配置 */
    private final Jwt jwt = new Jwt();

    /** 跨域配置 */
    private final Cors cors = new Cors();

    /** 指标抓取闸门配置 */
    private final Metrics metrics = new Metrics();

    /**
     * 可信代理网段(CIDR 或单 IP)。留空 = 应用直接暴露,客户端 IP 一律取 remoteAddr,
     * X-Forwarded-For 一个字都不读——这是安全默认而不是"没配完"。
     * 只有当直连对端命中这里的网段时,ClientIpResolver 才沿转发头链回退到第一个不可信跳。
     */
    private List<String> trustedProxies = new ArrayList<>();

    @Getter
    @Setter
    public static class Cors {

        /** 允许的前端来源(如 https://admin.example.com),逗号分隔;留空即不启用 CORS——同源部署与开发期代理都不需要 */
        private List<String> allowedOrigins = new ArrayList<>();
    }

    @Getter
    @Setter
    public static class Jwt {

        /** HS256 签名密钥,至少 32 字符;启动即校验,短了就拒绝启动而不是运行到签发才炸 */
        private String secret;

        /** 令牌有效期(分钟);正数校验在 JwtTokenService 构造期,与密钥校验同点拒绝 */
        private long expireMinutes = 120;

        /**
         * prod 密钥熵校验的显式豁免(B1-01):默认 false,即生产密钥必须能按 base64 解出 ≥32 字节。
         * 置 true 只用于"密钥来源不是 base64 但确实高熵"(如 KMS 发的 64 位随机串),
         * 它不是"我知道有风险但懒得改"的开关——真要放过弱密钥才写它,且必须带来源说明。
         */
        private boolean secretInsecureAck;
    }

    /**
     * `/actuator/prometheus` 的抓取闸门(B10-01)。该端点原先整体进安全白名单,
     * 匿名即可拉走连接池水位、慢 SQL 计数、在线人数与全部 metric 名——等于把内部拓扑交给外部。
     * 口径:账号或口令任一留空即恒 401(等于关闭),来源不在 allowed-cidrs 内同样 401;
     * 两条都在代码里判,不依赖部署侧的安全组是否配了。
     */
    @Getter
    @Setter
    public static class Metrics {

        /** 抓取账号;留空即端点不可用 */
        private String username = "";

        /** 抓取口令;环境变量注入,共享配置与代码都不落真值 */
        private String password = "";

        /** 允许抓取的来源网段;默认只放环回,跨机部署由运维显式加 Prometheus 服务器网段 */
        private List<String> allowedCidrs = new ArrayList<>(List.of("127.0.0.0/8", "::1/128"));
    }
}
