package com.snail.platform.framework.workflow.bpmn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.snail.platform.framework.core.exception.BizException;
import org.junit.jupiter.api.Test;

/**
 * 职责:BPMN 安全闸门的离线单测——把元素/属性/表达式三张白名单的正反例钉死,不连库不起上下文。
 * 上游:WorkflowGatewayFlowTest 只跑通"合法定义能部署"这条主路,拒绝矩阵在这里穷举;
 * 下游:BpmnSecurityValidator。
 * 口径:每条负例断言到文案关键词,是为了让"被拒的原因"成为契约的一部分——
 * 设计器将来给用户看的就是这句话,含糊的"校验失败"没人能自助排障。
 * 负例一律写在"骨架合法"的流程里:结构闸门先于元素闸门,否则测到的都是"缺用户任务"。
 */
class BpmnSecurityValidatorTest {

    /** 被测校验器:无状态,直接 new,不起 Spring */
    private final BpmnSecurityValidator validator = new BpmnSecurityValidator();

    /** 最小合法流程:返回流程标识供发布方核对 */
    @Test
    void acceptsMinimalApprovalFlow() {
        assertEquals("leaveApply", validator.validate(wrap("leaveApply", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="审批" flowable:candidateGroups="1001"/>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /** 网关与条件表达式是审批分叉的必备件,不能因为"没见过"就拒 */
    @Test
    void acceptsGatewaysAndScalarConditions() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="gw"/>
                <exclusiveGateway id="gw"/>
                <sequenceFlow id="f2" sourceRef="gw" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${amount > 1000}]]></conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="f3" sourceRef="gw" targetRef="endSmall"/>
                <userTask id="approve" name="审批" flowable:assignee="${initiator}"/>
                <sequenceFlow id="f4" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>
                <endEvent id="endSmall"/>""")));
    }

    /**
     * 排他网关的多条出线打进同一个节点:排他网关只走一条,永远只有一个 token 落进去。
     * 这是"小额/大额同一审批人"的标准画法,多条入线本身不是并发,不能拦。
     */
    @Test
    void acceptsExclusiveMergeOntoOneTask() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="gw"/>
                <exclusiveGateway id="gw"/>
                <sequenceFlow id="f2" sourceRef="gw" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${amount > 1000}]]></conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="f3" sourceRef="gw" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${amount <= 1000}]]></conditionExpression>
                </sequenceFlow>
                <userTask id="approve" name="审批" flowable:assignee="${initiator}"/>
                <sequenceFlow id="f4" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /**
     * 审批节点自己拉两条线 = 隐式扇出:引擎同时生成两张待办且互不等待,而等待提示与整单驳回
     * 都只认并行网关,这条路上一个都不触发。设计器里两条线一拉就能画出来,必须发布时拦下。
     */
    @Test
    void rejectsImplicitForkFromUserTask() {
        assertBodyRejected("""
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="a"/>
                <userTask id="a" name="李四审批"/>
                <userTask id="b" name="王五审批"/>
                <userTask id="c" name="赵六审批"/>
                <sequenceFlow id="f2" sourceRef="a" targetRef="b"/>
                <sequenceFlow id="f3" sourceRef="a" targetRef="c"/>
                <sequenceFlow id="f4" sourceRef="b" targetRef="end"/>
                <sequenceFlow id="f5" sourceRef="c" targetRef="end2"/>
                <endEvent id="end"/>
                <endEvent id="end2"/>""", "隐式并行");
    }

    /** 开始事件分叉同理:第一道就同时发两张单,后面没人等齐 */
    @Test
    void rejectsImplicitForkFromStartEvent() {
        assertBodyRejected("""
                <startEvent id="start"/>
                <userTask id="a" name="甲"/>
                <userTask id="b" name="乙"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="a"/>
                <sequenceFlow id="f2" sourceRef="start" targetRef="b"/>
                <sequenceFlow id="f3" sourceRef="a" targetRef="end"/>
                <sequenceFlow id="f4" sourceRef="b" targetRef="end"/>
                <endEvent id="end"/>""", "隐式并行");
    }

    /**
     * 排他网关只有一条出线却带条件:引擎只在两条以上出线里挑,这条条件永远不会被判定,
     * 而部署时引擎抛的是 flowable-exclusive-gateway-condition-not-allowed-on-single-seq-flow
     * 一屏英文。发布闸门先拦下并给中文出路(去掉条件 / 补另一个去向)。
     */
    @Test
    void rejectsConditionOnSingleExclusiveOutgoing() {
        assertBodyRejected("""
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="gw"/>
                <exclusiveGateway id="gw" name="金额判断"/>
                <sequenceFlow id="f2" sourceRef="gw" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${amount > 1000}]]></conditionExpression>
                </sequenceFlow>
                <userTask id="approve" name="审批" flowable:assignee="1"/>
                <sequenceFlow id="f3" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>""", "只有一条出线却带了条件");
    }

    /** 同一形状去掉条件即正常:单出线无条件直连是常规画法,不能连带误伤 */
    @Test
    void acceptsUnconditionalSingleExclusiveOutgoing() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="gw"/>
                <exclusiveGateway id="gw" name="金额判断"/>
                <sequenceFlow id="f2" sourceRef="gw" targetRef="approve"/>
                <userTask id="approve" name="审批" flowable:assignee="1"/>
                <sequenceFlow id="f3" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /**
     * 驳回线绕回上游审批节点:该节点因此有两条入线(正向 + 驳回),但全程只有一个 token 在走,
     * 不存在"被执行两次"。这是「回退到指定节点」的标准画法,闸门不能误伤。
     */
    @Test
    void acceptsRejectBackEdgeToEarlierTask() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="first"/>
                <userTask id="first" name="一级审批" flowable:assignee="${initiator}"/>
                <sequenceFlow id="f2" sourceRef="first" targetRef="gw"/>
                <exclusiveGateway id="gw"/>
                <sequenceFlow id="f3" sourceRef="gw" targetRef="second">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${approved}]]></conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="f4" sourceRef="gw" targetRef="first">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${!approved}]]></conditionExpression>
                </sequenceFlow>
                <userTask id="second" name="二级审批" flowable:candidateGroups="1001"/>
                <sequenceFlow id="f5" sourceRef="second" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /**
     * 两条分支打进同一个结束事件(小额直接结束、大额审批后结束):排他网关只走一条,只有一个 token,
     * 也必须放行——一个结束事件被多条线汇入是设计器里的常态。
     */
    @Test
    void acceptsBranchesSharingOneEndEvent() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="gw"/>
                <exclusiveGateway id="gw"/>
                <sequenceFlow id="f2" sourceRef="gw" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${amount > 1000}]]></conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="f3" sourceRef="gw" targetRef="end"/>
                <userTask id="approve" name="审批" flowable:candidateGroups="1001"/>
                <sequenceFlow id="f4" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /**
     * 三条并行支线里有两条在半路汇进同一个审批框:汇聚网关只等得到两个 token,而该节点会被执行两次、
     * 生成两张相同待办。并行区间的汇合只允许发生在汇聚网关上。
     */
    @Test
    void rejectsParallelBranchesSharingOneTask() {
        assertBodyRejected("""
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="split"/>
                <parallelGateway id="split"/>
                <sequenceFlow id="f2" sourceRef="split" targetRef="a"/>
                <sequenceFlow id="f3" sourceRef="split" targetRef="b"/>
                <sequenceFlow id="f4" sourceRef="split" targetRef="c"/>
                <userTask id="a" name="甲"/>
                <userTask id="b" name="乙"/>
                <userTask id="c" name="丙"/>
                <userTask id="d" name="丁"/>
                <sequenceFlow id="f5" sourceRef="a" targetRef="d"/>
                <sequenceFlow id="f6" sourceRef="b" targetRef="d"/>
                <sequenceFlow id="f7" sourceRef="c" targetRef="join"/>
                <sequenceFlow id="f8" sourceRef="d" targetRef="join"/>
                <parallelGateway id="join"/>
                <sequenceFlow id="f9" sourceRef="join" targetRef="end"/>
                <endEvent id="end"/>""", "共用节点");
    }

    /**
     * 并行扇出+汇聚成对、每条支路用无条件线直连汇聚:这是平台交出的"全部审批人都办完才进下一步"
     * 的唯一形状,必须放行。
     */
    @Test
    void acceptsPairedParallelGatewayWithStraightBranches() {
        assertEquals("p", validator.validate(wrap("p", PARALLEL_OK)));
    }

    /**
     * 支路里画条件线(最常见的写法是给每个并行审批人接一条"驳回→结束")会造僵尸单:
     * 驳回的那支走掉了,另一支的 token 永远停在汇聚口等一个不会来的同伴——
     * 实测结果是实例在途、无任何待办、谁也办不动。发布时就拦下。
     */
    @Test
    void rejectsConditionFlowInsideParallelBranch() {
        assertBodyRejected(PARALLEL_OK
                .replace("<sequenceFlow id=\"f4\" sourceRef=\"a\" targetRef=\"join\"/>",
                        """
                        <sequenceFlow id="f4" sourceRef="a" targetRef="join">
                          <conditionExpression xsi:type="tFormalExpression"><![CDATA[${approved}]]></conditionExpression>
                        </sequenceFlow>"""), "不允许带条件");
    }

    /** 支路分叉(一条支线接两个去向)同样破口:选其中一个交不成,汇聚会等不到另一条 */
    @Test
    void rejectsForkInsideParallelBranch() {
        assertBodyRejected(PARALLEL_OK
                .replace("<sequenceFlow id=\"f5\" sourceRef=\"b\" targetRef=\"join\"/>",
                        "<sequenceFlow id=\"f5\" sourceRef=\"b\" targetRef=\"join\"/>\n"
                                + "<sequenceFlow id=\"f8\" sourceRef=\"b\" targetRef=\"late\"/>\n"
                                + "<userTask id=\"late\" name=\"后补\"/>\n"
                                + "<sequenceFlow id=\"f9\" sourceRef=\"late\" targetRef=\"join\"/>"),
                "有且只有一条出线");
    }

    /** 支线直达结束事件、没有汇聚收口:汇聚永远等不到它 */
    @Test
    void rejectsParallelBranchThatNeverReachesJoin() {
        assertBodyRejected("""
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="split"/>
                <parallelGateway id="split"/>
                <sequenceFlow id="f2" sourceRef="split" targetRef="a"/>
                <sequenceFlow id="f3" sourceRef="split" targetRef="b"/>
                <sequenceFlow id="f4" sourceRef="split" targetRef="c"/>
                <userTask id="a" name="甲"/>
                <userTask id="b" name="乙"/>
                <userTask id="c" name="丙"/>
                <sequenceFlow id="f5" sourceRef="a" targetRef="join"/>
                <sequenceFlow id="f6" sourceRef="c" targetRef="join"/>
                <sequenceFlow id="f7" sourceRef="b" targetRef="end"/>
                <parallelGateway id="join"/>
                <sequenceFlow id="f8" sourceRef="join" targetRef="d"/>
                <userTask id="d" name="丁"/>
                <sequenceFlow id="f9" sourceRef="d" targetRef="end2"/>
                <endEvent id="end"/>
                <endEvent id="end2"/>""", "没有汇聚网关收口");
    }

    /** 汇聚网关没有对应的扇出:并发 token 从哪来都说不清,运行期只会干等 */
    @Test
    void rejectsJoinWithoutSplit() {
        assertBodyRejected("""
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="a"/>
                <userTask id="a" name="甲"/>
                <userTask id="b" name="乙"/>
                <sequenceFlow id="f2" sourceRef="a" targetRef="join"/>
                <sequenceFlow id="f3" sourceRef="b" targetRef="join"/>
                <parallelGateway id="join"/>
                <sequenceFlow id="f4" sourceRef="join" targetRef="end"/>
                <endEvent id="end"/>""", "没有对应的并行扇出");
    }

    /** 同一个网关既扇出又汇聚 = 嵌套并行,v1 不交(支路边界一旦不唯一,整单驳回就没法定义) */
    @Test
    void rejectsNestedParallelOnOneGateway() {
        assertBodyRejected("""
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="split"/>
                <parallelGateway id="split"/>
                <sequenceFlow id="f2" sourceRef="split" targetRef="a"/>
                <sequenceFlow id="f3" sourceRef="split" targetRef="b"/>
                <userTask id="a" name="甲"/>
                <userTask id="b" name="乙"/>
                <sequenceFlow id="f4" sourceRef="a" targetRef="nest"/>
                <sequenceFlow id="f5" sourceRef="b" targetRef="nest"/>
                <parallelGateway id="nest"/>
                <sequenceFlow id="f6" sourceRef="nest" targetRef="c"/>
                <sequenceFlow id="f7" sourceRef="nest" targetRef="d"/>
                <userTask id="c" name="丙"/>
                <userTask id="d" name="丁"/>
                <sequenceFlow id="f8" sourceRef="c" targetRef="end"/>
                <sequenceFlow id="f9" sourceRef="d" targetRef="end"/>
                <endEvent id="end"/>""", "不支持嵌套并行");
    }

    /** 设计器用户任务面板全集:审批人绑定 + 抢签 + 业务标注(通知/抄送/办理按钮)都可落库进引擎 */
    @Test
    void acceptsDesignerUserTaskAttributes() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="审批"
                          flowable:assignee="1"
                          flowable:candidateGroups="1001"
                          flowable:candidateUsers="1,2"
                          flowable:actionButtons="approve,reject,transfer"
                          flowable:notifyType="inbox,email"
                          flowable:ccUsers="3,4"
                          flowable:ccGroups="1002"/>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /** 会签(多实例)是面板多人审批的产出物:多实例元素/属性/通过条件必须放行,表达式仍过标量白名单 */
    @Test
    void acceptsMultiInstanceCountersign() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="会签" flowable:assignee="${assignee}">
                  <multiInstanceLoopCharacteristics isSequential="true"
                                                    flowable:collection="assigneeList"
                                                    flowable:elementVariable="assignee">
                    <completionCondition xsi:type="tFormalExpression"><![CDATA[${nrOfCompletedInstances >= 1}]]></completionCondition>
                  </multiInstanceLoopCharacteristics>
                </userTask>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /** completionCondition 与 conditionExpression 同为 UEL 裸求值入口,同样必须 ${...} 包裹 */
    @Test
    void rejectsBareUelCompletionCondition() {
        assertRejected("""
                <userTask id="approve" name="会签" flowable:assignee="${assignee}">
                  <multiInstanceLoopCharacteristics isSequential="true"
                                                    flowable:collection="assigneeList"
                                                    flowable:elementVariable="assignee">
                    <completionCondition xsi:type="tFormalExpression">java.lang.Runtime.getRuntime()</completionCondition>
                  </multiInstanceLoopCharacteristics>
                </userTask>""", "条件表达式必须整体形如");
        assertRejected("""
                <userTask id="approve" name="会签" flowable:assignee="${assignee}">
                  <multiInstanceLoopCharacteristics isSequential="true"
                                                    flowable:collection="assigneeList"
                                                    flowable:elementVariable="assignee">
                    <completionCondition xsi:type="tFormalExpression">${execution.getVariable('x')}</completionCondition>
                  </multiInstanceLoopCharacteristics>
                </userTask>""", "表达式");
    }

    /** 设计器一定会带图形信息,展示命名空间整体放行,否则画完就能布 */
    @Test
    void acceptsDiagramInterchange() {
        assertEquals("p", validator.validate("""
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                             xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                             xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                             targetNamespace="http://snail.platform/test">
                  <process id="p" isExecutable="true">
                    <startEvent id="start"/>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                    <userTask id="approve" name="审批"/>
                    <sequenceFlow id="f2" sourceRef="approve" targetRef="end"/>
                    <endEvent id="end"/>
                  </process>
                  <bpmndi:BPMNDiagram id="d">
                    <bpmndi:BPMNPlane id="plane" bpmnElement="p">
                      <dc:Bounds x="10" y="20" width="30" height="40"/>
                    </bpmndi:BPMNPlane>
                  </bpmndi:BPMNDiagram>
                </definitions>"""));
    }

    /** 能触达服务器执行权或跨流程跳转的构造一律拒绝:这是"发布权限等同代码部署权限"的根据 */
    @Test
    void rejectsExecutableExtensions() {
        assertRejected("<scriptTask id=\"s\" scriptFormat=\"groovy\"><script>println 1</script></scriptTask>",
                "scriptTask");
        assertRejected("<serviceTask id=\"s\" flowable:class=\"com.snail.Evil\"/>", "serviceTask");
        assertRejected("<callActivity id=\"c\" calledElement=\"other\"/>", "callActivity");
        assertRejected("<sendTask id=\"s\"/>", "sendTask");
        assertRejected("<intermediateCatchEvent id=\"t\"><timerEventDefinition/></intermediateCatchEvent>",
                "intermediateCatchEvent");
        assertRejected("<flowable:executionListener event=\"start\" delegateExpression=\"${bean}\"/>", "扩展元素");
    }

    /** 绑 Bean 的扩展属性与元素同样危险:白名单只放审批人绑定与面板业务标注,能力类属性一律拒 */
    @Test
    void rejectsCapabilityAttributes() {
        assertRejected("<userTask id=\"u2\" flowable:delegateExpression=\"${bean}\"/>", "delegateExpression");
        assertRejected("<userTask id=\"u2\" flowable:formKey=\"leave\"/>", "formKey");
        assertRejected("<userTask id=\"u2\" flowable:class=\"com.snail.Evil\"/>", "扩展属性");
    }

    /** 表达式只准读标量:方法调用、属性导航、类型引用都是绕开元素白名单的后门 */
    @Test
    void rejectsExpressionBackdoors() {
        assertRejected("<userTask id=\"u2\" flowable:assignee=\"${execution.getVariable('x')}\"/>", "表达式");
        assertRejected("<userTask id=\"u2\" flowable:assignee=\"${user.name}\"/>", "表达式");
        assertRejected("<userTask id=\"u2\" flowable:assignee=\"${T(java.lang.Runtime)}\"/>", "表达式");
    }

    /**
     * 裸文本 UEL 绕过回归:JUEL 解析条件表达式不需要 ${} 包裹,
     * 不含 ${ 的裸方法调用文本若只按"出现 ${ 才裁剪"会整段绕过字符白名单。
     * 这组用例钉死"conditionExpression 必须整体形如 ${...}"的契约。
     */
    @Test
    void rejectsBareUelConditionExpressions() {
        assertRejected("""
                <sequenceFlow id="f2" sourceRef="start" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression">execution.getProcessEngineConfiguration()</conditionExpression>
                </sequenceFlow>""", "条件表达式必须整体形如");
        assertRejected("""
                <sequenceFlow id="f2" sourceRef="start" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression">java.lang.Runtime.getRuntime()</conditionExpression>
                </sequenceFlow>""", "条件表达式必须整体形如");
        assertRejected("""
                <sequenceFlow id="f2" sourceRef="start" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression">${execution.getVariable('x')}</conditionExpression>
                </sequenceFlow>""", "表达式");
    }

    /**
     * `#{...}` 是 deferred expression:求值后还要再走一次 EL,能拿到 bean 与任意方法,
     * 而字符白名单只裁 `${...}` 内部、从不识别 `#`——整段裸着穿过去(B4-01)。
     * 属性面与条件面都要收口:属性值直接落 flowable:assignee 一类,条件文本是 JUEL 裸求值入口。
     */
    @Test
    void rejectsHashUelEverywhere() {
        assertRejected("<userTask id=\"u2\" flowable:assignee=\"#{execution.getProcessEngine()}\"/>",
                "不允许 #{} 形态");
        assertRejected("<userTask id=\"u2\" flowable:candidateGroups=\"#{a.b}\"/>", "不允许 #{} 形态");
        assertRejected("<userTask id=\"u2\" flowable:candidateUsers=\"#{a.b}\"/>", "不允许 #{} 形态");
        assertRejected("""
                <userTask id="approve" name="会签" flowable:assignee="${assignee}">
                  <multiInstanceLoopCharacteristics isSequential="true"
                                                    flowable:collection="#{assigneeList}"
                                                    flowable:elementVariable="assignee"/>
                </userTask>""", "不允许 #{} 形态");
        // 首尾都合规的拼接绕过:${1} 与 #{evil} 各在一副括号里,只看 startsWith/endsWith 会双双放行;
        // 实际先被 #{} 硬拒截住,所以钉这条文案
        assertRejected("""
                <sequenceFlow id="f2" sourceRef="start" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${1}#{evil}]]></conditionExpression>
                </sequenceFlow>""", "不允许 #{} 形态");
        assertRejected("""
                <sequenceFlow id="f2" sourceRef="start" targetRef="approve">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${x}${y}]]></conditionExpression>
                </sequenceFlow>""", "条件表达式必须整体形如");
        assertRejected("""
                <userTask id="approve" name="会签" flowable:assignee="${assignee}">
                  <multiInstanceLoopCharacteristics isSequential="true"
                                                    flowable:collection="assigneeList"
                                                    flowable:elementVariable="assignee">
                    <completionCondition xsi:type="tFormalExpression"><![CDATA[#{nrOfCompletedInstances > 1}]]></completionCondition>
                  </multiInstanceLoopCharacteristics>
                </userTask>""", "不允许 #{} 形态");
        // 非条件类元素文本(如 documentation)里的 #{} 也要拦:它不进条件分支,只靠属性/文本扫描兜底
        assertRejected("<userTask id=\"approve\" name=\"审批\"/>"
                + "<documentation>#{runtime.exec}</documentation>", "不允许 #{} 形态");
    }

    /** 收紧不能过界:面板里真实会出现的标量读法必须照常放行,否则发布链路自己先断 */
    @Test
    void stillAcceptsScalarReadingAfterHashClosure() {
        assertEquals("p", validator.validate(wrap("p", """
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="审批" flowable:assignee="${approver}"
                          flowable:candidateUsers="${owner},${backup}"/>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="gw"/>
                <exclusiveGateway id="gw"/>
                <sequenceFlow id="f3" sourceRef="gw" targetRef="end">
                  <conditionExpression xsi:type="tFormalExpression"><![CDATA[${!approved}]]></conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="f4" sourceRef="gw" targetRef="end"/>
                <endEvent id="end"/>""")));
    }

    /** 求值语言切换属性会架空字符白名单:expressionLanguage/typeLanguage 一律拒绝 */
    @Test
    void rejectsLanguageOverrideAttributes() {
        assertRejected("<userTask id=\"u2\" expressionLanguage=\"juel\"/>", "属性不在白名单内");
        assertRejected("<userTask id=\"u2\" typeLanguage=\"http://java.sun.com/java\"/>", "属性不在白名单内");
    }

    /** 外部实体不解析:DOCTYPE 直接拒,设计器产物不该有它 */
    @Test
    void rejectsDoctype() {
        BizException error = assertThrows(BizException.class, () -> validator.validate(
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                        + "<!DOCTYPE definitions [<!ENTITY x \"y\">]>"
                        + "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
                        + " targetNamespace=\"http://snail.platform/test\">"
                        + "<process id=\"p\" isExecutable=\"true\"><startEvent id=\"start\"/>"
                        + "<userTask id=\"approve\"/><endEvent id=\"end\"/></process></definitions>"));
        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("DOCTYPE"), error.getMessage());
    }

    /** 结构不合格的定义不能进流程:一个开始、有终、必须有人工环节、标识形态合规 */
    @Test
    void rejectsBrokenShape() {
        assertBodyRejected("""
                <startEvent id="s1"/><startEvent id="s2"/>
                <userTask id="approve"/><sequenceFlow id="f" sourceRef="s1" targetRef="approve"/>
                <endEvent id="end"/>""", "只能有一个开始事件");
        assertBodyRejected("<startEvent id=\"start\"/><userTask id=\"approve\"/>", "缺少结束事件");
        assertBodyRejected("<startEvent id=\"start\"/><endEvent id=\"end\"/>", "至少需要一个用户任务");
        assertBodyRejected("""
                <startEvent id="start"/><userTask id="approve"/><endEvent id="end"/>
                <process id="second"/>""", "一个 process");
        assertThrows(BizException.class, () -> validator.validate(
                "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\""
                        + " targetNamespace=\"http://snail.platform/test\"/>"), "空定义应被拒");
        assertThrows(BizException.class, () -> validator.validate(""), "空白入参应被拒");
    }

    /** 流程标识形态与小写字母开头口径一致:它同时是模型 key 与查询条件 */
    @Test
    void rejectsNonLowerCaseProcessKey() {
        BizException error = assertThrows(BizException.class, () -> validator.validate(wrap("LeaveApply", """
                <startEvent id="start"/>
                <userTask id="approve"/>
                <endEvent id="end"/>""")));
        assertTrue(error.getMessage().contains("流程标识不合法"), error.getMessage());
    }

    /* ------------------------------ 辅助 ------------------------------ */

    /** 断言"骨架合法 + 越界片段"被拒且文案点名原因;业务码 400 供设计器直接提示 */
    private void assertRejected(String fragment, String expectedKeyword) {
        assertBodyRejected(SKELETON + "\n" + fragment, expectedKeyword);
    }

    private void assertBodyRejected(String processBody, String expectedKeyword) {
        BizException error = assertThrows(BizException.class,
                () -> validator.validate(wrap("p", processBody)));
        assertEquals(400, error.getCode(), error.getMessage());
        assertTrue(error.getMessage().contains(expectedKeyword),
                "拒绝文案应包含 [" + expectedKeyword + "],实际:" + error.getMessage());
    }

    /**
     * 并行会审的标准形状:扇出 → 甲、乙两条单任务支线 → 汇聚 → 丁。
     * 负例都在它基础上改一处,保证报出来的原因是那一处引起的。
     */
    private static final String PARALLEL_OK = """
            <startEvent id="start"/>
            <sequenceFlow id="f1" sourceRef="start" targetRef="split"/>
            <parallelGateway id="split"/>
            <sequenceFlow id="f2" sourceRef="split" targetRef="a"/>
            <sequenceFlow id="f3" sourceRef="split" targetRef="b"/>
            <userTask id="a" name="甲"/>
            <userTask id="b" name="乙"/>
            <sequenceFlow id="f4" sourceRef="a" targetRef="join"/>
            <sequenceFlow id="f5" sourceRef="b" targetRef="join"/>
            <parallelGateway id="join"/>
            <sequenceFlow id="f6" sourceRef="join" targetRef="d"/>
            <userTask id="d" name="丁"/>
            <sequenceFlow id="f7" sourceRef="d" targetRef="end"/>
            <endEvent id="end"/>""";

    /** 人工审批的最小骨架:开始→审批→结束 */
    private static final String SKELETON = """
            <startEvent id="start"/>
            <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
            <userTask id="approve" name="审批"/>
            <sequenceFlow id="f2" sourceRef="approve" targetRef="end"/>
            <endEvent id="end"/>""";

    /** 包一层 definitions 外壳,让每条负例只测它要测的那一点 */
    private static String wrap(String processId, String processBody) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                             xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://snail.platform/test">
                  <process id="%s" isExecutable="true">
                %s
                  </process>
                </definitions>
                """.formatted(processId, processBody);
    }
}
