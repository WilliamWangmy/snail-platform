package com.snail.platform.function.workflow.task.service;

import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.workflow.engine.WorkflowEngineGateway;
import com.snail.platform.framework.workflow.engine.WorkflowInstance;
import com.snail.platform.framework.workflow.engine.WorkflowNextNodes;
import com.snail.platform.framework.workflow.engine.WorkflowTask;
import com.snail.platform.function.system.api.UserBriefPort;
import com.snail.platform.function.system.api.UserBriefPort.UserBrief;
import com.snail.platform.function.workflow.api.WorkflowStatus;
import com.snail.platform.function.workflow.support.WorkflowOutcomeDispatcher;
import com.snail.platform.function.workflow.task.dto.WorkflowDoneVO;
import com.snail.platform.function.workflow.task.dto.WorkflowHandleRequest;
import com.snail.platform.function.workflow.task.dto.WorkflowNextNodesVO;
import com.snail.platform.function.workflow.task.dto.WorkflowTaskQuery;
import com.snail.platform.function.workflow.task.dto.WorkflowTodoVO;
import com.snail.platform.function.workflow.task.dto.WorkflowTransferRequest;
import com.snail.platform.function.workflow.task.service.WorkflowTaskRecordService.Trace;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:任务中心的编排层——待办/已办读模型装配,签收/通过/驳回/转办四个动作(方案 §6.1、§8 P3)。
 * 上游:WorkflowTaskController;下游:framework-workflow 网关(引擎一切读写只经它)、
 * 审批台账 WorkflowTaskRecordService、通知 WorkflowNotifyService、结果回调 WorkflowOutcomeDispatcher、用户档案 UserBriefPort。
 * 口径:
 * 1) 办理权只在网关判(租户 + 办理人/候选角色/抢签候选用户),本层不重复判也不绕过——重复判就会有第二套答案;
 * 2) 动作与留痕同事务,引擎写成功、台账失败即整体回滚,不给"流程走了却没记录"留缝;
 * 3) 展示名在查询时刻从用户档案取(列表说"现在叫什么"),台账里的快照才是"当时叫什么";
 * 4) 通过/驳回往流程变量写一个布尔 approved,去向由定义分支决定;提交前先按「现有变量+本次结果」
 *    预测下一节点:一个都没有即拒绝提交并提示联系管理员,有条出线算不出来即点名拒绝,
 *    多个互斥分支同时满足必须由办理人指定,平台用引擎的 changeActivityState 直达选定节点,
 *    不再赌网关的声明顺序;选定项必须落在候选内,不需要选时不接受目标节点(见 requireRoutable);
 * 5) 并行支路上的驳回是整单动作:支路被发布闸门钉成"一条无条件直连线到汇聚",画不出退回目标,
 *    所以这一支一否就终止整个实例(引擎删实例),兄弟支线的在册待办随之消失并逐人收到说明。
 *    不这么做的话,驳回的那支走掉了、另一支还停在汇聚口等一个永远不会来的同伴——实例在途、无待办、
 *    谁也办不动;这是实测出来的僵尸单,不是假想;
 * 6) 通知只在事务提交后发,发不出去不影响已成立的审批。
 */
@Service
public class WorkflowTaskService {

    /** 审批结果变量名:与 BPMN 排他网关的 ${approved} 条件对应,是平台与流程定义之间的唯一暗号 */
    private static final String VARIABLE_APPROVED = "approved";

    /** 流程引擎网关 */
    private final WorkflowEngineGateway gateway;

    /** 审批台账写入 */
    private final WorkflowTaskRecordService recordService;

    /** 提交后通知 */
    private final WorkflowNotifyService notifyService;

    /** 用户档案端口:展示名与转办目标校验 */
    private final UserBriefPort userBriefPort;

    /** 流程结果回调派发单点:流程走完时把结果交给认领该业务类型的模块 */
    private final WorkflowOutcomeDispatcher outcomeDispatcher;

    public WorkflowTaskService(WorkflowEngineGateway gateway, WorkflowTaskRecordService recordService,
                               WorkflowNotifyService notifyService, UserBriefPort userBriefPort,
                               WorkflowOutcomeDispatcher outcomeDispatcher) {
        this.gateway = gateway;
        this.recordService = recordService;
        this.notifyService = notifyService;
        this.userBriefPort = userBriefPort;
        this.outcomeDispatcher = outcomeDispatcher;
    }

