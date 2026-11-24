package com.snail.platform.framework.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.ParallelGateway;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.bpmn.model.UserTask;
import org.junit.jupiter.api.Test;

/**
 * 职责:并行支路识别的离线单测——「这个节点办完后要等在汇聚口等兄弟支线」这条判定钉成可执行契约。
 * 上游:WorkflowEngineGateway 的等待提示与整单驳回两处都用它;下游:BpmnModel 只读结构。
 * 口径:它只认发布闸门保证过的那一种形状(支路 = 若干个用户任务用无条件线串成一支直连汇聚)。
 * 因此遇到条件线、网关或成环一律回 null——不是"结构非法",而是"这不是我们承诺过的并行",
 * 那种定义本该在发布时就被拦下,运行时不该再有一套判断标准。
 */
class WorkflowParallelJoinTest {

    /** 标准形状:扇出 → 两条单任务支线 → 汇聚 → 孙七 */
    @Test
    void straightBranchAheadOfJoinIsDetected() {
        Process process = new Process();
        process.setId("p");
        UserTask a = add(process, task("A", "李四"));
        UserTask wang = add(process, task("B", "王五"));
        UserTask zhao = add(process, task("C", "赵六"));
        ParallelGateway split = add(process, pgw("split"));
        ParallelGateway join = add(process, pgw("join"));
        UserTask sun = add(process, task("D", "孙七"));
        EndEvent end = add(process, end("end"));
        connect(startOf(process), split, flow("f1"));
        connect(split, wang, flow("f2"));
        connect(split, zhao, flow("f3"));
        connect(wang, join, flow("f4"));
        connect(zhao, join, flow("f5"));
        connect(join, sun, flow("f6"));
        connect(sun, end, flow("f7"));
        connect(a, split, flow("f0"));

        assertEquals("join", WorkflowParallelJoin.joinAhead(model(process), "B"));
        assertEquals("join", WorkflowParallelJoin.joinAhead(model(process), "C"));
        assertTrue(WorkflowParallelJoin.inParallelBranch(model(process), "B"));
        // 汇聚之后的节点回到普通链路口径:它自己就是那个"等同组全部到齐之后"才出现的下一节点
        assertNull(WorkflowParallelJoin.joinAhead(model(process), "D"));
    }

    /** 支线串多个人也算直连:途中每个节点只有一条无条件出线 */
    @Test
    void multiStepBranchStillReachesJoin() {
        Process process = new Process();
        process.setId("p");
        ParallelGateway split = add(process, pgw("split"));
        ParallelGateway join = add(process, pgw("join"));
        UserTask first = add(process, task("B1", "初审"));
        UserTask second = add(process, task("B2", "复审"));
        connect(split, first, flow("f1"));
        connect(first, second, flow("f2"));
        connect(second, join, flow("f3"));
        connect(join, add(process, task("D", "终审")), flow("f4"));
        connect(add(process, task("C", "另一支")), join, flow("f5"));

        assertEquals("join", WorkflowParallelJoin.joinAhead(model(process), "B1"));
        assertEquals("join", WorkflowParallelJoin.joinAhead(model(process), "B2"));
    }

    /** 支线上挂了条件线:不是闸门承诺的并行形状,不认(那种定义发布就被拒了) */
    @Test
    void conditionalFlowOnTheBranchIsNotRecognisedShape() {
        Process process = new Process();
        process.setId("p");
        ParallelGateway split = add(process, pgw("split"));
        ParallelGateway join = add(process, pgw("join"));
        UserTask task = add(process, task("B", "王五"));
        connect(split, task, flow("f1"));
        connect(task, join, flow("f2", "${approved}"));
        connect(join, add(process, task("D", "孙七")), flow("f3"));
        connect(add(process, task("C", "赵六")), join, flow("f4"));

        assertNull(WorkflowParallelJoin.joinAhead(model(process), "B"));
        assertFalse(WorkflowParallelJoin.inParallelBranch(model(process), "B"));
    }

    /** 支线里出现排他网关同样不认:分支判断只允许画在扇出之前或汇聚之后 */
    @Test
    void exclusiveGatewayInsideBranchIsNotRecognisedShape() {
        Process process = new Process();
        process.setId("p");
        ParallelGateway split = add(process, pgw("split"));
        ParallelGateway join = add(process, pgw("join"));
        UserTask task = add(process, task("B", "王五"));
        ExclusiveGateway gw = add(process, new ExclusiveGateway());
        gw.setId("gw");
        gw.setName("判断");
        connect(split, task, flow("f1"));
        connect(task, gw, flow("f2"));
        connect(gw, join, flow("f3", "${approved}"));
        connect(gw, add(process, end("end")), flow("f4"));
        connect(join, add(process, task("D", "孙七")), flow("f5"));
        connect(add(process, task("C", "赵六")), join, flow("f6"));

        assertNull(WorkflowParallelJoin.joinAhead(model(process), "B"));
    }

    /** 一进一出的并行网关只是过路点,不产生并发 token,不该被当成汇聚 */
    @Test
    void passThroughParallelGatewayIsNotAJoin() {
        Process process = new Process();
        process.setId("p");
        ParallelGateway pass = add(process, pgw("pass"));
        UserTask task = add(process, task("B", "王五"));
        connect(add(process, task("A", "甲")), pass, flow("f0"));
        connect(pass, task, flow("f1"));
        connect(task, add(process, end("end")), flow("f2"));

        assertNull(WorkflowParallelJoin.joinAhead(model(process), "B"));
        assertNull(WorkflowParallelJoin.joinAhead(model(process), "A"));
    }

    /** 支路绕回自己:必须停下来而不是无限走图 */
    @Test
    void cycleOnBranchStopsWithoutHanging() {
        Process process = new Process();
        process.setId("p");
        ParallelGateway split = add(process, pgw("split"));
        UserTask first = add(process, task("B1", "初审"));
        UserTask second = add(process, task("B2", "复审"));
        connect(split, first, flow("f1"));
        connect(first, second, flow("f2"));
        connect(second, first, flow("f3"));
        connect(add(process, task("C", "另一支")), add(process, end("end")), flow("f4"));

        assertNull(WorkflowParallelJoin.joinAhead(model(process), "B1"));
    }

    /** 空模型与不存在的节点:静默返回 null,调用方不该为边界写两套分支 */
    @Test
    void toleratesMissingModelOrElement() {
        Process process = new Process();
        process.setId("p");
        add(process, task("A", "甲"));
        assertNull(WorkflowParallelJoin.joinAhead(null, "A"));
        assertNull(WorkflowParallelJoin.joinAhead(model(process), "notThere"));
    }

    /* ------------------------------ 建模小工具 ------------------------------ */

    private static BpmnModel model(Process process) {
        BpmnModel model = new BpmnModel();
        model.addProcess(process);
        return model;
    }

    private static StartEvent startOf(Process process) {
        StartEvent start = new StartEvent();
        start.setId("start");
        return add(process, start);
    }

    private static <T extends FlowElement> T add(Process process, T element) {
        process.addFlowElement(element);
        return element;
    }

    private static UserTask task(String id, String name) {
        UserTask task = new UserTask();
        task.setId(id);
        task.setName(name);
        return task;
    }

    private static EndEvent end(String id) {
        EndEvent end = new EndEvent();
        end.setId(id);
        return end;
    }

    private static ParallelGateway pgw(String id) {
        ParallelGateway gateway = new ParallelGateway();
        gateway.setId(id);
        return gateway;
    }

    private static SequenceFlow flow(String id) {
        return flow(id, null);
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
