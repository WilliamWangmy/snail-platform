/**
 * 前端白名单校验器：完整镜像后端 BpmnSecurityValidator 规则（含附录 7.2 白名单改动后口径）。
 * 保存/发布前本地拦截，error 阻断、warn 仅提示；target 指向元素 id 供画布定位标红。
 */
import type { FlowElementLike } from './flowableExtension';
import { getMultiInstance, readFlowableAttr } from './flowableExtension';
import { ACTION_BUTTONS, NOTIFY_TYPES } from './flowType';

export interface ValidationIssue {
  level: 'error' | 'warn';
  /** 元素 id：画布/面板定位用 */
  target?: string;
  message: string;
}

export interface ModelerLike {
  get(service: 'elementRegistry'): { getAll: () => FlowElementLike[] };
  get(service: 'canvas'): { getRootElements: () => FlowElementLike[] };
  get(service: 'bpmnFactory'): { create: (type: string, props?: Record<string, unknown>) => unknown };
}

/**
 * bpmn:FlowNode / bpmn:SequenceFlow 的 moddle 视图。
 * 扇出汇聚的判定要在图上走，所以只认 businessObject 上的引用（设计器序列化 <incoming>/<outgoing>
 * 用的就是这一份），不碰画布图形元素——图形元素只在删线重连时才同步，容易比模型晚一步。
 */
interface FlowNodeBo {
  id?: string;
  $type?: string;
  name?: string;
  incoming?: FlowNodeBo[];
  outgoing?: FlowNodeBo[];
  sourceRef?: FlowNodeBo;
  targetRef?: FlowNodeBo;
  conditionExpression?: { body?: string };
}

/** v1 元素白名单（BPMN 模型命名空间 localName） */
const ALLOWED_TYPES = new Set([
  'bpmn:Process',
  'bpmn:StartEvent',
  'bpmn:EndEvent',
  'bpmn:UserTask',
  'bpmn:ExclusiveGateway',
  'bpmn:ParallelGateway',
  'bpmn:SequenceFlow',
]);

const MAX_ELEMENT_COUNT = 200;
const MAX_XML_BYTES = 2 * 1024 * 1024;
const PROCESS_ID_PATTERN = /^[a-z][A-Za-z0-9_]{0,63}$/;

/** 表达式字符白名单：刻意不含 . ( ) [ ] , # @ */
const EXPRESSION_OPERATORS = "+-*/%<>=!&|~?:'\"";

function isScalarExpressionBody(body: string): boolean {
  return [...body].every((c) => c === '_' || c === ' ' || /[A-Za-z0-9]/.test(c) || EXPRESSION_OPERATORS.includes(c));
}

function scanExpressionText(text: string, where: string, issues: ValidationIssue[]): void {
  let cursor = 0;
  while ((cursor = text.indexOf('${', cursor)) >= 0) {
    const end = text.indexOf('}', cursor);
    if (end < 0) {
      issues.push({ level: 'error', message: `${where}：表达式缺少闭合括号` });
      return;
    }
    const body = text.slice(cursor + 2, end);
    if (!isScalarExpressionBody(body)) {
      issues.push({
        level: 'error',
        message: `${where}：表达式只允许读取标量变量，不允许方法调用或属性导航（\${${body}}）`,
      });
    }
    cursor = end + 1;
  }
}

/** 码值注册表：与后端动作存在性对齐（作废/委托为预留码位，配置合法但任务中心暂不渲染） */
const ACTION_CODES = new Set(ACTION_BUTTONS.map((b) => b.code));
const NOTIFY_CODES = new Set(['', ...NOTIFY_TYPES.map((n) => n.code)]);

