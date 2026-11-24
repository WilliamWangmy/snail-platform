package com.snail.platform.framework.workflow.engine;

import java.util.List;

/**
 * 职责:一次「下一节点」预测的完整结论——候选节点清单 + 是否必须由办理人指定去向 + 无法推演的原因。
 * 上游:WorkflowEngineGateway.predictNextNodes;下游:function 层的 next-nodes 端点与办理强制口径。
 * 口径:requireSelect 为真代表「多个互斥分支同时满足」,此时提交必须携带 targetNodeId 且必须落在
 * nodes 内;为假时(唯一分支,或并行网关的整体扇出)引擎自己就能走出确定结果,直接提交即可。
 * blockedReason 非空代表推演中途有条出线算不出来(变量缺失、越界语法、类型不匹配):此时引擎真走到
 * 那一步同样会报错,所以不能按「不满足」蒙混过去——清单为空但不是「没有分支」,而是「判不准」,
 * 必须由办理入口点名拒绝,免得把「配置问题」显示成「流程走不动」。
 * parallelBranch 与 waitingReason 是并行会审的两个口径:前者是结构事实(这个节点走在没收口的支路上,
 * 驳回在这里没有"退回某节点"可画,只能整单驳回),后者是运行时事实(兄弟支线还没办完,所以本节点
 * 办完后流程停在汇聚口,清单里的下一节点要等同组全部到齐才生成)。两者分开是因为前者决定动作语义、
 * 后者只影响提示,混成一个字段就会既拦不住错画,也说不准"到底什么时候轮到下一个人"。
 */
public record WorkflowNextNodes(
        /** 候选出口节点(去重后);空列表代表没有任何分支满足——定义或变量出了问题 */
        List<WorkflowNextNode> nodes,
        /** 是否要求办理人显式选定目标节点 */
        boolean requireSelect,
        /** 无法推演的原因(点名到具体表达式);为空代表推演成功 */
        String blockedReason,
        /** 本节点是否处在并行支路里(到下一个汇聚网关之间不再有分叉) */
        boolean parallelBranch,
        /** 需要等待其他并行支线的说明;为空代表没有兄弟支线在途 */
        String waitingReason) {

    public WorkflowNextNodes {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
    }

    /** 正常推演结论 */
    public static WorkflowNextNodes of(List<WorkflowNextNode> nodes, boolean requireSelect) {
        return new WorkflowNextNodes(nodes, requireSelect, null, false, null);
    }

    /** 推演不下去:原因即给用户看的文案,不再给候选节点 */
    public static WorkflowNextNodes blocked(String reason) {
        return new WorkflowNextNodes(List.of(), false, reason, false, null);
    }

    /** 补上并行口径:结构上是不是支路,以及兄弟支线是否还欠着一次办理 */
    public WorkflowNextNodes onParallelBranch(String waiting) {
        return new WorkflowNextNodes(nodes, requireSelect, blockedReason, true, waiting);
    }

    /** 是否被「算不出来」挡住 */
    public boolean blocked() {
        return blockedReason != null && !blockedReason.isBlank();
    }

    /** 是否要提示「等其它支线办完才进下一节点」 */
    public boolean waiting() {
        return waitingReason != null && !waitingReason.isBlank();
    }
}
