package com.snail.platform.framework.core.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Cache 总闸:开启 @Cacheable/@CacheEvict。
 * 缓存实现、名单与 TTL 由 start 模块单点声明,本类只开闸,不建 CacheManager、不配缓存条目。
 */
@Configuration
@EnableCaching
public class SnailCacheConfig {
}
