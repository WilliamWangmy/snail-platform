package com.snail.platform.function.payment.controller;

import com.snail.platform.framework.core.response.R;
import com.snail.platform.framework.log.BusinessType;
import com.snail.platform.framework.log.OperLog;
import com.snail.platform.function.payment.dto.ChannelConfigSaveRequest;
import com.snail.platform.function.payment.dto.ChannelConfigVO;
import com.snail.platform.function.payment.service.PaymentChannelConfigService;
import com.snail.platform.function.payment.support.PaymentConstants;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 职责:平台支付渠道配置入口——查看两渠道脱敏配置、保存/修改/启停/切换环境;保存记录操作日志且不记入参。
 */
@Tag(name = "支付渠道配置")
@RestController
@RequestMapping("/platform/payment/channel-config")
public class PaymentChannelConfigController {

    private final PaymentChannelConfigService configService;

    /** 注入渠道配置服务。 */
    public PaymentChannelConfigController(PaymentChannelConfigService configService) {
        this.configService = configService;
    }

    /** 查询两渠道脱敏配置(GET 恒返回两渠道)。 */
    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_CHANNEL_LIST + "')")
    @Operation(summary = "渠道配置列表(脱敏,恒返回两渠道)")
    @GetMapping
    public R<List<ChannelConfigVO>> list() {
        return R.ok(configService.list());
    }

    /** 保存渠道配置(密钥留空保留、非空覆盖,记录操作日志不记入参)。 */
    @PreAuthorize("hasAuthority('" + PaymentConstants.PERM_CHANNEL_UPDATE + "')")
    @OperLog(module = "支付渠道配置", businessType = BusinessType.UPDATE, recordParams = false)
    @Operation(summary = "保存渠道配置(密钥留空保留、非空覆盖)")
    @PutMapping("/{channelCode}")
    public R<ChannelConfigVO> save(@PathVariable String channelCode,
                                   @Valid @RequestBody ChannelConfigSaveRequest request) {
        return R.ok(configService.save(channelCode, request));
    }
}