function validateElement(el: FlowElementLike, issues: ValidationIssue[]): void {
  const bo = el.businessObject;
  const type = bo.$type as string;
  const id = (bo.id as string) ?? '';
  const where = `${type}${id ? `(${id})` : ''}`;

  if (!ALLOWED_TYPES.has(type)) {
    issues.push({ level: 'error', target: id, message: `元素不在 v1 白名单内：${type}` });
    return;
  }

  // 所有属性值统一过表达式扫描（含 assignee=${assignee} 等引用写法）
  for (const [key, value] of Object.entries(bo)) {
    if (key.startsWith('$') || typeof value !== 'string') continue;
    scanExpressionText(value, `${where}.${key}`, issues);
  }

  if (type === 'bpmn:UserTask') {
    validateUserTask(el, id, where, issues);
  }

  if (type === 'bpmn:SequenceFlow') {
    const cond = bo.conditionExpression as { body?: string } | undefined;
    const body = cond?.body?.trim() ?? '';
    if (body && !body.startsWith('${')) {
      issues.push({ level: 'error', target: id, message: `${where}：条件表达式必须形如 \${...}` });
    } else if (body) {
      scanExpressionText(body, where, issues);
    }
  }

  const mi = getMultiInstance(el);
  if (mi) {
    const condBody = (mi.completionCondition as { body?: string } | undefined)?.body?.trim() ?? '';
    if (condBody && !condBody.startsWith('${')) {
      issues.push({ level: 'error', target: id, message: `${where}：完成条件必须形如 \${...}` });
    } else if (condBody) {
      scanExpressionText(condBody, where, issues);
    }
  }
}

function validateUserTask(el: FlowElementLike, id: string, where: string, issues: ValidationIssue[]): void {
  const mi = getMultiInstance(el);
  const buttons = readFlowableAttr(el, 'actionButtons');
  if (buttons) {
    const invalid = buttons.split(',').map((s) => s.trim()).filter((c) => c && !ACTION_CODES.has(c));
    if (invalid.length > 0) {
      issues.push({ level: 'error', target: id, message: `${where}：办理按钮码值非法（${invalid.join(',')}）` });
    }
  }
  const notify = readFlowableAttr(el, 'notifyType');
  if (notify) {
    const invalid = notify.split(',').map((s) => s.trim()).filter((c) => c && !NOTIFY_CODES.has(c));
    if (invalid.length > 0) {
      issues.push({ level: 'error', target: id, message: `${where}：通知方式码值非法（${invalid.join(',')}）` });
    }
  }

  if (mi) {
    // 多人-并行/串行：userTask 本体应引用元素变量
    const assignee = readFlowableAttr(el, 'assignee');
    const elementVariable = String(mi.elementVariable ?? '');
    if (assignee && assignee !== `\${${elementVariable}}`) {
      issues.push({
        level: 'warn',
        target: id,
        message: `${where}：多人审批下 assignee 建议引用元素变量 \${${elementVariable}}`,
      });
    }
    return;
  }

  // 单人/竞争：审批人绑定检查
  const hasAssignee = Boolean(readFlowableAttr(el, 'assignee'));
  const hasGroups = Boolean(readFlowableAttr(el, 'candidateGroups'));
  const hasCandidates = Boolean(readFlowableAttr(el, 'candidateUsers'));
  if (!hasAssignee && !hasGroups && !hasCandidates) {
    issues.push({ level: 'warn', target: id, message: `${where}：该任务无审批人` });
  }
}

/**
 * 网关出线与默认分支（兜底）口径，与后端 BpmnSecurityValidator 同一条：
 * 出线多于一条时每条都要有条件，否则它会与「同时为真」的其他分支一起变成办理人的备选项；
 * 兜底分支请用 ContextPad 的「设为源节点默认分支」——后端把 default 只认在排他网关上，
 * 且要求它指向本网关的一条无条件出线，配错的位置发布必被拒。
 */
