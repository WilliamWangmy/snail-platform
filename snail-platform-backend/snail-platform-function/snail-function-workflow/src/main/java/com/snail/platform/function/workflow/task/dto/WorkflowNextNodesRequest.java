package com.snail.platform.function.workflow.task.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 职责:下一节点预测的入参——本次动作是「通过」还是「驳回」。
 * 上游:待办页办理前调用 /next-nodes 的只读预测;下游:WorkflowTaskService.nextNodes。
 * 口径:预测需要知道本动作会写入的 approved 结果,才能按「现有变量+动作结果」求值分支条件。
 * 只读不落库——它不是办理,只是问一句"按这个结果提交会走到哪"。
 */
public record WorkflowNextNodesRequest(
        /** 本次动作结果:true=通过、false=驳回 */
        @NotNull(message = "请指明按通过还是驳回预测下一节点")
        Boolean approved) {
}
