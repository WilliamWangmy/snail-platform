package com.snail.platform.framework.workflow.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.ParallelGateway;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.UserTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 职责:办理前的「下一节点」预测——从当前节点沿出线向前推演,分支条件按「现有变量+本次动作结果」
 * 求值,枚举所有可能到达的用户任务/结束事件,并判定是否需要办理人显式选定去向。
 * 上游:WorkflowEngineGateway.predictNextNodes(唯一调用方);下游:BpmnModel 只读结构。
 * 口径(与引擎的取线规则逐条对齐——分叉的代价是「提示一个样、走起来另一个样」):
 * 1) 排他网关:引擎取「声明顺序第一个为真」的出线,本平台收集「所有为真」的分支,把多重满足暴露给
 *    办理人,再由 completeToNode 直达所选节点——不选就不许提交,所以两种取法落在同一个可选集合里。
 * 2) 其余节点(用户任务、开始事件…)有多条出线时引擎做的是隐式扇出:无条件线恒走、条件线各自求值,
 *    为真即同时生成;并行网关更是全部出线一起走。这些同时生成的分支属同一个结果集,不构成「二选一」。
 * 3) 默认线(default)不参与求值,只在其它线一条都不走时兜底——与引擎同口径;发布闸门把 default 限定
 *    在排他网关上,故这里只从 ExclusiveGateway 读它。
 * 4) 条件算不出来不再按「不满足」放过:引擎真走到那一步会以表达式异常收场(实例卡在途、界面只见系统
 *    繁忙),所以这里一律点名拒绝。判定与 JUEL 同为短路语义——左侧已定局时右侧不再解析变量,于是
 *    「只有通过分支才用得着」的变量没传,也不会把驳回一起判成算不出来。
 * 5) 条件语法只支持 BpmnSecurityValidator 放行的标量 UEL 子集(标识符/字面量/比较/与或非/三元,
 *    无括号无方法调用),因此自建求值器,不依赖 Flowable 内部 EL API。
 * 6) 推演停在下一个用户任务或结束事件。requireSelect = 存在两个以上「落点集合不同」的互斥结果集;
 *    多个分支会聚到同一批节点不算多重满足。
 */
final class WorkflowNextNodePredictor {

    /** 求值失败会点名回给办理人,同时留一条告警便于运维按流程定义排查 */
    private static final Logger log = LoggerFactory.getLogger(WorkflowNextNodePredictor.class);

    /** 结束事件的兜底展示名 */
    private static final String END_FALLBACK_NAME = "流程结束";

    private WorkflowNextNodePredictor() {
    }

    /** 待展开的一条入线:携带所属互斥结果集编号与路径访问集(环在此截断) */
    private record Pending(SequenceFlow flow, int outcome, Set<String> path) {
    }

    /** 条件算不出来:消息正文即回给前端的 blockedReason */
    private static final class UnevaluableException extends RuntimeException {

        UnevaluableException(String message) {
            super(message);
        }
    }

    /**
     * 从 currentActivityId 向前推演;variables 必须已含本次动作结果(如 approved)。
     * 返回候选节点按首次到达顺序去重;落点集合不同的互斥结果集并存时 requireSelect 为真;
     * 途中有条出线算不出来则整体判不准——返回 blockedReason,而不是伪装成「没有分支」。
     */
    static WorkflowNextNodes predict(BpmnModel model, String currentActivityId, Map<String, Object> variables) {
        Process process = model.getMainProcess();
        FlowElement current = process.getFlowElement(currentActivityId);
        if (!(current instanceof FlowNode node)) {
            return WorkflowNextNodes.of(List.of(), false);
        }
        Map<String, WorkflowNextNode> registry = new LinkedHashMap<>();
        Map<Integer, Set<String>> outcomes = new LinkedHashMap<>();
        int[] nextOutcome = {1};
        Deque<Pending> pending = new ArrayDeque<>();
        try {
            seed(pending, node, 0, variables, nextOutcome);
            while (!pending.isEmpty()) {
                Pending step = pending.poll();
                FlowElement target = process.getFlowElement(step.flow().getTargetRef());
                if (target == null) {
                    continue;
                }
                if (target instanceof UserTask || target instanceof EndEvent) {
                    registry.putIfAbsent(target.getId(), nodeOf(target));
                    outcomes.computeIfAbsent(step.outcome(), key -> new LinkedHashSet<>()).add(target.getId());
                    continue;
                }
                if (!(target instanceof FlowNode passThrough) || step.path().contains(target.getId())) {
                    continue;
                }
                Set<String> path = new HashSet<>(step.path());
                path.add(target.getId());
                seed(pending, passThrough, step.outcome(), variables, nextOutcome, path);
            }
        } catch (UnevaluableException e) {
            log.warn("分支条件无法求值,已按判不准处理: {}", e.getMessage());
            return WorkflowNextNodes.blocked(e.getMessage());
        }
        boolean requireSelect = outcomes.size() > 1
                && outcomes.values().stream().map(Set::copyOf).distinct().count() > 1;
        return WorkflowNextNodes.of(List.copyOf(registry.values()), requireSelect);
    }

