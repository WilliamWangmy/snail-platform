package com.snail.platform.framework.job;

import com.xxl.job.core.context.XxlJobContext;
import com.xxl.job.core.context.XxlJobHelper;

/**
 * 职责:分片广播的统一入口——把 xxl-job 的分片上下文翻译成与引擎无关的语义,
 * 业务侧经这里取分片信息,不直接 import xxl-job API(该依赖收敛在本模块)。
 * 上游:调度中心"分片广播"路由下的 @XxlJob handler;下游:XxlJobHelper、XxlJobContext。
 * 口径:非 xxl 上下文(本地直调/单机运行)按"单分片"处理:shardIndex=0、shardTotal=1,
 * handler 代码在调度中心与本地两条链路下行为一致,不写 if(xxl) 分叉。
 */
public final class JobShardSupport {

    private JobShardSupport() {
    }

    /** 当前分片序号,从 0 起;非 xxl 上下文恒为 0 */
    public static int shardIndex() {
        return Math.max(XxlJobHelper.getShardIndex(), 0);
    }

    /** 分片总数;非 xxl 上下文恒为 1(0 表示无分片语义,统一翻成单分片) */
    public static int shardTotal() {
        int total = XxlJobHelper.getShardTotal();
        return total > 0 ? total : 1;
    }

    /**
     * 单实例分片内不切批,数据面切分交给业务查询条件(按 id 取模/范围)。
     * 这里只提供"全局序号是否归本分片"的判定:序号对分片总数取模等于本分片序号。
     */
    public static boolean belongsToShard(long sequence) {
        return sequence % shardTotal() == shardIndex();
    }

    /** 当前是否处于 xxl-job 调度上下文(本地直调/单测为 false) */
    public static boolean inXxlContext() {
        return XxlJobContext.getXxlJobContext() != null;
    }
}