    /** 我的待办:引擎分页 + 业务坐标批量回查 + 展示名批量取档,一页数据三次查询,没有逐行回查 */
    public PageResult<WorkflowTodoVO> pageTodo(WorkflowTaskQuery query) {
        long total = gateway.countTodo();
        List<WorkflowTask> tasks = gateway.findTodo(offset(query), query.pageSize());
        if (tasks.isEmpty()) {
            return PageResult.of(List.of(), total);
        }
        Map<String, WorkflowInstance> instances = instancesOf(tasks);
        Map<Long, String> names = namesOf(tasks, instances);
        List<WorkflowTodoVO> rows = tasks.stream()
                .map(task -> {
                    WorkflowInstance instance = instances.get(task.instanceId());
                    Long initiatorId = WorkflowTodoVO.toUserId(instance == null ? null : instance.startUserId());
                    Long assigneeId = WorkflowTodoVO.toUserId(task.assignee());
                    return WorkflowTodoVO.of(task, instance,
                            initiatorId == null ? null : names.get(initiatorId),
                            assigneeId == null ? null : names.get(assigneeId));
                })
                .toList();
        return PageResult.of(rows, total);
    }

    /** 我的已办:引擎历史任务分页,倒序按办结时刻 */
    public PageResult<WorkflowDoneVO> pageDone(WorkflowTaskQuery query) {
        long total = gateway.countDone();
        List<WorkflowTask> tasks = gateway.findDone(offset(query), query.pageSize());
        if (tasks.isEmpty()) {
            return PageResult.of(List.of(), total);
        }
        Map<String, WorkflowInstance> instances = instancesOf(tasks);
        Map<Long, String> names = namesOf(List.of(), instances);
        List<WorkflowDoneVO> rows = tasks.stream().map(task -> {
            WorkflowInstance instance = instances.get(task.instanceId());
            Long initiatorId = WorkflowTodoVO.toUserId(instance == null ? null : instance.startUserId());
            return WorkflowDoneVO.of(task, instance,
                    initiatorId == null ? null : names.get(initiatorId));
        }).toList();
        return PageResult.of(rows, total);
    }

    /** 签收:把候选任务领到自己名下。领完别人就办不了了,所以这一步必须留痕 */
    @Transactional
    public void claim(String taskId, WorkflowHandleRequest request) {
        WorkflowTask task = gateway.requireHandlableTask(taskId);
        WorkflowInstance instance = gateway.requireInstance(task.instanceId());
        gateway.claim(taskId);
        recordService.record(Trace.ofTask(WorkflowTaskRecordService.ACTION_CLAIM, task,
                recordService.businessTypeOf(task.instanceId()), instance.businessKey(), request.comment()));
    }

    /** 通过:办理并推进流程,结果变量为 true;多分支同时满足时按 targetNodeId 直达 */
    @Transactional
    public void approve(String taskId, WorkflowHandleRequest request) {
        handle(taskId, request.comment(), true, request.targetNodeId());
    }

    /** 驳回:同样是办理动作,只是把流程推向"不通过"那一侧 */
    @Transactional
    public void reject(String taskId, WorkflowHandleRequest request) {
        handle(taskId, request.comment(), false, request.targetNodeId());
    }

    /**
     * 办理前的只读预测:按动作结果推演下一节点,告诉前端要不要人选、有哪些可选。
     * 与 approve/reject 内部用的是同一套预测口径——展示与强制必须同源,否则"提示一个样、提交另一个样"。
     */
    public WorkflowNextNodesVO nextNodes(String taskId, boolean approved) {
        WorkflowNextNodes next = gateway.predictNextNodes(taskId, Map.of(VARIABLE_APPROVED, approved));
        List<WorkflowNextNodesVO.Node> nodes = next.nodes().stream()
                .map(node -> new WorkflowNextNodesVO.Node(node.activityId(), node.nodeName(), node.nodeType()))
                .toList();
        return new WorkflowNextNodesVO(nodes, next.requireSelect(), next.blockedReason(),
                next.parallelBranch(), next.waitingReason());
    }

