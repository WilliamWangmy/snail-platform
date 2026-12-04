package com.snail.platform.framework.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.ParallelGateway;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.UserTask;
import org.junit.jupiter.api.Test;

/**
 * 职责:下一节点预测器的离线单测——分支求值、多重满足判定、并行扇出与会聚的口径钉死,不连库不起上下文。
 * 上游:网关 predictNextNodes + completeToNode 在真引擎上验「预测+跳转」的端到端;这里只验推演本身,
 * 因为「哪条分支该被算作满足」是本模块自己解释 BPMN 的唯一一处,错了会同时污染展示与强制两侧。
 * 口径:模型用编程式 BpmnModel 手搭(出入线直接挂在节点上),不依赖 XML 解析——
 * 解析正确性归 BpmnXMLConverter/发布链路管,本测试只关心遍历与求值。
 */
class WorkflowNextNodePredictorTest {

    /** 唯一分支满足:返回该人工节点,不要求选定 */
    @Test
    void singleMatchedBranchReturnsNodeWithoutSelection() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask next = add(process, task("t2", "复审"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        EndEvent end = add(process, end("end", null));
        connect(current, gw, flow("f1", null));
        connect(gw, next, flow("fYes", "${approved}"));
        connect(gw, end, flow("fNo", "${!approved}"));

        WorkflowNextNodes result = predict(process, "t1", Map.of("approved", true));

        assertFalse(result.requireSelect());
        assertEquals(List.of("t2"), result.nodes().stream().map(WorkflowNextNode::activityId).toList());
    }

    /** 两个排他条件同时满足(平台场景的本尊):必须要求办理人选定 */
    @Test
    void overlappingConditionsRequireSelect() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask teamLead = add(process, task("lead", "组长审批"));
        UserTask director = add(process, task("boss", "总监审批"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        connect(current, gw, flow("f1", null));
        connect(gw, teamLead, flow("f2", "${approved && day>=2}"));
        connect(gw, director, flow("f3", "${approved && day>=5}"));

        WorkflowNextNodes result = predict(process, "t1", Map.of("approved", true, "day", 6));

        assertTrue(result.requireSelect());
        assertEquals(2, result.nodes().size());
        // day=4 时只有第一条满足:退回「唯一分支直接提交」
        WorkflowNextNodes narrowed = predict(process, "t1", Map.of("approved", true, "day", 4));
        assertFalse(narrowed.requireSelect());
        assertEquals(List.of("lead"),
                narrowed.nodes().stream().map(WorkflowNextNode::activityId).toList());
    }

    /** 一条都不满足且没有默认线:空候选,由办理入口翻成「无节点可以提交」 */
    @Test
    void noBranchMatchedYieldsEmptyNodes() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask next = add(process, task("t2", "复审"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        connect(current, gw, flow("f1", null));
        connect(gw, next, flow("f2", "${approved && day>=10}"));

        WorkflowNextNodes result = predict(process, "t1", Map.of("approved", false, "day", 3));

        assertTrue(result.nodes().isEmpty());
        assertFalse(result.requireSelect());
    }

    /** 没有条件满足时回退默认线;结束事件无名走兜底展示名 */
    @Test
    void defaultFlowFallbackWhenNothingMatched() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask next = add(process, task("t2", "复审"));
        EndEvent end = add(process, end("end", null));
        ExclusiveGateway gw = add(process, gateway("gw"));
        gw.setDefaultFlow("fDefault");
        connect(current, gw, flow("f1", null));
        connect(gw, next, flow("fYes", "${approved}"));
        connect(gw, end, flow("fDefault", null));

        WorkflowNextNodes result = predict(process, "t1", Map.of("approved", false));

        assertEquals(1, result.nodes().size());
        assertEquals(WorkflowNextNode.TYPE_END, result.nodes().get(0).nodeType());
        assertEquals("流程结束", result.nodes().get(0).nodeName());
    }

    /** 并行网关扇出会同时生成,是同一结果集,不要求选定 */
    @Test
    void parallelFanOutIsOneOutcomeNotAChoice() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask a = add(process, task("a", "法务"));
        UserTask b = add(process, task("b", "财务"));
        ParallelGateway pgw = new ParallelGateway();
        pgw.setId("pgw");
        add(process, pgw);
        connect(current, pgw, flow("f1", null));
        connect(pgw, a, flow("f2", null));
        connect(pgw, b, flow("f3", null));

        WorkflowNextNodes result = predict(process, "t1", Map.of("approved", true));

        assertFalse(result.requireSelect());
        assertEquals(2, result.nodes().size());
    }

    /** 两条互斥分支都会聚到同一个下一节点:选了也是同一个落点,不构成多重满足 */
    @Test
    void convergingBranchesToSameNodeAreNotAmbiguous() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask next = add(process, task("t2", "复审"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        connect(current, gw, flow("f1", null));
        connect(gw, next, flow("f2", "${approved}"));
        connect(gw, next, flow("f3", "${approved && day>=5}"));

        WorkflowNextNodes result = predict(process, "t1", Map.of("approved", true, "day", 9));

        assertFalse(result.requireSelect());
        assertEquals(List.of("t2"), result.nodes().stream().map(WorkflowNextNode::activityId).toList());
    }

    /** 越界表达式(方法调用之类)不再按不满足放过:整次预测判不准,由办理入口点名拒绝 */
    @Test
    void unsupportedConditionBlocksPrediction() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask next = add(process, task("t2", "复审"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        connect(current, gw, flow("f1", null));
        connect(gw, current, flow("fEvil", "${execution.getVariable('x')}"));
        connect(gw, next, flow("fOk", "${approved}"));

        WorkflowNextNodes result = predict(process, "t1", Map.of("approved", true));

        assertTrue(result.blocked());
        assertTrue(result.blockedReason().contains("fEvil"));
        assertTrue(result.nodes().isEmpty());
        assertFalse(result.requireSelect());
    }

    /** 条件引用的变量在实例里不存在:引擎走到那一步必然报错,预测这里点名拦下 */
    @Test
    void missingVariableBlocksPrediction() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask next = add(process, task("t2", "复审"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        connect(current, gw, flow("f1", null));
        connect(gw, next, flow("f2", "${approved && amount>1000}"));

        WorkflowNextNodes matched = predict(process, "t1", Map.of("approved", true));

        assertTrue(matched.blocked());
        assertTrue(matched.blockedReason().contains("amount"));
    }

    /**
     * 短路口径与引擎一致:左侧已经定局时右侧不再参与,所以只在「通过」分支用得着的 amount
     * 即使没传,驳回侧也照样预测得出来——否则每个驳回都会被误判成配置错误。
     */
    @Test
    void shortCircuitSkipsAbsentVariableOnTheUnusedSide() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask next = add(process, task("t2", "复审"));
        EndEvent end = add(process, end("end", "办结"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        connect(current, gw, flow("f1", null));
        connect(gw, next, flow("f2", "${approved && amount>1000}"));
        connect(gw, end, flow("f3", "${!approved}"));

        WorkflowNextNodes rejected = predict(process, "t1", Map.of("approved", false));

        assertFalse(rejected.blocked());
        assertEquals(List.of("end"), rejected.nodes().stream().map(WorkflowNextNode::activityId).toList());
    }

    /**
     * 普通任务挂两条出线(一条条件、一条无条件):引擎做的是隐式扇出——两条同时生成,
     * 不是二选一。预测必须给同一个答案,否则「提示选一个、实际两个都来」。
     */
    @Test
    void activityOutgoingFlowsFanOutTogether() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask conditional = add(process, task("b", "高级审批"));
        UserTask unconditional = add(process, task("c", "抄送确认"));
        connect(current, conditional, flow("f2", "${approved}"));
        connect(current, unconditional, flow("f3", null));

        WorkflowNextNodes approved = predict(process, "t1", Map.of("approved", true));

        assertFalse(approved.blocked());
        assertFalse(approved.requireSelect(), "同时生成的两条线不构成二选一");
        assertEquals(List.of("b", "c"), approved.nodes().stream().map(WorkflowNextNode::activityId).toList());

        WorkflowNextNodes rejected = predict(process, "t1", Map.of("approved", false));

        assertFalse(rejected.requireSelect());
        assertEquals(List.of("c"), rejected.nodes().stream().map(WorkflowNextNode::activityId).toList());
    }

    /** 单词形态操作符与字符串比较:设计器之外手写的定义也要能算 */
    @Test
    void wordOperatorsAndStringComparisonEvaluate() {
        Process process = new Process();
        process.setId("p");
        UserTask current = add(process, task("t1", "初审"));
        UserTask a = add(process, task("a", "国内线"));
        UserTask b = add(process, task("b", "国际线"));
        ExclusiveGateway gw = add(process, gateway("gw"));
        connect(current, gw, flow("f1", null));
        connect(gw, a, flow("f2", "${region eq 'cn' and day ge 2}"));
        connect(gw, b, flow("f3", "${region eq 'us'}"));

        WorkflowNextNodes result = predict(process, "t1", Map.of("region", "cn", "day", 3));

        assertEquals(List.of("a"), result.nodes().stream().map(WorkflowNextNode::activityId).toList());
    }

    private static WorkflowNextNodes predict(Process process, String from, Map<String, Object> variables) {
        BpmnModel model = new BpmnModel();
        model.addProcess(process);
        return WorkflowNextNodePredictor.predict(model, from, variables);
    }

    private static <T extends org.flowable.bpmn.model.FlowElement> T add(Process process, T element) {
        process.addFlowElement(element);
        return element;
    }

    private static UserTask task(String id, String name) {
        UserTask task = new UserTask();
        task.setId(id);
        task.setName(name);
        return task;
    }

    private static EndEvent end(String id, String name) {
        EndEvent end = new EndEvent();
        end.setId(id);
        end.setName(name);
        return end;
    }

    private static ExclusiveGateway gateway(String id) {
        ExclusiveGateway gw = new ExclusiveGateway();
        gw.setId(id);
        return gw;
    }

    private static SequenceFlow flow(String id, String condition) {
        SequenceFlow sequenceFlow = new SequenceFlow();
        sequenceFlow.setId(id);
        if (condition != null) {
            sequenceFlow.setConditionExpression(condition);
        }
        return sequenceFlow;
    }

    /** 编程式建模没有 XML 解析的连线回填步骤,出入线手工挂两端节点 */
    private static void connect(FlowNode from, FlowNode to, SequenceFlow sequenceFlow) {
        sequenceFlow.setSourceRef(from.getId());
        sequenceFlow.setTargetRef(to.getId());
        from.getOutgoingFlows().add(sequenceFlow);
        to.getIncomingFlows().add(sequenceFlow);
    }
}
