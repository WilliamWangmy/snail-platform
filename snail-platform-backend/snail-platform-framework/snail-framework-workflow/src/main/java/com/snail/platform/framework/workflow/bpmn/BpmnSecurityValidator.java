package com.snail.platform.framework.workflow.bpmn;

import com.snail.platform.framework.core.exception.BizException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * 职责:BPMN 发布前的安全闸门——非法流程定义在进引擎之前一律拒绝(方案 §5)。
 * 上游:WorkflowEngineGateway 的部署动作;下游:Flowable 的 BpmnParse。
 * 口径:BPMN 是可执行代码,发布权限等同代码部署权限。因此本校验器不是"格式检查",而是能力裁剪:
 * v1 只交人工审批所需的最小元素集,任何能触达服务器、其它租户或外部网络的构造都直接拒绝——
 * scriptTask/serviceTask/监听器/委托 Bean 是 RCE,httpTask/mailTask 是 SSRF 与数据外带,
 * callActivity 是跨租户跳转,`${bean.method()}` 是绕开以上所有裁剪的后门。
 * 解析姿势:自建 DocumentBuilderFactory 并禁 DOCTYPE,不依赖引擎的 enable-safe-xml(那只是兜底,不是闸门)。
 * 演进:元素/属性白名单是常量,后续逐项开白(定时边界事件、子流程、会签)只改这里,不改调用方。
 */
@Component
public class BpmnSecurityValidator {

    /**
     * XML 体积上限:设计器产出的审批流程远小于此,超限视为攻击或误用。
     * 公开是给业务侧存的草稿用同一把尺——草稿与发布的体积口径必须一致,否则
     * "存得进去、发不出来"会变成一个只能靠猜的错;两处各自写一遍数字才是问题。
     */
    public static final int MAX_XML_BYTES = 2 * 1024 * 1024;

    /** 元素节点上限:防"超多节点"把解析与部署拖慢 */
    private static final int MAX_ELEMENTS = 200;

    /** BPMN 2.0 模型命名空间,可执行元素都在这儿 */
    private static final String BPMN_MODEL_NS = "http://www.omg.org/spec/BPMN/20100524/MODEL";

    /** Flowable 扩展命名空间:只准出现登记过的属性,元素级扩展(监听器等)一律拒绝 */
    private static final String FLOWABLE_NS = "http://flowable.org/bpmn";

    /** 声明性命名空间:XMLSchema 实例标记(xsi:type)与设计器写法,不驱动执行 */
    private static final Set<String> DECLARATIVE_NAMESPACES = Set.of(
            XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI,
            XMLConstants.XML_NS_URI);

    /** 纯展示命名空间(图形信息),不驱动执行,元素与属性整体放行 */
    private static final Set<String> DISPLAY_NAMESPACES = Set.of(
            "http://www.omg.org/spec/BPMN/20100524/DI",
            "http://www.omg.org/DD",
            "http://www.omg.org/spec/DD/20100524/DC",
            "http://www.omg.org/spec/DD/20100524/DI");

    /** v1 可执行元素白名单:容器 + 人工审批所需节点 + 连线条件 + 会签(多实例) + 设计器写出的流转引用 */
    private static final Set<String> ALLOWED_ELEMENTS = Set.of(
            "definitions", "process",
            "startEvent", "endEvent", "userTask",
            "exclusiveGateway", "parallelGateway", "sequenceFlow",
            "multiInstanceLoopCharacteristics", "completionCondition",
            "conditionExpression", "incoming", "outgoing");

    /** 流转图的节点元素:连线靠 sourceRef/targetRef 指向这些 id,结构校验只在这张图上走 */
    private static final Set<String> NODE_TAGS = Set.of(
            "startEvent", "endEvent", "userTask", "exclusiveGateway", "parallelGateway");

    /**
     * 允许出现在模型元素上的无命名空间属性。
     * 刻意不含 expressionLanguage 与 typeLanguage:BPMN 规范允许用它们把求值语言切向
     * classpath 上的其它脚本引擎(如 Groovy/JUEL 实现),一旦放行,表达式字符白名单
     * 裁剪的对象就不再是平台认定的那门语言——裁剪被整体架空,故一并禁止。
     * default(排他网关的兜底分支)放行但有结构校验,见 requireDefaultFlowConsistent。
     */
    private static final Set<String> ALLOWED_ATTRIBUTES = Set.of(
            "id", "name", "sourceRef", "targetRef", "isExecutable",
            "targetNamespace", "namespace",
            "loopCharacteristics", "isSequential", "default");