function validateGatewayBranches(el: FlowElementLike, issues: ValidationIssue[]): void {
  const outgoings = (el as unknown as { outgoing?: FlowElementLike[] }).outgoing ?? [];
  const defaultId = defaultFlowId(el);
  if (defaultId && !outgoings.some((flow) => String(flow.businessObject.id ?? '') === defaultId)) {
    issues.push({
      level: 'error',
      target: String(el.businessObject.id ?? ''),
      message: `默认分支(${defaultId})不是本节点的出线，请重新连线后再设默认`,
    });
  } else if (defaultId) {
    const flow = outgoings.find((item) => String(item.businessObject.id ?? '') === defaultId)!;
    if (readCondition(flow)) {
      issues.push({
        level: 'error',
        target: defaultId,
        message: `默认分支(${defaultId})不能再带条件：兜底的语义是无条件`,
      });
    }
  }
  // 唯一出线不该带条件:引擎只在两条以上出线里挑,这条条件永远不会被判定（后端同口径拒绝发布）
  if (outgoings.length === 1 && String(el.businessObject.$type ?? '') === 'bpmn:ExclusiveGateway') {
    const only = outgoings[0];
    if (!only) return;
    const onlyId = String(only.businessObject.id ?? '');
    if (onlyId !== defaultId && readCondition(only)) {
      issues.push({
        level: 'error',
        target: onlyId,
        message: `排他网关 ${nodeLabel(el.businessObject as unknown as FlowNodeBo)} 只有一条出线却带了条件：`
          + '网关要在两条以上出线里挑，唯一出线不会被判定，这个条件毫无作用。'
          + '要么去掉这条线的条件（无条件直连），要么把另一个去向也画出来再接条件',
      });
    }
  }
  if (outgoings.length <= 1) return;
  for (const flow of outgoings) {
    if (String(flow.businessObject.id ?? '') === defaultId) continue;
    if (!readCondition(flow)) {
      issues.push({
        level: 'warn',
        target: (flow.businessObject.id as string) ?? '',
        message: '网关出线未配条件：它会与其他满足的分支同时成为备选，办理人须手工选定；做兜底请「设为源节点默认分支」',
      });
    }
  }
}

/** default 只允许挂在排他网关上：并行网关全部出线一起走、用户任务多线是隐式扇出，兜底语义都不成立 */
function validateDefaultFlowPlacement(el: FlowElementLike, issues: ValidationIssue[]): void {
  const defaultId = defaultFlowId(el);
  if (!defaultId) return;
  const type = String(el.businessObject.$type ?? '');
  if (type === 'bpmn:ExclusiveGateway') return;
  issues.push({
    level: 'error',
    target: String(el.businessObject.id ?? ''),
    message: `默认分支只能设在排他网关上，当前挂在 ${type}(${defaultId})：后端发布会拒绝`,
  });
}

/**
 * 读默认分支指向的连线 id。
 * moddle 把 bpmn:default 声明成引用，序列化后写回 XML 才是 id，所以对象与字符串两种形态都要认。
 */
function defaultFlowId(el: FlowElementLike): string {
  const raw = (el.businessObject as { default?: unknown }).default;
  if (typeof raw === 'string') return raw.trim();
  const id = (raw as { id?: unknown } | undefined)?.id;
  return typeof id === 'string' ? id.trim() : '';
}

function readCondition(flow: FlowElementLike): string {
  const cond = flow.businessObject.conditionExpression as { body?: string } | undefined;
  return cond?.body?.trim() ?? '';
}

/**
 * 并行网关扇出/汇聚口径，与后端 BpmnSecurityValidator 同一条。
 * 「所有并行审批人都办完才进下一步」这条承诺押在「扇出的每条支路都被同一个汇聚收口」上：
 * 支路里只要允许分叉、条件线、排他网关或直达结束事件，一支的驳回就会把另一支的 token 永远晾在
 * 汇聚口——实测产出「实例在途、没有任何待办、谁也办不动」的僵尸单，只能管理员撤回。
 * 所以并行区间内只准画：若干个用户任务用无条件连线串成一支，末端接汇聚网关。
 * 走的是 businessObject 的 incoming/outgoing 引用（设计器序列化 <outgoing> 的同一份数据）。
 * 返回并行区间走过的节点 id：这些节点的「出线数」已由支路口径逐一点名，隐式并行规则不再重复报一遍。
 */
