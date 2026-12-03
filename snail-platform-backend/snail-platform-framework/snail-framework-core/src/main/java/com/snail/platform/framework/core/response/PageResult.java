package com.snail.platform.framework.core.response;

import java.util.List;

/**
 * 分页结果载体,放在 R 的 data 里;页码与条数属于入参(PageQuery),本类只承载结果。
 */
public record PageResult<T>(List<T> rows, long total) {

    /**
     * 组装分页结果
     *
     * @param rows  当前页行集
     * @param total 满足条件的总行数
     * @return 分页结果
     */
    public static <T> PageResult<T> of(List<T> rows, long total) {
        return new PageResult<>(rows, total);
    }
}
