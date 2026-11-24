package com.snail.platform.framework.workflow.engine;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.ParallelGateway;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.UserTask;

/**
 * 职责:识别「这个节点是否走在一条还没收口的并行支路里」——平台里唯一一处解释扇出/汇聚结构的地方。
 * 上游:WorkflowEngineGateway(等待提示与整单驳回两处判定);下游:只读 BpmnModel 结构,不碰引擎运行时。
 * 口径:
 * 1) 汇聚 = 入线数 ≥2 的并行网关,扇出 = 出线数 ≥2 的并行网关;两者合一的网关被发布闸门拒绝,
 *    所以这里不必处理嵌套并行。
 * 2) 支路「直连」是闸门保证的硬约束:并行扇出引出的每条支路,沿途每个节点只有一条出线且不带条件,
 *    一路走到汇聚网关为止。因此本类的行走结果是确定的——不需要求值任何表达式,也不预测落点。
 * 3) 判定只看图,不看运行时 token。兄弟支线是否真的还没办完,由调用方拿在途待办自己比对
 *    (同一个汇聚网关 id 即同组),本类不查引擎表,免得结构识别与运行时状态混在一处。
 */
public final class WorkflowParallelJoin {

    private WorkflowParallelJoin() {
    }

    /**
     * 从 activityId 出发沿「唯一且无条件」的出线一直往前走,能否走进一个汇聚网关。
     * 返回该汇聚网关 id 代表:这个节点办完后引擎只是把 token 停到汇聚口等兄弟支线,
     * 真正的下一节点要等同组支线全部到齐才会生成;返回 null 代表不在并行支路里。
     */
    public static String joinAhead(BpmnModel model, String activityId) {
        if (model == null || model.getMainProcess() == null || activityId == null) {
            return null;
        }
        Process process = model.getMainProcess();
        FlowElement current = process.getFlowElement(activityId);
        Set<String> visited = new HashSet<>();
        while (current instanceof FlowNode node && visited.add(node.getId())) {
            List<SequenceFlow> outgoing = node.getOutgoingFlows();
            if (outgoing.size() != 1) {
                return null;
            }
            SequenceFlow flow = outgoing.get(0);
            if (flow.getConditionExpression() != null && !flow.getConditionExpression().isBlank()) {
                return null;
            }
            FlowElement target = process.getFlowElement(flow.getTargetRef());
            if (target instanceof ParallelGateway gateway && gateway.getIncomingFlows().size() >= 2) {
                return gateway.getId();
            }
            // 网关、结束事件、连线悬空:都不属于「支路直连汇聚」的形状,交给闸门去报错
            if (!(target instanceof UserTask)) {
                return null;
            }
            current = target;
        }
        return null;
    }

    /** 这个节点处在并行支路里吗?整单驳回口径的唯一前置判定 */
    public static boolean inParallelBranch(BpmnModel model, String activityId) {
        return joinAhead(model, activityId) != null;
    }
}