function validateParallelShape(
  children: FlowElementLike[],
  issues: ValidationIssue[]
): Set<string> {
  const gateways = children
    .map((el) => el.businessObject as unknown as FlowNodeBo)
    .filter((node) => node.$type === 'bpmn:ParallelGateway');
  const joins = new Set<string>();
  const reachedJoins = new Set<string>();
  const branchNodes = new Set<string>();
  let branchBroken = false;

  for (const gateway of gateways) {
    const id = String(gateway.id ?? '');
    const inCount = gateway.incoming?.length ?? 0;
    const outCount = gateway.outgoing?.length ?? 0;
    if (inCount >= 2 && outCount >= 2) {
      issues.push({
        level: 'error',
        target: id,
        message: `并行网关(${id})同时是扇出与汇聚（入线 ${inCount} 条、出线 ${outCount} 条）：v1 不支持嵌套并行，请拆成两个并行网关`,
      });
      continue;
    }
    if (inCount >= 2) {
      if (outCount !== 1) {
        issues.push({
          level: 'error',
          target: id,
          message: `汇聚网关(${id})收口后必须只有一条出线，当前 ${outCount} 条`,
        });
      }
      joins.add(id);
      continue;
    }
    if (outCount < 2) continue; // 一进一出只是过路点，不产生并发 token
    const walked = new Set<string>(); // 本次扇出各条支线走过的节点，汇聚网关不算
    for (const branch of gateway.outgoing ?? []) {
      const join = requireBranchReachesJoin(id, branch, issues, walked, branchNodes);
      if (!join) {
        branchBroken = true;
      } else {
        reachedJoins.add(join);
      }
    }
  }

  // 支路自身已经报过错了就不再补一句「汇聚没人扇出」：同一个缺陷说两遍只会让人以为是两个问题
  if (branchBroken) return branchNodes;
  for (const join of joins) {
    if (!reachedJoins.has(join)) {
      issues.push({
        level: 'error',
        target: join,
        message: `汇聚网关(${join})没有对应的并行扇出：它等不到任何支路`,
      });
    }
  }
  return branchNodes;
}

/**
 * 从扇出的一条支线沿唯一无条件出线前进，停在汇聚网关上则返回其 id，任何走散的形状都记一条 error。
 * walked 收本次扇出各条支线已经走过的节点：两条支线在半路汇进同一个审批框，那个节点会被执行两次、
 * 生成两张相同待办，汇聚该数的人也不对了——并行区间的汇合只允许发生在汇聚网关上。
 * branchNodes 顺带记下区间内走过的每个节点，供隐式并行规则免检（出线数已由支路口径点名）。
 */
