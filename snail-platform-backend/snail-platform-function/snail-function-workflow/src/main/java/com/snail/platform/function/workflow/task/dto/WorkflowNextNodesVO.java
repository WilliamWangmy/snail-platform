package com.snail.platform.function.workflow.task.dto;

import java.util.List;

/**
 * 职责:下一节点预测的出参——候选出口节点清单 + 是否需要办理人显式选定 + 判不准的原因。
 * 上游:WorkflowTaskService.nextNodes;下游:待办页办理前的去向选择面板。
 * 口径:nodes 为空代表没有任何分支满足条件(定义或变量出了问题),应提示联系管理员而非提交;
 * requireSelect=true 时提交必须带 targetNodeId 且须落在 nodes 内,false 时可省略由引擎自行推进;
 * blockedReason 非空代表有条出线算不出来(变量缺失/越界语法),文案已点名到连线,直接回显即可——
 * 这与「没有分支」是两回事,混成一个提示会把配置问题说成流程走不动。
 * parallelBranch 代表本节点走在并行支路上:此时驳回的语义是整单不通过(支路上画不出退回目标),
 * 界面要把「驳回」按钮的说明改写成「整单驳回」;waitingReason 非空代表还有兄弟支线没办完,
 * nodes 里的下一节点要等同组全部到齐才生成,提示得说「等待」而不是「立刻流转到」。
 */
public record WorkflowNextNodesVO(
        /** 候选出口节点(去重后);空列表 = 无节点可提交 */
        List<Node> nodes,
        /** 是否要求办理人显式选定目标节点(多个互斥分支同时满足才为真) */
        boolean requireSelect,
        /** 无法判定去向的原因;为空代表判定成功 */
        String blockedReason,
        /** 本节点是否在并行支路上(驳回即整单驳回) */
        boolean parallelBranch,
        /** 需要等待其他并行支线的说明;为空代表没有兄弟支线在途 */
        String waitingReason) {

    /** 单个候选出口 */
    public record Node(
            /** BPMN 元素 id,提交时作为 targetNodeId 回传 */
            String activityId,
            /** 节点展示名;结束事件无名时兜底「流程结束」 */
            String nodeName,
            /** USER_TASK | END */
            String nodeType) {
    }
}
