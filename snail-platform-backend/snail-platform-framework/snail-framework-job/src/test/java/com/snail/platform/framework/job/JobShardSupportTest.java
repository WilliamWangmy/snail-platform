package com.snail.platform.framework.job;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JobShardSupport 的降级语义:非 xxl 上下文必须按"单分片"处理,
 * 这是"handler 代码调度中心与本地两条链路行为一致"契约的锚点。
 */
class JobShardSupportTest {

    @Test
    void outsideXxlContextFallsBackToSingleShard() {
        assertThat(JobShardSupport.inXxlContext()).isFalse();
        assertThat(JobShardSupport.shardIndex()).isZero();
        assertThat(JobShardSupport.shardTotal()).isEqualTo(1);
        // 单分片下所有序号都归本分片,本地直调不丢数据
        assertThat(JobShardSupport.belongsToShard(0)).isTrue();
        assertThat(JobShardSupport.belongsToShard(7)).isTrue();
        assertThat(JobShardSupport.belongsToShard(Long.MAX_VALUE)).isTrue();
    }
}
