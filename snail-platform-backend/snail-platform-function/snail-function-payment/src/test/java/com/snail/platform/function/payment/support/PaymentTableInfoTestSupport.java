package com.snail.platform.function.payment.support;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;

/**
 * 职责:支付模块单测辅助——无 Spring 上下文时为实体初始化 MyBatis-Plus 表元数据缓存,
 * 使 Lambda 条件构造器可在纯 Mockito 单测中正常解析列名。
 */
public final class PaymentTableInfoTestSupport {

    /** 工具类禁止实例化。 */
    private PaymentTableInfoTestSupport() {
    }

    /**
     * 初始化指定实体的 MyBatis-Plus 表信息(已存在则跳过)。
     *
     * @param entityTypes 需要初始化表元数据的实体类型
     */
    public static void init(Class<?>... entityTypes) {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        for (Class<?> entityType : entityTypes) {
            if (TableInfoHelper.getTableInfo(entityType) == null) {
                TableInfoHelper.initTableInfo(assistant, entityType);
            }
        }
    }
}