    /**
     * 转办:改派给指定人并留痕。目标人先过用户档案校验——把单子派给不存在的人或别的租户,
     * 引擎不会报错,只会静默产出一条谁也办不了的待办。
     */
    @Transactional
    public void transfer(String taskId, WorkflowTransferRequest request) {
        WorkflowTask task = gateway.requireHandlableTask(taskId);
        WorkflowInstance instance = gateway.requireInstance(task.instanceId());
        UserBrief target = userBriefPort.briefs(List.of(request.targetUserId())).stream()
                .findFirst()
                .orElseThrow(() -> BizException.badRequest("转办目标用户不存在或不在当前租户"));
        gateway.transfer(taskId, String.valueOf(request.targetUserId()));
        recordService.record(Trace.ofTransfer(task, recordService.businessTypeOf(task.instanceId()),
                instance.businessKey(), target.userId(), target.nickname(), request.comment()));
        notifyService.notifyUsers("转办提醒:" + blankTo(instance.name(), "流程任务"),
                "有单子转给您:「" + blankTo(task.name(), task.taskDefinitionKey()) + "」,缘由:"
                        + blankTo(request.comment(), "未填写") + "。"
                        + WorkflowNotifyService.coordinate(instance.businessKey()),
                List.of(target.userId()));
    }

    /** 办理的共同路径:取坐标→预测下一节点定提交方式→推进引擎→落台账→按后续节点情况发提醒 */
    private void handle(String taskId, String comment, boolean approved, String targetNodeId) {
        WorkflowTask task = gateway.requireHandlableTask(taskId);
        WorkflowInstance instance = gateway.requireInstance(task.instanceId());
        String businessType = recordService.businessTypeOf(task.instanceId());
        WorkflowNextNodes next = gateway.predictNextNodes(taskId, Map.of(VARIABLE_APPROVED, approved));
        String target = targetNodeId == null || targetNodeId.isBlank() ? null : targetNodeId.trim();
        requireRoutable(next, target);
        // 并行支路上的驳回没有"退回哪个节点"可画(闸门保证支路是直连线),剩下的语义只有一个:整单不通过。
        // 先把兄弟支线的在册任务抄下来——实例一终止,这些待办就查不到了,而它们消失得给个说法。
        List<WorkflowTask> siblings = !approved && next.parallelBranch()
                ? gateway.findTasksOfInstance(instance.id()).stream()
                        .filter(other -> !other.id().equals(taskId)).toList()
                : List.of();
        // 办结前在册的任务 id:办结后要按差集发提醒。并发区间里剩下的那几个待办在提交之前就已经存在,
        // 不滤掉就是每办完一个人,还在办的人再收一张同名「待办提醒」(三人会签实测收到两条)。
        Set<String> alreadyOpen = gateway.findTasksOfInstance(instance.id()).stream()
                .map(WorkflowTask::id).collect(Collectors.toCollection(LinkedHashSet::new));
        if (!approved && next.parallelBranch()) {
            gateway.rejectWholeInstance(instance.id(), comment);
        } else if (next.requireSelect()) {
            gateway.completeToNode(taskId, target, Map.of(VARIABLE_APPROVED, approved));
        } else {
            gateway.complete(taskId, Map.of(VARIABLE_APPROVED, approved));
        }
        recordService.record(Trace.ofTask(approved
                        ? WorkflowTaskRecordService.ACTION_APPROVE : WorkflowTaskRecordService.ACTION_REJECT,
                task, businessType, instance.businessKey(), comment));

        List<WorkflowTask> openTasks = gateway.findTasksOfInstance(instance.id());
        if (openTasks.isEmpty()) {
            notifyOutcome(instance, approved);
            // 整单驳回要单独交代:兄弟支线的待办是随实例一起消失的,不说一句就是凭空蒸发
            if (!siblings.isEmpty()) {
                notifyService.notifyRejectedByPeer(siblings, instance.name(), instance.businessKey());
            }
            // 流程走完:把结果交给认领该业务类型的模块。没挂业务的裸流程 businessType 为空,派发即静默跳过
            outcomeDispatcher.dispatch(businessType, instance.businessKey(), instance.id(),
                    approved ? WorkflowStatus.APPROVED : WorkflowStatus.REJECTED);
            return;
        }
        // 到这儿实例仍在途:可能只是别的支线还没办完(零张新待办),也可能是本次真的推进出了新节点。
        // 只对新生成的待办发提醒,别拿"还剩几张"当"新出几张"。
        openTasks.stream()
                .filter(created -> !alreadyOpen.contains(created.id()))
                .forEach(nextTask -> {
                    notifyService.remindTodo(nextTask, instance.name(), instance.businessKey());
                    notifyService.notifyCc(nextTask, instance.name(), instance.businessKey());
                });
    }

