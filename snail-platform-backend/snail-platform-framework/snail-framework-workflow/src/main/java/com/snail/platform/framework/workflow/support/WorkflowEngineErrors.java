package com.snail.platform.framework.workflow.support;

import com.snail.platform.framework.core.exception.BizException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableIllegalArgumentException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;

/**
 * 职责:引擎异常到平台业务码的唯一映射处——网关每个动作都包在本类里执行。
 * 上游:WorkflowEngineGateway;下游:GlobalExceptionHandler(只认识 BizException 与未预期异常)。
 * 口径:引擎异常类不得越过 framework-workflow 这道边界(方案 §2:业务面不认识 Flowable)。
 * 分类:对象不存在/参数非法是调用方的错,翻 400 给前端可读文案;其余 FlowableException 是引擎自身故障,
 * 归为未预期异常走 500 并留原始 cause 供日志定位,不拿引擎英文文案直接回给使用者。
 * 唯一的例外是部署(supplyDeploy):对着自己写的那份 XML 报错,报错的就是上传的管理员本人,
 * 引擎的具体抱怨(哪个元素、哪个属性、哪个顺序)是唯一定位手段,换成「系统繁忙」等于让人对着黑盒猜。
 */
public final class WorkflowEngineErrors {

    /** 回显给前端的引擎文案长度上限:够写清一个元素级错误,又不至于把整段堆栈灌进提示框 */
    private static final int MAX_ECHO_LENGTH = 300;

    private WorkflowEngineErrors() {
    }

    /** 包一层执行有返回值的引擎调用 */
    public static <T> T supply(String action, Supplier<T> body) {
        try {
            return body.get();
        } catch (RuntimeException e) {
            throw translate(action, e);
        }
    }

    /** 包一层执行无返回值的引擎调用 */
    public static void run(String action, Runnable body) {
        supply(action, () -> {
            body.run();
            return null;
        });
    }

    /** 部署动作专用:引擎因定义内容报错时翻成 400 并带上压缩后的原因,让发布方自己看得懂 */
    public static <T> T supplyDeploy(String action, Supplier<T> body) {
        try {
            return body.get();
        } catch (RuntimeException e) {
            if (e instanceof FlowableException) {
                throw BizException.badRequest(action + "失败:" + briefCause(e));
            }
            throw translate(action, e);
        }
    }

    /** BizException 直通:网关自己的闸门(租户、办理人、变量)已经给过可读文案,不再二次包装 */
    private static RuntimeException translate(String action, RuntimeException e) {
        if (e instanceof BizException) {
            return e;
        }
        if (e instanceof FlowableObjectNotFoundException) {
            return BizException.badRequest(action + "失败:目标流程对象不存在或已被办理");
        }
        if (e instanceof FlowableIllegalArgumentException) {
            return BizException.badRequest(action + "失败:流程参数不合法");
        }
        if (e instanceof FlowableException) {
            return new IllegalStateException("流程引擎执行异常:" + action, e);
        }
        return e;
    }

    /**
     * 引擎的原因常包在两三层以外,最外层只会说「解析失败」——自外向内收集去重后的短语拼起来,
     * 换行与连续空白压成单空格(错误文案里常夹着 XML 片段与换行),总长有上限。
     */
    private static String briefCause(Throwable error) {
        List<String> messages = new ArrayList<>();
        Throwable current = error;
        for (int depth = 0; current != null && depth < 5 && messages.size() < 3; depth++, current = current.getCause()) {
            String message = current.getMessage();
            if (message == null || message.isBlank()) {
                continue;
            }
            String flattened = message.replaceAll("\\s+", " ").trim();
            if (!messages.contains(flattened)) {
                messages.add(flattened);
            }
        }
        String text = String.join(";", messages);
        if (text.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return text.length() <= MAX_ECHO_LENGTH ? text : text.substring(0, MAX_ECHO_LENGTH) + "...";
    }
}
