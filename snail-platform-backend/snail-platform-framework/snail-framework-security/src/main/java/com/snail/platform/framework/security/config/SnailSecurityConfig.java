package com.snail.platform.framework.security.config;

import com.snail.platform.framework.core.web.ClientIpResolver;
import com.snail.platform.framework.security.SnailSecurityProperties;
import com.snail.platform.framework.security.authority.UserAuthorityProvider;
import com.snail.platform.framework.security.login.LoginUserProvider;
import com.snail.platform.framework.security.heartbeat.SessionHeartbeatPort;
import com.snail.platform.framework.security.token.JwtTokenService;
import com.snail.platform.framework.security.web.ForcePasswordChangeFilter;
import com.snail.platform.framework.security.web.MetricsScrapeFilter;
import com.snail.platform.framework.security.web.SnailAuthFilter;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * 职责:HTTP 安全链的唯一装配——无状态 JWT、白名单放行、其余一律认证;401/403 输出 R 同构 JSON。
 * 白名单只收认证入口与接口文档路径,业务端点不允许加进来;
 * 唯一的例外是 /actuator/prometheus——抓取端拿不到 JWT,故由 MetricsScrapeFilter 自带一套网段+Basic 闸门,
 * 白名单在这里只代表"JWT 链不管它",不等于"谁都能拉"。
 * 权限码两层:METHOD 级 @PreAuthorize 判接口准入,过滤器经 UserAuthorityProvider 注入当前用户权限码。
 * 上游:framework-security 的令牌服务、认证过滤器与权限端口;下游:全部 HTTP 请求。
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(SnailSecurityProperties.class)
public class SnailSecurityConfig {

    /** 生产 profile 名:可信代理缺省只在它上面告警,dev/test 直连调试不该被噪声打扰 */
    private static final String PROD_PROFILE = "prod";

    private static final Logger log = LoggerFactory.getLogger(SnailSecurityConfig.class);

    /** 认证入口白名单;登录相关窄开口,别扩 */
    private static final String[] AUTH_WHITELIST = {
            // 登录页统一开关(短信登录/忘记密码/注册三总开关与第三方开放来源):登录页未认证就要读,入白名单
            "/system/auth/options",
            "/system/auth/captcha",
            "/system/auth/login",
            // 短信三端点与第三方扫码端点同为认证入口:方法级 permitAll 不被 HTTP 授权层感知,必须在此放行
            "/system/auth/sms-captcha",
            "/system/auth/login-sms",
            "/system/auth/login-sms/pick",
            // 忘记密码(手机/邮箱发码+重置)与开放注册同为无登录态的认证入口:方法级 permitAll
            // 不被 HTTP 授权层感知,必须在此放行;端点自身有图形验证码/短信码与限流闸兜底
            "/system/auth/forgot-password/**",
            "/system/auth/register/**",
            "/system/auth/oauth/**",
            // Prometheus 抓取端点:服务端定时拉取不带 JWT,不进白名单则恒 401(方案_Prometheus监控接入.md §2.3)。
            // 白名单只解决"JWT 链不管它",真正的暴露面由 MetricsScrapeFilter 收:来源网段 + Basic 凭证缺一即 401(B10-01)。
            // 独立 management.server.port + 内网安全组仍建议叠加,但那属部署侧,代码不能假设它已配好。
            "/actuator/prometheus",
            // 支付渠道异步回调:微信/支付宝服务端无 JWT,精确前缀放行;入口强制验签解密 +
            // PaymentCallbackGuardFilter(Content-Type/64KB/限流/4.5s 超时),其余支付接口仍需认证
            "/system/payment/callback/**"
    };

    /** 接口文档白名单:仅在 springdoc 实际启用时拼入,生产忘关文档端点也不会裸奔 */
    private static final String[] DOC_WHITELIST = {
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html"
    };

    /** 令牌服务:构造期校验密钥长度、公开占位字面量与 prod 熵,配置不合格在这里拒绝启动(B1-01) */
    @Bean
    public JwtTokenService jwtTokenService(SnailSecurityProperties properties, Environment environment) {
        return new JwtTokenService(properties, List.of(environment.getActiveProfiles()).contains(PROD_PROFILE));
    }

