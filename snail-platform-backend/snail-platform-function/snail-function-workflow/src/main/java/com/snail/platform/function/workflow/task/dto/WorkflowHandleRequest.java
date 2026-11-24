package com.snail.platform.function.workflow.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 职责:办理动作的入参——一句审批意见,外加多分支同时满足时选定(或预校验)的目标节点。
 * 上游:待办页的通过/驳回/签收弹窗;下游:WorkflowTaskService 落台账并推进引擎。
 * 口径:意见必填。"点了通过却没有任何痕迹"的审批在合规上等于没审,所以这里不允许空白意见;
 * 通过还是驳回由端点本身区分(URL 即语义),不在参数里再传一个布尔。
 * targetNodeId 只在预测结果 requireSelect=true 时被强制要求,且必须是预测返回的候选节点之一;
 * 单分支时可不传,由预测口径决定它无意义。引擎不靠它赌网关声明顺序,而是走 changeActivityState
 * 直达该节点——因此平台必须自己收口"它此刻确实是合法落点",不能拿一个任意字符串塞给引擎。
 */
public record WorkflowHandleRequest(
        /** 审批意见 */
        @NotBlank(message = "请填写审批意见")
        @Size(max = 500, message = "审批意见不能超过 500 字")
        String comment,
        /** 多分支同时满足时指定的下一节点;单分支或不指定为 null */
        @Size(max = 128, message = "下一节点标识不能超过 128 字")
        String targetNodeId) {

    /** 兼容单参构造:不指定下一节点的办理(签收/转办及单分支通过驳回仍走此路) */
    public WorkflowHandleRequest(String comment) {
        this(comment, null);
    }
}
