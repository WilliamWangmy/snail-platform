package com.snail.platform.framework.core.query;

/**
 * 分页查询入参契约:各域 XxxQuery implements 本接口;
 * framework-db 的 PageAssembler 按本接口装配 MyBatis-Plus 分页对象。
 */
public interface PageQuery {

    /**
     * @return 页码,从 1 起
     */
    Integer pageNum();

    /**
     * @return 每页条数,上限校验 200
     */
    Integer pageSize();
}
