/**
 * 任务中心：WorkflowTaskController 镜像。
 */
import { http } from '@/utils/request';
import type { PageQueryParam, PageResult } from '@/types/api';

/** WorkflowTodoVO 镜像 */
export interface WorkflowTodoVO {
  taskId: string;
  taskDefinitionKey: string;
  taskName: string;
  instanceId: string;
  definitionKey?: string;
  businessKey?: string;
  instanceName?: string;
  initiatorId?: number;
  initiatorName?: string;
  assigneeId?: number | null;
  assigneeName?: string | null;
  claimed: boolean;
  createTime?: string;
  dueDate?: string;
}

/** WorkflowDoneVO 镜像 */
export interface WorkflowDoneVO {
  taskId: string;
  taskDefinitionKey: string;
  taskName: string;
  instanceId: string;
  definitionKey?: string;
  businessKey?: string;
  instanceName?: string;
  initiatorId?: number;
  initiatorName?: string;
  createTime?: string;
  handledAt?: string;
}

/** 我的待办分页 */
export function pageTodoTasks(query: PageQueryParam): Promise<PageResult<WorkflowTodoVO>> {
  return http<PageResult<WorkflowTodoVO>>({ url: '/workflow/task/todo', method: 'GET', params: query });
}

/** 我的已办分页 */
export function pageDoneTasks(query: PageQueryParam): Promise<PageResult<WorkflowDoneVO>> {
  return http<PageResult<WorkflowDoneVO>>({ url: '/workflow/task/done', method: 'GET', params: query });
}

/** 签收任务：审批意见必填 */
export function claimTask(taskId: string, comment: string): Promise<void> {
  return http<void>({ url: `/workflow/task/${taskId}/claim`, method: 'POST', data: { comment } });
}

/** WorkflowNextNodesVO.Node 镜像：单个候选出口节点 */
export interface WorkflowNextNode {
  activityId: string;
  nodeName: string;
  nodeType: 'USER_TASK' | 'END';
}

/** WorkflowNextNodesVO 镜像：下一节点预测结论 */
export interface WorkflowNextNodesResult {
  nodes: WorkflowNextNode[];
  requireSelect: boolean;
  /** 有条出线算不出来（变量缺失/越界语法）时的点名文案；为空代表判定成功 */
  blockedReason?: string;
  /** 本节点走在并行支路上：此时「驳回」是整单不通过（支路画不出退回目标），按钮文案要跟着改 */
  parallelBranch?: boolean;
  /** 还有兄弟支线没办完的说明；非空时下一节点要等同组全部到齐才生成，提示不能写成"立刻流转" */
  waitingReason?: string;
}

/**
 * 预测下一节点：办理提交前的只读校验，approved 指明本次按通过(true)还是驳回(false)推演。
 * blockedReason 非空说明去向判不准（先于 nodes 判读）；nodes 为空提示"无节点可提交"；
 * requireSelect=true 时必须选定 targetNodeId 再提交；waitingReason 非空要把流转说成"等待其他支线"。
 */
export function getNextNodes(
  taskId: string,
  approved: boolean
): Promise<WorkflowNextNodesResult> {
  return http<WorkflowNextNodesResult>({
    url: `/workflow/task/${taskId}/next-nodes`,
    method: 'POST',
    data: { approved }
  });
}

/** 审批通过：审批意见必填；多分支同时满足时带 targetNodeId 直达 */
export function approveTask(taskId: string, comment: string, targetNodeId?: string): Promise<void> {
  return http<void>({ url: `/workflow/task/${taskId}/approve`, method: 'POST', data: { comment, targetNodeId } });
}

/** 审批驳回：审批意见必填；多分支同时满足时带 targetNodeId 直达 */
export function rejectTask(taskId: string, comment: string, targetNodeId?: string): Promise<void> {
  return http<void>({ url: `/workflow/task/${taskId}/reject`, method: 'POST', data: { comment, targetNodeId } });
}

/** 转办：目标用户 + 可选缘由 */
export function transferTask(taskId: string, targetUserId: number, comment?: string): Promise<void> {
  return http<void>({ url: `/workflow/task/${taskId}/transfer`, method: 'POST', data: { targetUserId, comment } });
}