    /**
     * 允许的 Flowable 扩展属性:审批人绑定(单人/候选/抢签/会签)与面板业务标注。
     * 与前端 USER_TASK_FLOWABLE_ATTRS 一字不差(设计器是唯一合法生产方);
     * bind Bean 类(delegateExpression/class/formKey)依然拒绝,表达式值仍过标量字符白名单。
     * notifyType/ccUsers/ccGroups/actionButtons 由运行端 WorkflowNotifyService 消费(到达提醒/抄送/按钮)。
     */
    private static final Set<String> ALLOWED_FLOWABLE_ATTRIBUTES = Set.of(
            "assignee", "candidateGroups", "candidateUsers",
            "collection", "elementVariable",
            "actionButtons", "notifyType", "ccUsers", "ccGroups");

    /** 流程标识形态:与平台 model_key 口径一致,小写字母开头 */
    private static final Pattern PROCESS_ID_PATTERN = Pattern.compile("[a-z][A-Za-z0-9_]{0,63}");

    /**
     * 表达式里允许出现的字符:标识符、空白与标量运算符。
     * 刻意不含 . ( ) [ ] , # @ ——这一条同时禁掉属性导航、方法调用、类型引用与参数传递,
     * ${bean.method()}、${execution.getVariable('x')}、${T(java.lang.Runtime)} 全部落网。
     * # 另有前置硬拒:字符白名单只管 ${...} 内部,`#{...}` 整段裸着穿不进白名单,见 requireScalarExpression。
     */
    private static final String EXPRESSION_OPERATORS = "+-*/%<>=!&|~?:'\"";

    /**
     * 校验一份 BPMN XML 是否允许部署;任一条不过即 BizException.badRequest。
     * 文案点名被拒的元素或属性,设计器与前端可直接定位到配错的那一处。
     * 返回流程标识(process id),发布方据此核对"模型 key 与定义 key 是否一致"。
     */
    public String validate(String xml) {
        if (xml == null || xml.isBlank()) {
            throw BizException.badRequest("流程定义为空");
        }
        if (xml.getBytes(StandardCharsets.UTF_8).length > MAX_XML_BYTES) {
            throw BizException.badRequest("流程定义体积超过 2MB");
        }
        Element root = parse(xml).getDocumentElement();
        if (!BPMN_MODEL_NS.equals(root.getNamespaceURI()) || !"definitions".equals(root.getLocalName())) {
            throw BizException.badRequest("根元素必须是 BPMN definitions");
        }

        List<Element> elements = collectElements(root);
        if (elements.size() > MAX_ELEMENTS) {
            throw BizException.badRequest("流程节点数超过上限 " + MAX_ELEMENTS);
        }
        Shape shape = inspectShape(elements);
        requireExecutableShape(shape);
        for (Element element : elements) {
            checkElement(element);
            checkAttributes(element);
            checkExpressions(element);
        }
        requireDefaultFlowConsistent(elements);
        FlowGraph graph = buildFlowGraph(elements);
        requireParallelShapeConsistent(graph);
        requireExplicitConcurrency(graph);
        requireExclusiveGatewayNeedsBranching(graph);
        if (!PROCESS_ID_PATTERN.matcher(shape.processKey).matches()) {
            throw BizException.badRequest("流程标识不合法(小写字母开头,仅字母数字下划线):" + shape.processKey);
        }
        return shape.processKey;
    }

    /** 自建硬化解析器:禁 DOCTYPE、禁外部实体、关 XInclude、不展开实体引用 */
    private Document parse(String xml) {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        try {
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            return builder.parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("BPMN 安全解析器不可用", e);
        } catch (SAXException e) {
            throw BizException.badRequest("流程定义 XML 不合法,或含有被禁止的 DOCTYPE/外部实体:" + e.getMessage());
        } catch (IOException e) {
            throw BizException.badRequest("流程定义 XML 读取失败");
        }
    }

