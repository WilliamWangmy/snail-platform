package com.snail.platform.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import org.springframework.cache.CacheManager;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 职责:缓存分规格——把原来 spring.cache 单一 spec 拆成按缓存名定制的容量与过期口径。
 * 依据:userSession 只作读放大保护,一律写后过期(访问续期会让吊销失效,见下方注释);
 * userPerms 随角色/菜单变更被 CacheEvictor 全量失效,容量对齐用户量级;
 * dictItem/menuTree/tenantConfig/orgSubtree 是配置类小缓存,条目数远小于用户量,小容量即可。
 * 口径:缓存名单点声明——新增缓存名必须来这里登记规格,业务侧不各自建缓存。
 * 上游:CacheEvictor、各 @Cacheable;下游:Caffeine。
 */
@Configuration
public class CacheSpecConfig {

    @Bean
    public CacheManager cacheManager() {
        CaffeineCacheManager manager = new CaffeineCacheManager();
        // 会话态只当读放大保护用,不再当会话生命周期用(B1-02):expireAfterAccess 会让被吊销的旧令牌每请求自己续命,
        // 而 SnailAuthFilter 比对的 tokenVersion 又取自这份陈旧快照——改密/踢人后旧令牌仍可长期有效。
        // 换成写后 5 分钟:吊销最长 5 分钟生效,代价是每会话每 5 分钟一次 sys_user 主键查
        // (2 万在线 ≈ 24 万次/时,Hikari 默认 10 连接需复核水位,容量项记在运维手册)。
        manager.registerCustomCache("userSession", Caffeine.newBuilder()
                .maximumSize(20_000)
                .expireAfterWrite(Duration.ofMinutes(5))
                .build());
        // 登录人权限快照:写后 10 分钟兜底过期,主动失效交 CacheEvictor
        manager.registerCustomCache("userPerms", Caffeine.newBuilder()
                .maximumSize(5_000)
                .expireAfterWrite(Duration.ofMinutes(10))
                .build());
        // 配置类小缓存:条目数量级小,统一 500/10m
        for (String name : new String[] {"dictItem", "menuTree", "tenantConfig", "orgSubtree"}) {
            manager.registerCustomCache(name, Caffeine.newBuilder()
                    .maximumSize(500)
                    .expireAfterWrite(Duration.ofMinutes(10))
                    .build());
        }
        return manager;
    }
}