    /** 起点出线:访问集从当前节点算起,防止回路把网关绕回来时无限展开 */
    private static void seed(Deque<Pending> pending, FlowNode from, int outcome,
                             Map<String, Object> variables, int[] nextOutcome) {
        Set<String> path = new HashSet<>();
        path.add(from.getId());
        seed(pending, from, outcome, variables, nextOutcome, path);
    }

    /**
     * 把一个节点将走的每条出线排队:排他网关的分支互斥(第一条沿用当前结果集,其余各占一个新的互斥
     * 结果集);其余节点(并行网关、隐式扇出的普通任务)的分支同时生成,整体沿用当前结果集编号。
     */
    private static void seed(Deque<Pending> pending, FlowNode from, int outcome,
                             Map<String, Object> variables, int[] nextOutcome, Set<String> path) {
        boolean exclusive = from instanceof ExclusiveGateway;
        List<SequenceFlow> branches = takeBranches(from, variables);
        for (int i = 0; i < branches.size(); i++) {
            boolean shared = !exclusive || i == 0;
            pending.add(new Pending(branches.get(i), shared ? outcome : nextOutcome[0]++, Set.copyOf(path)));
        }
    }

    /**
     * 取一个节点当前会走的出线集合,与引擎的取线规则同一条:
     * 并行网关全部放行(条件不参与);其余节点收「无条件线 + 条件为真的线」,一条都没有时回退默认线,
     * 连默认线都没有就是死路——返回空集,由上层汇总成「无节点可提交」。
     */
    private static List<SequenceFlow> takeBranches(FlowNode node, Map<String, Object> variables) {
        List<SequenceFlow> outgoing = node.getOutgoingFlows();
        if (node instanceof ParallelGateway) {
            return outgoing;
        }
        String defaultFlowId = node instanceof ExclusiveGateway gateway ? gateway.getDefaultFlow() : null;
        List<SequenceFlow> taken = new ArrayList<>();
        SequenceFlow defaultFlow = null;
        for (SequenceFlow flow : outgoing) {
            if (flow.getId().equals(defaultFlowId)) {
                defaultFlow = flow;
                continue;
            }
            String condition = flow.getConditionExpression();
            if (condition == null || condition.isBlank() || evaluate(flow, condition, variables)) {
                taken.add(flow);
            }
        }
        if (!taken.isEmpty()) {
            return taken;
        }
        return defaultFlow == null ? List.of() : List.of(defaultFlow);
    }

    private static WorkflowNextNode nodeOf(FlowElement element) {
        if (element instanceof EndEvent) {
            String name = element.getName();
            return new WorkflowNextNode(element.getId(),
                    name == null || name.isBlank() ? END_FALLBACK_NAME : name,
                    WorkflowNextNode.TYPE_END);
        }
        return new WorkflowNextNode(element.getId(), element.getName(), WorkflowNextNode.TYPE_USER_TASK);
    }

    /* ------------------------------ 条件求值 ------------------------------- */

    /**
     * 先解析成语法树(解析失败即越界语法),再按短路语义求值。
     * 任何一步算不出来都抛 UnevaluableException,由 predict 翻成点名拒绝。
     */
    private static boolean evaluate(SequenceFlow flow, String expression, Map<String, Object> variables) {
        Expr tree;
        try {
            tree = new Parser(unwrap(expression)).parse();
        } catch (RuntimeException e) {
            throw new UnevaluableException("连线 " + flow.getId() + " 的条件 " + expression
                    + " 不是平台支持的标量表达式(" + e.getMessage() + ")");
        }
        Object value;
        try {
            value = eval(tree, variables);
        } catch (UnevaluableException e) {
            throw new UnevaluableException("连线 " + flow.getId() + " 的条件 " + expression
                    + " 无法求值(" + e.getMessage() + ")");
        } catch (RuntimeException e) {
            throw new UnevaluableException("连线 " + flow.getId() + " 的条件 " + expression
                    + " 求值失败(" + e.getMessage() + ")");
        }
        return truthy(value);
    }

    /** conditionExpression 的文本形如 ${...};裸写法(旧定义)也照 UEL 语义整体求值 */
    private static String unwrap(String expression) {
        String text = expression.trim();
        if (text.startsWith("${") && text.endsWith("}")) {
            return text.substring(2, text.length() - 1);
        }
        return text;
    }