    /**
     * 客户端 IP 单点(B1-03)。类住 core、Bean 造在这里:core 不认配置,
     * 而认证风控与操作日志切面都要能按类型注入同一个口径,免得两处各判一次 XFF 是否可信。
     */
    @Bean
    public ClientIpResolver clientIpResolver(SnailSecurityProperties properties, Environment environment) {
        // 留空本身是安全默认(只信 remoteAddr),但在反向代理后面它是"错得静悄悄"的配置:
        // 全部访客会并进代理机同一个 IP 桶,登录锁定变成全局封禁、验证码限流形同虚设,所以 prod 缺失时必须启动期告警
        if (properties.getTrustedProxies().isEmpty()
                && List.of(environment.getActiveProfiles()).contains(PROD_PROFILE)) {
            log.warn("prod 未配置 snail.security.trusted-proxies:客户端 IP 一律取 remoteAddr。"
                    + "若应用位于反向代理之后,所有请求会并进代理机同一个 IP 桶——登录锁定与验证码限流即失去意义。");
        }
        return new ClientIpResolver(properties.getTrustedProxies());
    }

    /** 安全链:无状态、白名单放行、其余认证;认证过滤器在前,强制改密闸在其后 */
    @Bean
    public SecurityFilterChain snailSecurityFilterChain(HttpSecurity http, SnailSecurityProperties properties,
                                                        JwtTokenService jwtTokenService,
                                                        ClientIpResolver clientIpResolver,
                                                        ObjectProvider<UserAuthorityProvider> authorityProviders,
                                                        ObjectProvider<LoginUserProvider> loginUserProviders,
                                                        ObjectProvider<SessionHeartbeatPort> heartbeats,
                                                        Environment environment)
            throws Exception {
        List<String> whitelist = new ArrayList<>(List.of(AUTH_WHITELIST));
        if (environment.getProperty("springdoc.api-docs.enabled", Boolean.class, true)) {
            whitelist.addAll(List.of(DOC_WHITELIST));
        }
        http.csrf(csrf -> csrf.disable())
                .cors(cors -> {
                    CorsConfigurationSource corsSource = corsSource(properties.getCors());
                    if (corsSource != null) {
                        cors.configurationSource(corsSource);
                    }
                })
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        // 一条覆盖全部方法即可:GET 一条是冗余的白名单分裂,保持单点便于审计
                        .requestMatchers(whitelist.toArray(String[]::new)).permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new SnailAuthFilter(jwtTokenService, authorityProviders, loginUserProviders, heartbeats),
                        UsernamePasswordAuthenticationFilter.class)
                // 参照类必须在调用前已登记 order:HttpSecurity 只在 addFilter* 当时把新过滤器的类名与其 order
                // 写进 FilterOrderRegistration,所以拿 SnailAuthFilter 当锚点的两条只能排在它后面,否则启动即抛
                // 「does not have a registered order」。链的最终次序按 order 数值排,与调用先后无关。
                .addFilterBefore(new MetricsScrapeFilter(properties.getMetrics(), clientIpResolver),
                        SnailAuthFilter.class)
                .addFilterAfter(new ForcePasswordChangeFilter(), SnailAuthFilter.class)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, ex) ->
                                writeJson(response, 401, "未认证或登录已过期"))
                        .accessDeniedHandler((request, response, ex) ->
                                writeJson(response, 403, "无权限访问")));
        return http.build();
    }

    /**
     * 跨域来源白名单装配:未配置即返回 null,过滤器链保持不下发 CORS 头。
     * 口径:令牌走 Authorization 头而不是 Cookie,故 allowCredentials 保持默认 false,
     * 来源必须逐名写全(不给 *),避免任意站点借无凭证跨域打到内网管理端。
     */
    private static CorsConfigurationSource corsSource(SnailSecurityProperties.Cors corsProperties) {
        if (corsProperties.getAllowedOrigins().isEmpty()) {
            return null;
        }
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(corsProperties.getAllowedOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    /** 入口点直接吐与 R 同构的最小 JSON,避免为一行响应引序列化器 */
    private void writeJson(HttpServletResponse response, int code, String message) throws java.io.IOException {
        response.setStatus(code);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + code + ",\"message\":\"" + message + "\",\"data\":null}");
    }
}