function requireBranchReachesJoin(
  splitId: string,
  branch: FlowNodeBo,
  issues: ValidationIssue[],
  walked: Set<string>,
  branchNodes: Set<string>
): string {
  let branchId = String(branch.targetRef?.id ?? '');
  let viaFlowId = String(branch.id ?? '');
  let current: FlowNodeBo | undefined = branch.targetRef;
  const visited = new Set<string>([splitId]);

  for (;;) {
    if (!current) {
      issues.push({
        level: 'error',
        target: viaFlowId,
        message: `并行网关(${splitId})的支路 ${branchId}：连线 ${viaFlowId} 没有指向流程内的节点`,
      });
      return '';
    }
    const id = String(current.id ?? '');
    if (visited.has(id)) {
      issues.push({ level: 'error', target: id, message: `并行支路 ${branchId} 绕回节点 ${id}：不允许成环` });
      return '';
    }
    visited.add(id);
    branchNodes.add(id);
    if (current.$type === 'bpmn:ParallelGateway') {
      const inCount = current.incoming?.length ?? 0;
      if (inCount >= 2) return id;
      issues.push({
        level: 'error',
        target: id,
        message: `并行支路 ${branchId} 上的并行网关(${id})入线只有 ${inCount} 条，不是汇聚网关`,
      });
      return '';
    }
    if (current.$type === 'bpmn:ExclusiveGateway') {
      issues.push({
        level: 'error',
        target: id,
        message: `并行支路 ${branchId} 内不允许排他网关(${id})：并行区间只做同质会审，分支判断请画在扇出之前或汇聚之后`,
      });
      return '';
    }
    if (current.$type === 'bpmn:EndEvent') {
      issues.push({
        level: 'error',
        target: id,
        message: `并行支路 ${branchId} 直达结束事件，没有汇聚网关收口：汇聚会永远等不到这条支路`,
      });
      return '';
    }
    if (walked.has(id)) {
      issues.push({
        level: 'error',
        target: id,
        message: `并行网关(${splitId})的支线 ${branchId} 与另一条支线共用节点 ${nodeLabel(current)}：两条支线先后走到它，它会被执行两次、生成两张相同待办。每条支线请走自己的节点，末端各用一条线接同一个并行网关汇聚`,
      });
      return '';
    }
    walked.add(id);
    const flows = current.outgoing ?? [];
    if (flows.length !== 1) {
      issues.push({
        level: 'error',
        target: id,
        message: `并行支路 ${branchId} 内的节点(${id})必须有且只有一条出线，当前 ${flows.length} 条`,
      });
      return '';
    }
    const flow = flows[0]!;
    if (flow.conditionExpression?.body?.trim()) {
      issues.push({
        level: 'error',
        target: String(flow.id ?? ''),
        message: `并行支路 ${branchId} 内的连线 ${flow.id} 不允许带条件：并行区间每条支线都会走，条件在这里没有判定意义`,
      });
      return '';
    }
    viaFlowId = String(flow.id ?? '');
    branchId = String(flow.targetRef?.id ?? branchId);
    current = flow.targetRef;
  }
}

/**
 * 并发只能由并行网关表达，与后端 BpmnSecurityValidator 同一条：
 * 非网关节点自己拉两条以上出线是「隐式扇出」——看着像会审或分支，引擎实际不管条件每条都走，
 * 同时生成多张互不等待的待办；等待提示与整单驳回都只认并行网关，这条路上一个都不触发。
 * 反过来，多条线汇入同一个节点不需要拦：少一个 token 才是重复待办的成因，而汇合不会凭空多出 token。
 * 排他网关的多条出线打进同一节点、两条分支共用一个结束事件、驳回线绕回上游审批节点，全程都只有一个
 * token 在走，是常规画法。真正会同时到齐的多支线汇合（并行支路中途共用节点）归并行口径管。
 * branchNodes 里的节点已在并行区间内被支路口径逐一点名（多拉一条出线就是「必须有且只有一条出线」），
 * 这里跳过，免得同一个缺陷报两遍。
 */
function validateExplicitConcurrency(
  children: FlowElementLike[],
  branchNodes: Set<string>,
  issues: ValidationIssue[]
): void {
  for (const el of children) {
    const node = el.businessObject as unknown as FlowNodeBo;
    const type = String(node.$type ?? '');
    // 网关的分叉是它自己的语义；结束事件没有出线
    if (type === 'bpmn:ExclusiveGateway' || type === 'bpmn:ParallelGateway') continue;
    const outCount = node.outgoing?.length ?? 0;
    if (outCount < 2 || branchNodes.has(String(node.id ?? ''))) continue;
    issues.push({
      level: 'error',
      target: String(node.id ?? ''),
      message: `节点 ${nodeLabel(node)} 直接引出 ${outCount} 条线，这是隐式并行：引擎会同时走掉每条线、生成多张互不等待的待办，连线上的条件在这里没有判定意义。要按条件二选一，请在它后面接一个排他网关；要同时交给多人审批并等所有人办完，请接并行网关扇出，并在末端用同一个并行网关汇聚`,
    });
  }
}