    /**
     * 按 JUEL 语义求值:与、或、三元处处短路,被跳过的半边不再解析变量。
     * 口径必须与引擎一致,否则「预测说能走、引擎走不通」和「预测拦下来、引擎本该放行」都会出现。
     */
    private static Object eval(Expr expr, Map<String, Object> variables) {
        if (expr instanceof Const constant) {
            return constant.value();
        }
        if (expr instanceof Var variable) {
            String name = variable.name();
            if (!variables.containsKey(name)) {
                throw new UnevaluableException("变量 " + name + " 在当前流程实例里不存在");
            }
            return variables.get(name);
        }
        if (expr instanceof Not not) {
            return !truthy(eval(not.operand(), variables));
        }
        // 与/或短路:被跳过的半边不再 eval,也就不再要求那一侧的变量存在
        if (expr instanceof And and) {
            return truthy(eval(and.left(), variables)) ? truthy(eval(and.right(), variables)) : Boolean.FALSE;
        }
        if (expr instanceof Or or) {
            return truthy(eval(or.left(), variables)) ? Boolean.TRUE : truthy(eval(or.right(), variables));
        }
        if (expr instanceof Compare compare) {
            return compareWith(compare.operator(), eval(compare.left(), variables), eval(compare.right(), variables));
        }
        if (expr instanceof Conditional conditional) {
            return truthy(eval(conditional.condition(), variables))
                    ? eval(conditional.whenTrue(), variables)
                    : eval(conditional.whenFalse(), variables);
        }
        throw new UnevaluableException("未知的表达式节点 " + expr.getClass().getSimpleName());
    }

    private static boolean compareWith(String operator, Object left, Object right) {
        return switch (operator) {
            case "==" -> equal(left, right);
            case "!=" -> !equal(left, right);
            case ">=" -> compare(left, right) >= 0;
            case "<=" -> compare(left, right) <= 0;
            case ">" -> compare(left, right) > 0;
            case "<" -> compare(left, right) < 0;
            default -> throw new UnevaluableException("不支持的比较运算符 " + operator);
        };
    }

