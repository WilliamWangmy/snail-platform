package com.snail.platform.function.monitor.log.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 职责:日志 tail 入参契约(主方案 §5.3,冻结)——since 为上次最大时间 epoch 毫秒,增量正序(DD-26)。
 */
@Schema(description = "应用日志 tail 参数")
public record TailQuery(

        @Schema(description = "只返回该时刻(epoch 毫秒)之后的行", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotNull(message = "缺少 since")
        Long since,

        @Schema(description = "返回条数上限,默认 200,≤500")
        @Min(value = 1, message = "limit 至少 1")
        @Max(value = 500, message = "limit 至多 500")
        Integer limit) {

    public TailQuery {
        // clamp 而不是抛异常:日志面板的读放大保护不该让前端弹红,超限就当"我要最多"截到上界。
        // 这两个字段挂在 @RequestParam 上逐个构造,类上的 @Valid 对它们不生效,构造器是唯一收口(B9-06)。
        limit = limit == null ? 200 : Math.min(Math.max(limit, 1), 500);
    }
}