    /**
     * 提交前的去向强制,与 nextNodes 端点同源(展示与执法两套答案就是「提示一个样、提交另一个样」):
     * 1) 判不准——有条出线算不出来,引擎真走到那一步同样报错,点名拒绝好过让实例卡死在途;
     * 2) 候选为空——没有任何分支满足,定义或变量出了问题;
     * 3) 带了 targetNodeId 就必须落在候选里,越界一律拒——否则等于允许把单子投到图上不相邻的节点;
     * 4) 不需要选时只允许一个落点:隐式扇出/并行网关会同时生成多个后继,挑其中一个交不成,只能整体生成。
     */
    private static void requireRoutable(WorkflowNextNodes next, String target) {
        if (next.blocked()) {
            throw BizException.badRequest(next.blockedReason());
        }
        if (next.nodes().isEmpty()) {
            throw BizException.badRequest("无节点可以提交,请联系系统管理员");
        }
        if (target == null) {
            if (next.requireSelect()) {
                throw BizException.badRequest("多个节点同时满足提交条件,请先选择提交到的目标节点");
            }
            return;
        }
        if (next.nodes().stream().noneMatch(node -> node.activityId().equals(target))) {
            throw BizException.badRequest("目标节点不在当前可选范围内,请重新选择");
        }
        if (!next.requireSelect()) {
            throw BizException.badRequest("当前提交的多个后继会同时生成,无需指定目标节点,请刷新后重新提交");
        }
    }

    /** 流程办结:告知发起人结果。发起人自己办的最后一 step 不给自己发通知 */
    private void notifyOutcome(WorkflowInstance instance, boolean approved) {
        Long initiatorId = WorkflowTodoVO.toUserId(instance.startUserId());
        Long actorId = LoginUserContextHolder.userId();
        if (initiatorId == null || Objects.equals(initiatorId, actorId)) {
            return;
        }
        notifyService.notifyUsers("流程" + (approved ? "已通过" : "被驳回") + ":" + blankTo(instance.name(), "流程"),
                "您发起的「" + blankTo(instance.name(), "流程") + "」" + (approved ? "已审批通过。" : "已被驳回。")
                        + WorkflowNotifyService.coordinate(instance.businessKey()),
                List.of(initiatorId));
    }

    /** 一页任务对应的实例视图,按实例 ID 批量取 */
    private Map<String, WorkflowInstance> instancesOf(List<WorkflowTask> tasks) {
        List<String> instanceIds = tasks.stream().map(WorkflowTask::instanceId).distinct().toList();
        return gateway.findInstancesByIds(instanceIds).stream()
                .collect(Collectors.toMap(WorkflowInstance::id, Function.identity()));
    }

    /**
     * 展示名批量取档:一页里出现的发起人(来自实例视图)与办理人(来自任务视图)一次查完。
     * ID 解析不了的(系统/异步触发的空身份、脏数据)静默缺席,列表照常出——展示名缺一个不如整行还在。
     */
    private Map<Long, String> namesOf(List<WorkflowTask> tasks, Map<String, WorkflowInstance> instances) {
        List<String> rawIds = new ArrayList<>();
        tasks.forEach(task -> rawIds.add(task.assignee()));
        instances.values().forEach(instance -> rawIds.add(instance.startUserId()));
        Set<Long> ids = new LinkedHashSet<>();
        rawIds.stream().map(WorkflowTodoVO::toUserId).filter(Objects::nonNull).forEach(ids::add);
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userBriefPort.briefs(ids).stream()
                .filter(brief -> brief.nickname() != null)
                .collect(Collectors.toMap(UserBrief::userId, UserBrief::nickname));
    }

    /** 引擎分页是 offset/limit,页码在这里换算 */
    private static int offset(WorkflowTaskQuery query) {
        return (query.pageNum() - 1) * query.pageSize();
    }

    private static String blankTo(String raw, String fallback) {
        return raw == null || raw.isBlank() ? fallback : raw;
    }
}