    /** UEL 真值化:布尔直取,字符串按 Boolean.parseBoolean,数值非零为真,null 为假,其余为真 */
    private static boolean truthy(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            return Boolean.parseBoolean(text);
        }
        if (value instanceof Number number) {
            return number.doubleValue() != 0;
        }
        return true;
    }

    private static boolean equal(Object left, Object right) {
        if (left == null || right == null) {
            return left == right;
        }
        if (left instanceof Number && right instanceof Number) {
            return ((Number) left).doubleValue() == ((Number) right).doubleValue();
        }
        if (left instanceof Boolean || right instanceof Boolean) {
            return truthy(left) == truthy(right);
        }
        return left.equals(right);
    }

    /** 比较大小:数值按 double,字符串按字典序;无法归一的组合抛错(由 evaluate 点名成判不准) */
    private static int compare(Object left, Object right) {
        if (left instanceof Number && right instanceof Number) {
            return Double.compare(((Number) left).doubleValue(), ((Number) right).doubleValue());
        }
        if (left instanceof String && right instanceof String) {
            return ((String) left).compareTo((String) right);
        }
        if (left != null && right != null) {
            return Double.compare(Double.parseDouble(String.valueOf(left)),
                    Double.parseDouble(String.valueOf(right)));
        }
        throw new UnevaluableException("不支持的比较操作数 " + left + " / " + right);
    }

    /* ------------------------------ 语法树 ------------------------------- */

    /** 一条出线条件的最小语法树:字面量、变量、非、与、或、比较、三元 */
    private sealed interface Expr permits Const, Var, Not, And, Or, Compare, Conditional {
    }

    private record Const(Object value) implements Expr {
    }

    private record Var(String name) implements Expr {
    }

    private record Not(Expr operand) implements Expr {
    }

    private record And(Expr left, Expr right) implements Expr {
    }

    private record Or(Expr left, Expr right) implements Expr {
    }

    /** operator 取 == != >= <= > < 六种之一 */
    private record Compare(String operator, Expr left, Expr right) implements Expr {
    }

    private record Conditional(Expr condition, Expr whenTrue, Expr whenFalse) implements Expr {
    }

    /**
     * 白名单语法递归下降:${...} 内只允许 标识符/数字/字符串字面量/true/false/null、
     * 一元 !、比较(== != >= <= > < 与 eq ne gt ge lt le 单词形态)、&& ||(与 and or)、三元 ?:。
     * 方法调用、属性导航与括号一律抛错——出现即说明定义绕过了发布闸门,按「判不准」拒绝而非按不满足放过。
     * 只解析不求值:真值判定交给 eval,这样与/或的短路才由求值器说了算。
     */
    private static final class Parser {
        private final String text;
        private int cursor;

        Parser(String text) {
            this.text = text;
        }

        Expr parse() {
            Expr value = ternary();
            skipBlank();
            if (cursor < text.length()) {
                throw new IllegalStateException("表达式存在残留片段 " + text.substring(cursor));
            }
            return value;
        }

        private Expr ternary() {
            Expr condition = or();
            skipBlank();
            if (takeSymbol("?")) {
                Expr whenTrue = ternary();
                skipBlank();
                if (!takeSymbol(":")) {
                    throw new IllegalStateException("三元表达式缺少冒号");
                }
                return new Conditional(condition, whenTrue, ternary());
            }
            return condition;
        }

        private Expr or() {
            Expr left = and();
            while (true) {
                skipBlank();
                if (takeSymbol("||") || takeWord("or")) {
                    left = new Or(left, and());
                    continue;
                }
                return left;
            }
        }

        private Expr and() {
            Expr left = equality();
            while (true) {
                skipBlank();
                if (takeSymbol("&&") || takeWord("and")) {
                    left = new And(left, equality());
                    continue;
                }
                return left;
            }
        }

        private Expr equality() {
            Expr left = relational();
            while (true) {
                skipBlank();
                if (takeSymbol("==") || takeWord("eq")) {
                    left = new Compare("==", left, relational());
                } else if (takeSymbol("!=") || takeWord("ne")) {
                    left = new Compare("!=", left, relational());
                } else {
                    return left;
                }
            }
        }

        private Expr relational() {
            Expr left = unary();
            while (true) {
                skipBlank();
                if (takeSymbol(">=") || takeWord("ge")) {
                    left = new Compare(">=", left, unary());
                } else if (takeSymbol("<=") || takeWord("le")) {
                    left = new Compare("<=", left, unary());
                } else if (takeSymbol(">") || takeWord("gt")) {
                    left = new Compare(">", left, unary());
                } else if (takeSymbol("<") || takeWord("lt")) {
                    left = new Compare("<", left, unary());
                } else {
                    return left;
                }
            }
        }

        private Expr unary() {
            skipBlank();
            if (takeSymbol("!") || takeWord("not")) {
                return new Not(unary());
            }
            return primary();
        }

        private Expr primary() {
            skipBlank();
            if (cursor >= text.length()) {
                throw new IllegalStateException("表达式不完整");
            }
            char c = text.charAt(cursor);
            if (c == '\'' || c == '"') {
                return new Const(string(c));
            }
            if (Character.isDigit(c) || c == '-') {
                return new Const(number());
            }
            if (Character.isJavaIdentifierStart(c)) {
                return identifier();
            }
            throw new IllegalStateException("不支持的表达式字符 " + c);
        }

        private Object string(char quote) {
            int end = text.indexOf(quote, cursor + 1);
            if (end < 0) {
                throw new IllegalStateException("字符串缺少收尾引号");
            }
            String value = text.substring(cursor + 1, end);
            cursor = end + 1;
            return value;
        }

        private Object number() {
            int start = cursor;
            if (text.charAt(cursor) == '-') {
                cursor++;
            }
            while (cursor < text.length()
                    && (Character.isDigit(text.charAt(cursor)) || text.charAt(cursor) == '.')) {
                cursor++;
            }
            String raw = text.substring(start, cursor);
            return raw.contains(".") ? Double.valueOf(raw) : Long.valueOf(raw);
        }

        private Expr identifier() {
            int start = cursor;
            while (cursor < text.length() && Character.isJavaIdentifierPart(text.charAt(cursor))) {
                cursor++;
            }
            String name = text.substring(start, cursor);
            return switch (name) {
                case "true" -> new Const(Boolean.TRUE);
                case "false" -> new Const(Boolean.FALSE);
                case "null" -> new Const(null);
                default -> new Var(name);
            };
        }

        private void skipBlank() {
            while (cursor < text.length() && Character.isWhitespace(text.charAt(cursor))) {
                cursor++;
            }
        }

        /** 符号操作符:两个字符的必须先于其前缀单字符尝试(调用序已保证 >= 先于 >) */
        private boolean takeSymbol(String token) {
            skipBlank();
            if (!text.startsWith(token, cursor)) {
                return false;
            }
            cursor += token.length();
            return true;
        }

        /** 单词操作符(eq/ne/gt/ge/lt/le/and/or/not):前后必须是标识符边界,避免误吃 order 之类 */
        private boolean takeWord(String word) {
            skipBlank();
            int after = cursor + word.length();
            if (!text.regionMatches(cursor, word, 0, word.length())
                    || (cursor > 0 && Character.isJavaIdentifierPart(text.charAt(cursor - 1)))
                    || (after < text.length() && Character.isJavaIdentifierPart(text.charAt(after)))) {
                return false;
            }
            cursor = after;
            return true;
        }
    }
}