/** 报错里的节点指代：设计器给了名字就带名字，没给只报 id */
function nodeLabel(node: FlowNodeBo): string {
  const name = String(node.name ?? '').trim();
  return name ? `${name}(${node.id})` : String(node.id ?? '');
}

/** 外部标签是独立图形元素，businessObject 复用被标注元素，校验与计数都要排除 */
function isDiagramLabel(el: FlowElementLike): boolean {
  return el.type === 'label';
}

/** 画布内联校验：结构 + 白名单 + 表达式 + 分支 */
export function validateModel(modeler: ModelerLike): ValidationIssue[] {
  const issues: ValidationIssue[] = [];
  const registry = modeler.get('elementRegistry').getAll();

  for (const el of registry) {
    if (!isDiagramLabel(el)) {
      validateElement(el, issues);
    }
  }

  // 结构闸门
  const roots = modeler.get('canvas').getRootElements();
  const process = roots.find((el) => el.businessObject.$type === 'bpmn:Process');
  if (process) {
    const children = ((process as unknown as { children?: FlowElementLike[] }).children ?? []).filter(
      (el) => typeof el.businessObject?.$type === 'string' && !isDiagramLabel(el),
    );
    const count = (type: string) => children.filter((el) => el.businessObject.$type === type).length;
    if (count('bpmn:StartEvent') !== 1) {
      issues.push({ level: 'error', message: '流程必须恰好包含一个开始事件' });
    }
    if (count('bpmn:EndEvent') < 1) {
      issues.push({ level: 'error', message: '流程缺少结束事件' });
    }
    if (count('bpmn:UserTask') < 1) {
      issues.push({ level: 'error', message: 'v1 只开放人工审批流程，至少需要一个用户任务' });
    }

    const processId = String(process.businessObject.id ?? '');
    if (!PROCESS_ID_PATTERN.test(processId)) {
      issues.push({
        level: 'error',
        target: processId,
        message: `流程标识必须小写字母开头（[a-z][A-Za-z0-9_]{0,63}）：当前 ${processId}`,
      });
    }

    for (const el of children) {
      const type = el.businessObject.$type as string;
      validateDefaultFlowPlacement(el, issues);
      // 出线条件检查只管排他网关：并行网关的每条出线本来就该无条件（全走），归并行口径管
      if (type === 'bpmn:ExclusiveGateway') {
        validateGatewayBranches(el, issues);
      }
    }
    // 顺序与后端一致：并行口径先点名支路上的形状，隐式并行规则只补检区间外的节点
    const branchNodes = validateParallelShape(children, issues);
    validateExplicitConcurrency(children, branchNodes, issues);
  } else {
    // 画布上没有 bpmn:Process：草稿缺 bpmndi 图形信息，节点根本没进画布，上面整套结构规则一条都没跑。
    // 静默放过就是「本地校验通过、后端发布被拒」两套答案，这里必须说破。
    issues.push({
      level: 'warn',
      message: '该草稿没有图形信息（bpmndi），画布未加载任何节点，本地结构校验未执行；'
        + '发布时仍由后端闸门把关，建议在画布上重画或重连线后再校验',
    });
  }

  const elementCount = registry.filter((el) => !isDiagramLabel(el)).length;
  if (elementCount > MAX_ELEMENT_COUNT) {
    issues.push({ level: 'error', message: `元素总数超过 ${MAX_ELEMENT_COUNT}` });
  }

  return issues;
}

/** XML 预检：体积（2MB 上限，与后端一致） */
export function validateXmlSize(xml: string): ValidationIssue[] {
  if (new TextEncoder().encode(xml).length > MAX_XML_BYTES) {
    return [{ level: 'error', message: '流程定义体积超过 2MB' }];
  }
  return [];
}
