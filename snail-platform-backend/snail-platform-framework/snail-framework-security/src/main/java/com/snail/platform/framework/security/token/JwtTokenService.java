package com.snail.platform.framework.security.token;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.security.SnailSecurityProperties;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 职责:平台 JWT 的唯一签发与校验处,HS256,载荷只放 uid/tid/uname/oid/ver 五项身份事实。
 * 同时是密钥的启动闸门:长度、公开占位字面量、prod 熵三条都在构造期判,不合格拒绝启动(B1-01)。
 * 上游:SnailSecurityConfig 装配;下游:认证链签发、过滤器回验。
 * 不做:refresh token、token 黑名单——无状态到期即失效是本期口径。
 */
public class JwtTokenService {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenService.class);

    /** 用户 ID 载荷键 */
    private static final String CLAIM_UID = "uid";

    /** 租户 ID 载荷键 */
    private static final String CLAIM_TID = "tid";

    /** 登录名载荷键,日志快照直接取用免回查 */
    private static final String CLAIM_UNAME = "uname";

    /** 组织 ID 载荷键,操作日志按部门留痕用;此键加入前签发的令牌无该claim,回验得 null */
    private static final String CLAIM_OID = "oid";

    /** 令牌版本载荷键:改密/重置/停用/强制下线自增,回验与登录人快照比对实现吊销;缺失按 0 计 */
    private static final String CLAIM_VER = "ver";

    /** 统一 401 文案:过期与伪造不可分辨,防时间窗探测 */
    private static final String UNIFIED_401_MESSAGE = "登录状态无效,请重新登录";

    /**
     * 随仓库分发的公开占位密钥(B1-01)。精确匹配,不按长度判——dev 那串 50 字符在"≥32"这条规则下是合法的,
     * 长度判断对它无效;命中即等于"任何读到本仓库源码的人都拿到了签发管理员令牌的能力"。
     * 只放逐字核过的历史字面量,模糊匹配会误伤下游自拟的口令。
     */
    private static final Set<String> PUBLIC_PLACEHOLDER_SECRETS = Set.of(
            "snail-platform-dev-jwt-secret-change-me-0123456789");

    /** HS256 签名密钥 */
    private final byte[] secret;

    /** 令牌有效期 */
    private final Duration ttl;

    /**
     * 读取密钥与有效期,三道闸都在构造期拒绝启动:
     * ① 缺失或短于 32 字符;② 命中公开占位字面量(prod 拒绝、dev 告警放行);
     * ③ prod 额外要求熵——能按 base64 解出 ≥32 字节,否则须显式 `secret-insecure-ack=true`。
     * ②③ 只在 prod 严格,是因为 profile 已无默认值(application.yml),能跑在 dev 就是显式选择;
     * 但②在非 prod 也留一句 warn,免得有人拿 dev 进程直接对外提供演示环境。
     *
     * @param prodProfile 当前激活 profile 是否含 prod;由装配点判定,本类不认 Spring 环境
     */
    public JwtTokenService(SnailSecurityProperties properties, boolean prodProfile) {
        String configured = properties.getJwt().getSecret();
        if (configured == null || configured.length() < 32) {
            throw new IllegalStateException("snail.security.jwt.secret 缺失或短于 32 字符,拒绝启动");
        }
        if (PUBLIC_PLACEHOLDER_SECRETS.contains(configured)) {
            if (prodProfile) {
                throw new IllegalStateException(
                        "snail.security.jwt.secret 是随仓库分发的公开占位值,任何人可用它自签管理员令牌,"
                                + "prod 拒绝启动。请注入 SNAIL_JWT_SECRET(生成:openssl rand -base64 32)");
            }
            log.warn("dev profile 正在使用随仓库分发的公开占位 JWT 密钥:本机开发可用,"
                    + "但这份进程一旦对外提供服务,任何人都能自签平台管理员令牌。要消除本告警请注入 SNAIL_JWT_SECRET");
        }
        if (prodProfile && !properties.getJwt().isSecretInsecureAck() && !hasBase64Entropy(configured)) {
            throw new IllegalStateException("prod 的 snail.security.jwt.secret 熵不足:要求能按 base64 解出 ≥32 字节"
                    + "(生成:openssl rand -base64 32)。密钥来自 KMS 等非 base64 形态时,"
                    + "请显式置 snail.security.jwt.secret-insecure-ack=true,拒绝启动");
        }
        long expireMinutes = properties.getJwt().getExpireMinutes();
        if (expireMinutes <= 0) {
            throw new IllegalStateException("snail.security.jwt.expireMinutes 必须为正数,当前 " + expireMinutes);
        }
        this.secret = configured.getBytes(StandardCharsets.UTF_8);
        this.ttl = Duration.ofMinutes(expireMinutes);
    }

    /** base64 形态且解出 ≥32 字节才算有熵;含空白/非法字符的口令在这里判不合格 */
    private static boolean hasBase64Entropy(String configured) {
        try {
            return Base64.getDecoder().decode(configured).length >= 32;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 签发访问令牌 */
    public String issue(SnailPrincipal principal) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(String.valueOf(principal.userId()))
                .claim(CLAIM_UID, principal.userId())
                .claim(CLAIM_TID, principal.tenantId())
                .claim(CLAIM_UNAME, principal.username())
                .claim(CLAIM_OID, principal.orgId())
                .claim(CLAIM_VER, principal.tokenVersion())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(ttl)))
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).build(), claims);
        try {
            jwt.sign(new MACSigner(secret));
        } catch (JOSEException e) {
            throw new IllegalStateException("JWT 签发失败", e);
        }
        return jwt.serialize();
    }

    /** 有效期秒数,登录响应回带给前端做过期提示 */
    public long expiresInSeconds() {
        return ttl.toSeconds();
    }

    /**
     * 校验算法、签名与有效期,任何不合法(篡改/过期/格式错/算法不符)统一同一句 401 文案,
     * 不区分原因防探测——过期令牌与伪造令牌在响应上不可分辨。
     */
    public SnailPrincipal verify(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            // 显式钉死 HS256:MACVerifier 接受 HS256/384/512 全家族,未来引入第二密钥家族时
            // 不加这一行就可能被"换算法头"绕过;单一密钥下也保持算法断言的纪律
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw BizException.unauthorized(UNIFIED_401_MESSAGE);
            }
            if (!jwt.verify(new MACVerifier(secret))) {
                throw BizException.unauthorized(UNIFIED_401_MESSAGE);
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (claims.getExpirationTime() == null || claims.getExpirationTime().before(new Date())) {
                throw BizException.unauthorized(UNIFIED_401_MESSAGE);
            }
            Long ver = claims.getLongClaim(CLAIM_VER);
            return new SnailPrincipal(
                    claims.getLongClaim(CLAIM_UID),
                    claims.getLongClaim(CLAIM_TID),
                    claims.getStringClaim(CLAIM_UNAME),
                    claims.getLongClaim(CLAIM_OID),
                    ver == null ? 0L : ver);
        } catch (ParseException | JOSEException e) {
            throw BizException.unauthorized(UNIFIED_401_MESSAGE);
        }
    }
}
