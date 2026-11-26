package com.snail.platform.framework.security.web;

import com.snail.platform.framework.core.web.ClientIpResolver;
import com.snail.platform.framework.security.SnailSecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 职责:`/actuator/prometheus` 的抓取闸门——来源网段 + Basic 凭证两道,缺一不可(B10-01)。
 * 为什么要它:该端点原先整条进安全白名单,任何能连上端口的人匿名就能拉走连接池水位、
 * 慢 SQL 计数、在线人数与全部指标名,等于把内部拓扑白送给外部;而它又不能走 JWT
 * (Prometheus 服务端抓取不带业务令牌),所以只能给它单独一套凭证口径。
 * 口径:账号或口令任一留空即恒 401(未配置=未开放,不是"默认放开");
 * 来源判定用 ClientIpResolver 的结果而不是 remoteAddr,代理后的 Prometheus 才不会永远被判成代理机。
 * 上游:SnailSecurityConfig 挂在 SnailAuthFilter 之前;下游:actuator 的 prometheus 端点。
 * 约束:不作为 Spring Bean 注册(同 SnailAuthFilter),否则会被容器再挂一遍全局 filter 链。
 */
public class MetricsScrapeFilter extends OncePerRequestFilter {

    /** 只管这一个路径:其余 actuator 端点(health)仍按白名单外的常规口径走 JWT */
    private static final String PROMETHEUS_PATH = "/actuator/prometheus";

    /** 抓取方凭此头识别"要带 Basic 来",缺了它 Prometheus 只会报 401 而不知原因 */
    private static final String CHALLENGE = "Basic realm=\"snail-metrics\"";

    private final SnailSecurityProperties.Metrics config;

    /** 客户端 IP 单点(可信代理链已判定) */
    private final ClientIpResolver clientIp;

    /** 允许抓取的来源网段,复用同一套 CIDR 解析 */
    private final ClientIpResolver allowedSources;

    public MetricsScrapeFilter(SnailSecurityProperties.Metrics config, ClientIpResolver clientIp) {
        this.config = config;
        this.clientIp = clientIp;
        this.allowedSources = new ClientIpResolver(config.getAllowedCidrs());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 取 servletPath 而非 requestURI:后者含 context-path,配了前缀的部署会让本闸永不命中
        return !PROMETHEUS_PATH.equals(request.getServletPath());
    }

    /** 网段外或未认证即 401 并给挑战头;不写响应体,抓取端只看状态码 */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String source = clientIp.resolve(request);
        if (source == null || !allowedSources.matches(source) || !credentialsMatch(request)) {
            response.setHeader("WWW-Authenticate", CHALLENGE);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * 凭证比对:先判配置是否为空(空即拒绝,不给"空口令也能进"的机会),
     * 再定长比较——用户名与口令都过 MessageDigest.isEqual,避免按字节提前返回变成可测的时序 oracle。
     */
    private boolean credentialsMatch(HttpServletRequest request) {
        String configuredUser = config.getUsername();
        String configuredPass = config.getPassword();
        if (configuredUser.isBlank() || configuredPass.isBlank()) {
            return false;
        }
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Basic ", 0, 6)) {
            return false;
        }
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return false;
        }
        int colon = decoded.indexOf(':');
        if (colon < 0) {
            return false;
        }
        return MessageDigest.isEqual(decoded.substring(0, colon).getBytes(StandardCharsets.UTF_8),
                configuredUser.getBytes(StandardCharsets.UTF_8))
                && MessageDigest.isEqual(decoded.substring(colon + 1).getBytes(StandardCharsets.UTF_8),
                configuredPass.getBytes(StandardCharsets.UTF_8));
    }
}
