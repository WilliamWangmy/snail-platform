package com.snail.platform.framework.workflow.engine;

/**
 * 职责:「下一节点」预测的单个候选出口——当前任务办理后可能到达的用户任务或结束事件。
 * 上游:WorkflowNextNodePredictor 的遍历结果,经 WorkflowEngineGateway 出给 function 层;
 * 下游:办理前的候选展示与指定节点跳转的目标校验。
 * 口径:nodeType 只两种——USER_TASK(人工节点,activityId 即 BPMN userTask id)与
 * END(结束事件,选中它表示流程就此办结);activityId 是跳转与台账引用的唯一坐标。
 */
public record WorkflowNextNode(
        /** BPMN 元素 id(userTask/endEvent),提交时作为 targetNodeId 回传 */
        String activityId,
        /** 节点展示名;结束事件无名时由预测层兜底为「流程结束」 */
        String nodeName,
        /** USER_TASK | END */
        String nodeType) {

    /** 节点类型常量:人工任务 */
    public static final String TYPE_USER_TASK = "USER_TASK";

    /** 节点类型常量:结束事件 */
    public static final String TYPE_END = "END";
}
