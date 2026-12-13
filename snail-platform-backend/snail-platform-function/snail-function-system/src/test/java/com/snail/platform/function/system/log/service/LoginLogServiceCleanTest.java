package com.snail.platform.function.system.log.service;

import com.baomidou.mybatisplus.annotation.TableName;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.system.log.entity.SysLoginLog;
import com.snail.platform.function.system.log.mapper.SysLoginLogMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LoginLogService.cleanBefore(定时清理入口):三档白名单拒绝乱传、
 * 分批删除循环凑整续删,这两个口径是 job 与管理端共用删除逻辑的契约。
 * Mapper 全走 mock,不依赖数据库。
 */
class LoginLogServiceCleanTest {

    private final SysLoginLogMapper mapper = mock(SysLoginLogMapper.class);
    private final LoginLogService service = new LoginLogService(mapper);

    @Test
    void rejectsRetentionOutsideWhitelist() {
        assertThatThrownBy(() -> service.cleanBefore("2w")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.cleanBefore("")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.cleanBefore(null)).isInstanceOf(BizException.class);
        Mockito.verifyNoInteractions(mapper);
    }

    @Test
    void keepsDeletingUntilBatchIsNotFull() {
        // 第一批满 1000 行 → 续删;第二批 5 行 < 单批上限 → 收口
        when(mapper.delete(any())).thenReturn(1_000, 5);

        long deleted = service.cleanBefore("1m");

        assertThat(deleted).isEqualTo(1_005);
        verify(mapper, times(2)).delete(any());
    }

    @Test
    void emptyResultFinishesInOneBatch() {
        when(mapper.delete(any())).thenReturn(0);

        assertThat(service.cleanBefore("6m")).isZero();
        verify(mapper, times(1)).delete(any());
    }

    @Test
    void entityTableIsPinned() {
        // 防止表名漂移:job 与豁免清单/全局表清单都按 sys_login_log 口径接线
        assertThat(SysLoginLog.class.getAnnotation(TableName.class).value()).isEqualTo("sys_login_log");
    }
}