    /** 迭代式收集全部元素(不用 XPath 与递归,免栈溢出与命名空间前缀坑) */
    private List<Element> collectElements(Element root) {
        List<Element> elements = new ArrayList<>();
        Deque<Node> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            Node node = pending.pop();
            if (node.getNodeType() == Node.ELEMENT_NODE) {
                elements.add((Element) node);
            }
            for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
                pending.push(child);
            }
        }
        return elements;
    }

    /** 统计流程骨架:process 唯一、startEvent 唯一、至少一个 endEvent 与一个 userTask */
    private Shape inspectShape(List<Element> elements) {
        Shape shape = new Shape();
        for (Element element : elements) {
            if (!BPMN_MODEL_NS.equals(element.getNamespaceURI())) {
                continue;
            }
            switch (element.getLocalName()) {
                case "process" -> {
                    if (shape.processKey != null) {
                        throw BizException.badRequest("一份定义只允许一个 process");
                    }
                    shape.processKey = element.getAttribute("id");
                }
                case "startEvent" -> shape.startEvents++;
                case "endEvent" -> shape.endEvents++;
                case "userTask" -> shape.userTasks++;
                default -> {
                }
            }
        }
        return shape;
    }

    /** 结构闸门:一个开始、至少一个结束、至少一个人工任务 */
    private void requireExecutableShape(Shape shape) {
        if (shape.startEvents != 1) {
            throw BizException.badRequest("流程必须且只能有一个开始事件,当前 " + shape.startEvents + " 个");
        }
        if (shape.endEvents < 1) {
            throw BizException.badRequest("流程缺少结束事件");
        }
        if (shape.userTasks < 1) {
            throw BizException.badRequest("v1 只开放人工审批流程,至少需要一个用户任务");
        }
    }

    /**
     * 默认分支的结构校验:设计器「设为源节点默认分支」写出的就是网关上的 default 属性。
     * 只放行挂在排他网关上的 default,且它必须指向本网关的一条无条件出线——引擎的兜底语义是
     * 「其它出线一条都不走时才走它」,条件挂上去就成永远走不到的死条件,指向别的网关或不存在的线
     * 更是让兜底落空,运行期直接以「网关没有可走的出线」报错。放行进引擎再撞见,不如发布时就拦下。
     */
    private void requireDefaultFlowConsistent(List<Element> elements) {
        Map<String, Element> flows = new LinkedHashMap<>();
        for (Element element : elements) {
            if (BPMN_MODEL_NS.equals(element.getNamespaceURI())
                    && "sequenceFlow".equals(element.getLocalName())) {
                flows.putIfAbsent(element.getAttribute("id"), element);
            }
        }
        for (Element element : elements) {
            if (!BPMN_MODEL_NS.equals(element.getNamespaceURI())) {
                continue;
            }
            String defaultFlowId = element.getAttribute("default");
            if (defaultFlowId == null || defaultFlowId.isBlank()) {
                continue;
            }
            String nodeId = element.getAttribute("id");
            if (!"exclusiveGateway".equals(element.getLocalName())) {
                throw BizException.badRequest("默认分支只能挂在排他网关上,当前挂在 "
                        + element.getLocalName() + "(" + nodeId + ")");
            }
            Element flow = flows.get(defaultFlowId);
            if (flow == null) {
                throw BizException.badRequest("排他网关 " + nodeId + " 的默认分支 " + defaultFlowId + " 不存在");
            }
            if (!nodeId.equals(flow.getAttribute("sourceRef"))) {
                throw BizException.badRequest("默认分支 " + defaultFlowId + " 不是排他网关 "
                        + nodeId + " 的出线");
            }
            if (hasCondition(flow)) {
                throw BizException.badRequest("默认分支 " + defaultFlowId + " 不能再带条件:兜底的语义是无条件");
            }
        }
    }

    /**
     * 流转图:结构校验的公共底座。节点表 + 每个节点的入线与出线,一次建好给各条规则复用,
     * 免得同一个图在几处各拼一遍、拼法还不完全一样。
     * 连线缺 sourceRef/targetRef 在这里就拒——所有结构规则都靠这两端定位,缺了只能往下蒙。
     */
    private record FlowGraph(Map<String, Element> nodes,
                             Map<String, List<Element>> outgoing,
                             Map<String, List<Element>> incoming) {
    }

    private FlowGraph buildFlowGraph(List<Element> elements) {
        Map<String, Element> nodes = new LinkedHashMap<>();
        Map<String, List<Element>> outgoing = new LinkedHashMap<>();
        Map<String, List<Element>> incoming = new LinkedHashMap<>();
        for (Element element : elements) {
            if (!BPMN_MODEL_NS.equals(element.getNamespaceURI())) {
                continue;
            }
            if ("sequenceFlow".equals(element.getLocalName())) {
                String from = element.getAttribute("sourceRef");
                String to = element.getAttribute("targetRef");
                if (from.isBlank() || to.isBlank()) {
                    throw BizException.badRequest("连线 " + element.getAttribute("id")
                            + " 缺少 sourceRef 或 targetRef");
                }
                outgoing.computeIfAbsent(from, key -> new ArrayList<>()).add(element);
                incoming.computeIfAbsent(to, key -> new ArrayList<>()).add(element);
            } else if (NODE_TAGS.contains(element.getLocalName())) {
                nodes.putIfAbsent(element.getAttribute("id"), element);
            }
        }
        return new FlowGraph(nodes, outgoing, incoming);
    }

    /**
     * 并发只能由并行网关表达:非网关节点自己拉两条出线是「隐式扇出」——看着像会审或分支,
     * 引擎的实际行为是不管条件把每条出线都走一遍,同时生成多张互不等待的待办。
     * 实测形状(李四→王五/赵六):王五办完赵六还在办,下游却已经开始收单,而等待提示与整单驳回
     * 两处判定都只认并行网关,这条路上一个都不触发——承诺直接落空。
     * <p>
     * 这里只管扇出,不管汇合。少一个 token 才是重复待办的成因,而 token 只会变多不会在汇合处凭空出现:
     * 同一个排他网关的多条出线打进同一节点、两条支线共用同一个结束事件、驳回线绕回上游审批节点,
     * 全程都只有一个 token 在走,拦下来只会误伤这些常规画法。真正会同时到齐的多支线汇合(并行支路中途
     * 共用同一个节点)由 requireParallelShapeConsistent 的支路口径负责,那里能分辨得出来。
     */
    private void requireExplicitConcurrency(FlowGraph graph) {
        for (Map.Entry<String, List<Element>> entry : graph.outgoing().entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }
            Element node = graph.nodes().get(entry.getKey());
            // 悬空的 sourceRef 由支路行走与引擎各自点名;网关的分叉是它自己的语义,不算隐式并发
            if (node == null || isGateway(node)) {
                continue;
            }
            throw BizException.badRequest("节点 " + label(node) + " 直接引出 " + entry.getValue().size()
                    + " 条线,这是隐式并行:引擎会同时走掉每条线、生成多张互不等待的待办,连线上的条件在这里没有判定意义。"
                    + "要按条件二选一,请在它后面接一个排他网关;要同时交给多人审批并等所有人办完,"
                    + "请接并行网关扇出,并在末端用同一个并行网关汇聚");
        }
    }

    /**
     * 排他网关只有一个去向时不许带条件:引擎压根不做判定(它只在两条以上出线里挑第一条算真的),
     * 结果是「这条线能不能走」变成了一个永远没人问的条件。放行进引擎就在部署期抛
     * flowable-exclusive-gateway-condition-not-allowed-on-single-seq-flow,一屏英文报错砸给发布人。
     */
    private void requireExclusiveGatewayNeedsBranching(FlowGraph graph) {
        for (Map.Entry<String, List<Element>> entry : graph.outgoing().entrySet()) {
            if (entry.getValue().size() != 1) {
                continue;
            }
            Element node = graph.nodes().get(entry.getKey());
            if (node == null || !"exclusiveGateway".equals(node.getLocalName())) {
                continue;
            }
            Element flow = entry.getValue().get(0);
            if (!hasCondition(flow)) {
                continue;
            }
            throw BizException.badRequest("排他网关 " + label(node) + " 只有一条出线却带了条件:"
                    + "网关要在两条以上出线里挑,唯一出线不会被判定,这个条件毫无作用。"
                    + "要么去掉这条线的条件(无条件直连),要么把另一个去向也画出来再接条件");
        }
    }

    /** 只有网关的入/出线数才承载它自己的语义;非网关节点自己拉多条出线就是隐式并发 */
    private static boolean isGateway(Element node) {
        if (node == null) {
            return false;
        }
        String tag = node.getLocalName();
        return "exclusiveGateway".equals(tag) || "parallelGateway".equals(tag);
    }

    /** 报错文案里的节点指代:设计器给了名字就带名字,没给只报 id */
    private static String label(Element node) {
        String name = node.getAttribute("name");
        return name.isBlank() ? node.getAttribute("id") : name + "(" + node.getAttribute("id") + ")";
    }

    /**
     * 并行网关的结构闸门。「所有审批人都办完才进下一步」是平台对并行会审的承诺,而这份承诺完全押在
     * 「扇出的每条支路都被同一个汇聚网关收口」上。支路里只要允许分叉、条件线、排他网关或直达结束事件,
     * 支线上的一次驳回就会把另一条支路的 token 永远晾在汇聚口——实测产出一批「实例 RUNNING、
     * 没有任何待办、waiting 为空」的僵尸单,谁也办不了,只能管理员撤回。
     * 所以并行区间内只交一条形状:若干个用户任务用无条件连线串成一支,末端接汇聚网关。
     * 分支判断请画在扇出之前或汇聚之后,那里网关的语义是完整的。
     */
    private void requireParallelShapeConsistent(FlowGraph graph) {
        Map<String, Element> nodes = graph.nodes();
        Map<String, List<Element>> outgoing = graph.outgoing();
        Map<String, List<Element>> incoming = graph.incoming();

        Set<String> joins = new LinkedHashSet<>();
        Set<String> reachedJoins = new LinkedHashSet<>();
        for (Element gateway : nodes.values()) {
            if (!"parallelGateway".equals(gateway.getLocalName())) {
                continue;
            }
            String id = gateway.getAttribute("id");
            int inCount = incoming.getOrDefault(id, List.of()).size();
            int outCount = outgoing.getOrDefault(id, List.of()).size();
            if (inCount >= 2 && outCount >= 2) {
                throw BizException.badRequest("并行网关 " + id + " 同时是扇出与汇聚(入线 " + inCount
                        + " 条、出线 " + outCount + " 条),v1 不支持嵌套并行,请拆成两个并行网关");
            }
            if (inCount >= 2) {
                if (outCount != 1) {
                    throw BizException.badRequest("汇聚网关 " + id + " 收口后必须只有一条出线,当前 "
                            + outCount + " 条");
                }
                joins.add(id);
                continue;
            }
            if (outCount < 2) {
                // 一进一出的并行网关只是过路点,不产生并发 token,不进本口径
                continue;
            }
            Set<String> walked = new LinkedHashSet<>();
            for (Element branch : outgoing.get(id)) {
                reachedJoins.add(requireBranchReachesJoin(id, branch, nodes, outgoing, incoming, walked));
            }
        }
        for (String join : joins) {
            if (!reachedJoins.contains(join)) {
                throw BizException.badRequest("汇聚网关 " + join + " 没有对应的并行扇出:它等不到任何支路");
            }
        }
    }

    /**
     * 从扇出网关的一条支线出发,沿唯一无条件出线前进,必须且只能停在一个汇聚网关上;返回汇聚网关 id。
     * 中途任何一种"支路自己跑了/走散了"的形状都在此拦下,文案点名支线首节点,设计器能直接定位。
     * walked 是本次扇出各条支线已走过的节点集合(汇聚网关不算,它是唯一允许共用的终点):
     * 两条支线在半路汇进同一个审批框,就是「每来一个 token 再执行一次」的隐式汇聚,同一节点两张待办,
     * 汇聚该等几个人也数不清了。并行区间的汇合只允许发生在汇聚网关上。
     */
    private String requireBranchReachesJoin(String splitId, Element branch, Map<String, Element> nodes,
                                            Map<String, List<Element>> outgoing,
                                            Map<String, List<Element>> incoming,
                                            Set<String> walked) {
        String branchId = branch.getAttribute("targetRef");
        String viaFlowId = branch.getAttribute("id");
        Set<String> visited = new LinkedHashSet<>();
        visited.add(splitId);
        Element current = nodes.get(branchId);
        while (true) {
            if (current == null) {
                throw BizException.badRequest("并行网关 " + splitId + " 的支路 " + branchId + " 上,连线 "
                        + viaFlowId + " 指向了不存在的节点 " + branchId);
            }
            String id = current.getAttribute("id");
            if (!visited.add(id)) {
                throw BizException.badRequest("并行网关 " + splitId + " 的支路 " + branchId
                        + " 绕回节点 " + id + ",并行支路不允许成环");
            }
            String tag = current.getLocalName();
            if ("parallelGateway".equals(tag)) {
                int inCount = incoming.getOrDefault(id, List.of()).size();
                if (inCount >= 2) {
                    return id;
                }
                throw BizException.badRequest("并行支路 " + branchId + " 上的并行网关 " + id
                        + " 入线只有 " + inCount + " 条,不是汇聚网关");
            }
            if ("exclusiveGateway".equals(tag)) {
                throw BizException.badRequest("并行支路 " + branchId + " 内不允许排他网关 " + id
                        + ":并行区间只做同质会审,分支判断请画在扇出之前或汇聚之后");
            }
            if ("endEvent".equals(tag)) {
                throw BizException.badRequest("并行支路 " + branchId + " 直达结束事件,没有汇聚网关收口:"
                        + "汇聚会永远等不到这条支路");
            }
            if (!walked.add(id)) {
                throw BizException.badRequest("并行网关 " + splitId + " 的支线 " + branchId
                        + " 与另一条支线共用节点 " + label(current) + ":两条支线先后走到它,它会被执行两次、"
                        + "生成两张相同待办。每条支线请走自己的节点,末端各用一条线接同一个并行网关汇聚");
            }
            List<Element> flows = outgoing.getOrDefault(id, List.of());
            if (flows.size() != 1) {
                throw BizException.badRequest("并行支路 " + branchId + " 内的节点 " + id
                        + " 必须有且只有一条出线,当前 " + flows.size() + " 条");
            }
            Element flow = flows.get(0);
            if (hasCondition(flow)) {
                throw BizException.badRequest("并行支路 " + branchId + " 内的连线 "
                        + flow.getAttribute("id") + " 不允许带条件:并行区间每条支线都会走,条件在这里没有判定意义");
            }
            viaFlowId = flow.getAttribute("id");
            branchId = flow.getAttribute("targetRef");
            current = nodes.get(branchId);
        }
    }

    /** 连线是否带条件-expression(子元素 conditionExpression 有正文) */
    private static boolean hasCondition(Element flow) {
        for (Node child = flow.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.ELEMENT_NODE
                    && "conditionExpression".equals(child.getLocalName())
                    && !child.getTextContent().isBlank()) {
                return true;
            }
        }
        return false;
    }

    /** 元素级裁剪:展示与声明命名空间放行,模型命名空间只认白名单,其余命名空间元素直接拒 */
    private void checkElement(Element element) {
        String namespace = element.getNamespaceURI();
        if (namespace == null || namespace.isEmpty()) {
            throw BizException.badRequest("元素缺少命名空间:" + element.getNodeName());
        }
        if (DISPLAY_NAMESPACES.contains(namespace)) {
            return;
        }
        if (!BPMN_MODEL_NS.equals(namespace)) {
            throw BizException.badRequest("不接受的扩展元素:" + element.getNodeName());
        }
        if (!ALLOWED_ELEMENTS.contains(element.getLocalName())) {
            throw BizException.badRequest("流程元素不在 v1 白名单内:" + element.getLocalName());
        }
    }

    /** 属性级裁剪:模型元素只认结构属性,Flowable 扩展只认审批人绑定 */
    private void checkAttributes(Element element) {
        if (DISPLAY_NAMESPACES.contains(element.getNamespaceURI())) {
            return;
        }
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            String namespace = attribute.getNamespaceURI();
            // xmlns 与 xmlns:前缀是命名空间声明,DOM 里以属性形态出现,不是设计者写进去的业务属性
            if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(namespace)
                    || XMLConstants.XMLNS_ATTRIBUTE.equals(attribute.getNodeName())) {
                continue;
            }
            if (namespace != null && DECLARATIVE_NAMESPACES.contains(namespace)) {
                continue;
            }
            if (namespace != null && !FLOWABLE_NS.equals(namespace)) {
                throw BizException.badRequest("不接受的扩展属性:" + attribute.getNodeName());
            }
            if (FLOWABLE_NS.equals(namespace)) {
                if (!ALLOWED_FLOWABLE_ATTRIBUTES.contains(attribute.getLocalName())) {
                    throw BizException.badRequest("Flowable 扩展属性不在白名单内:" + attribute.getNodeName());
                }
            } else if (!ALLOWED_ATTRIBUTES.contains(attribute.getNodeName())) {
                throw BizException.badRequest("属性不在白名单内:" + attribute.getNodeName());
            }
        }
    }

    /**
     * 表达式裁剪:属性与元素文本里的 ${...} 都只准读标量变量。
     * conditionExpression 与 completionCondition(会签通过条件)是唯二的例外处理对象——
     * 两者整段文本都是 UEL 求值入口,见 requireScalarCondition 的注释。
     */
    private void checkExpressions(Element element) {
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            requireScalarExpression(attributes.item(i).getNodeValue());
        }
        String text = element.getTextContent();
        if (text == null || text.isBlank()) {
            return;
        }
        if (BPMN_MODEL_NS.equals(element.getNamespaceURI())
                && ("conditionExpression".equals(element.getLocalName())
                        || "completionCondition".equals(element.getLocalName()))) {
            requireScalarCondition(text.trim());
        } else if (text.contains("${") || text.contains("#{")) {
            requireScalarExpression(text);
        }
    }

    private void requireScalarExpression(String value) {
        // 字符白名单里没有 #,但本函数只裁 ${...} 内部的字符,`#{...}` 整段是裸着穿过去的——
        // 而 #{...} 在 Flowable 里是 deferred expression,求值后会再走一次 EL,能调 bean 与方法。
        // 所以在扫描之前先无条件拒掉,一处收口覆盖 assignee/candidateUsers/candidateGroups/collection 等全部属性面。
        if (value.contains("#{")) {
            throw BizException.badRequest("表达式不允许 #{} 形态的 UEL(可调用方法或访问 bean):" + value);
        }
        int cursor = 0;
        while ((cursor = value.indexOf("${", cursor)) >= 0) {
            int end = value.indexOf('}', cursor);
            if (end < 0) {
                throw BizException.badRequest("表达式缺少闭合括号:" + value);
            }
            String body = value.substring(cursor + 2, end);
            for (char c : body.toCharArray()) {
                if (!Character.isLetterOrDigit(c) && c != '_' && c != ' '
                        && EXPRESSION_OPERATORS.indexOf(c) < 0) {
                    throw BizException.badRequest("表达式只允许读取标量变量,不允许方法调用或属性导航:${" + body + "}");
                }
            }
            cursor = end + 1;
        }
    }

    /**
     * conditionExpression 与 completionCondition 的整段文本是 JUEL 求值入口,而 JUEL 解析裸表达式
     * 并不需要 ${} 包裹——只按"出现 ${ 才裁剪"会让 execution.getProcessEngineConfiguration() 这类裸方法调用
     * 整段绕过字符白名单。因此条件表达式必须整体是一副 ${...},再进标量字符白名单。
     * "整体"要数到第一个右括号:只看首尾的话 `${1}#{evil}`、`${x}${y}` 都算合规,
     * 后面的第二副括号根本没人裁——它才是 ${ 之外的第二个绕过口。
     */
    private void requireScalarCondition(String text) {
        if (!text.startsWith("${") || text.indexOf('}', 2) != text.length() - 1) {
            throw BizException.badRequest("条件表达式必须整体形如 ${...},只允许读取标量变量:" + text);
        }
        requireScalarExpression(text);
    }

    /** 流程骨架计数,供结构性验收使用 */
    private static final class Shape {
        /** 流程标识(process id),即发布后的定义 key */
        private String processKey;
        /** 开始事件个数 */
        private int startEvents;
        /** 结束事件个数 */
        private int endEvents;
        /** 用户任务个数 */
        private int userTasks;
    }
}
