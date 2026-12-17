package com.snail.platform.function.payment.service;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.LoginUser;
import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.ChannelCreateRequest;
import com.snail.platform.function.external.api.ChannelCreateResult;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.dto.MobileOrderDetailVO;
import com.snail.platform.function.payment.dto.MobilePayRequest;
import com.snail.platform.function.payment.dto.PaymentLaunchVO;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PayOrderStatus;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentSupport;
import java.util.Locale;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 职责:移动端支付服务——收银台详情(可用渠道 + openid 绑定状态)、发起支付(写/更新渠道尝试并调用 external 下单)、
 * 本人数据范围校验;不做渠道协议、不做签名/裁决。
 * 上游:PaymentMobileController;下游:渠道配置服务、渠道端口、PaymentStateService。
 */
@Service
public class PaymentMobileService {

    private static final Logger log = LoggerFactory.getLogger(PaymentMobileService.class);

    private final PayOrderMapper orderMapper;
    private final PayOrderChannelMapper channelMapper;
    private final PaymentChannelConfigService configService;
    private final PaymentChannelClientFacade channelClient;
    private final PaymentStateService stateService;
    private final PaymentOpenidService openidService;
    private final SnailPaymentProperties properties;

    /** 注入移动端支付所需依赖。 */
    public PaymentMobileService(PayOrderMapper orderMapper, PayOrderChannelMapper channelMapper,
                                PaymentChannelConfigService configService,
                                PaymentChannelClientFacade channelClient, PaymentStateService stateService,
                                PaymentOpenidService openidService, SnailPaymentProperties properties) {
        this.orderMapper = orderMapper;
        this.channelMapper = channelMapper;
        this.configService = configService;
        this.channelClient = channelClient;
        this.stateService = stateService;
        this.openidService = openidService;
        this.properties = properties;
    }

    /**
     * 移动端订单/收银台详情:当前租户内按 payNo 查单,非本人按"订单不存在"返回;
     * 返回当前端可用渠道与小程序 openid 绑定状态(仅 MINIAPP 有意义)。
     *
     * @param payNo    支付单号
     * @param terminal 端形态 H5/MINIAPP/APP
     * @return 移动端详情
     */
    public MobileOrderDetailVO detail(String payNo, String terminal) {
        LoginUser loginUser = requireLoginUser();
        String normalizedTerminal = normalizeTerminal(terminal);
        PayOrder order = requireOwnOrder(payNo, loginUser.userId());
        boolean wxBound = false;
        if (PaymentConstants.TERMINAL_MINIAPP.equals(normalizedTerminal)) {
            var wechatConfig = configService.findByCode(PaymentConstants.CHANNEL_WECHAT);
            if (wechatConfig != null && StrUtil.isNotBlank(wechatConfig.getAppIdMiniapp())) {
                wxBound = openidService.isBound(wechatConfig.getAppIdMiniapp(), loginUser.userId());
            }
        }
        long amountFen = order.getAmount() == null ? 0L : order.getAmount();
        return new MobileOrderDetailVO(order.getPayNo(), order.getBizNo(), order.getCaller(), order.getTitle(),
                amountFen, com.snail.platform.function.payment.dto.PayOrderVO.yuanOf(amountFen),
                order.getCurrency(), PayOrderStatus.fromCode(order.getStatus()).name(), order.getChannelCode(),
                order.getChannelTradeNo(), order.getPaidTime(), order.getExpireTime(), order.getCreateTime(),
                configService.availableChannels(normalizedTerminal), wxBound);
    }

    /**
     * 移动端发起支付:校验订单待支付/本人/端渠道可用/小程序 openid 绑定 → 写或更新渠道尝试 →
     * 调 external 下单并返回拉起载荷;渠道失败记录 CREATE 失败流水并返回 502 可重试错误。
     *
     * @param payNo    支付单号
     * @param request  渠道与端
     * @param clientIp 客户端 IP
     * @return 前端拉起载荷
     */
    public PaymentLaunchVO initiatePayment(String payNo, MobilePayRequest request, String clientIp) {
        LoginUser loginUser = requireLoginUser();
        String terminal = normalizeTerminal(request.terminal());
        String channelCode = PaymentChannelConfigService.normalizeChannel(request.channelCode());
        PayOrder order = requireOwnOrder(payNo, loginUser.userId());
        if (order.getStatus() == null || order.getStatus() != PaymentConstants.ORDER_STATUS_PENDING) {
            throw new BizException(409, "订单当前状态不可支付");
        }
        if (!configService.isChannelAvailable(channelCode, terminal)) {
            throw BizException.badRequest("当前支付渠道不可用");
        }
        ChannelCredential credential = configService.requireCredential(channelCode);
        String payerOpenid = null;
        if (PaymentConstants.TERMINAL_MINIAPP.equals(terminal)) {
            String appId = credential.appIdMiniapp();
            if (StrUtil.isBlank(appId)) {
                throw BizException.badRequest("微信小程序渠道配置不完整");
            }
            payerOpenid = openidService.openidOf(appId, loginUser.userId());
            if (StrUtil.isBlank(payerOpenid)) {
                throw BizException.badRequest("请先完成微信授权绑定");
            }
        }
        upsertAttempt(order, channelCode, terminal);

        String h5ReturnUrl = PaymentConstants.TERMINAL_H5.equals(terminal)
                ? buildH5ReturnUrl(payNo) : null;
        String notifyUrl = configService.notifyUrlOf(channelCode);
        ChannelCreateRequest createRequest = new ChannelCreateRequest(channelCode, credential.environment(),
                terminal, payNo, order.getTitle(), order.getAmount() == null ? 0L : order.getAmount(),
                order.getExpireTime(), clientIp, credential, payerOpenid, h5ReturnUrl, notifyUrl);
        ChannelCreateResult result;
        try {
            result = channelClient.port(channelCode).createPayment(createRequest);
        } catch (ExternalCallException e) {
            log.warn("渠道下单失败 payNo={} channel={}: {}", payNo, channelCode, PaymentSupport.safeMessage(e));
            stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_CREATE,
                    PaymentConstants.RESULT_FAILED, null, null, null, PaymentSupport.safeMessage(e), null, null,
                    order.getTenantId());
            throw new BizException(502, "渠道下单失败，请稍后重试");
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("渠道下单异常 payNo={} channel={}: {}", payNo, channelCode, PaymentSupport.safeMessage(e));
            stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_CREATE,
                    PaymentConstants.RESULT_FAILED, null, null, null, PaymentSupport.safeMessage(e), null, null,
                    order.getTenantId());
            throw new BizException(502, "渠道下单失败，请稍后重试");
        }
        return PaymentLaunchVO.of(channelCode, terminal, result);
    }

    /** 写/更新渠道尝试:每支付单每渠道一行,同渠道重复发起复用并刷新端形态为进行中 */
    private void upsertAttempt(PayOrder order, String channelCode, String terminal) {
        PayOrderChannel existing = channelMapper.selectOne(Wrappers.<PayOrderChannel>lambdaQuery()
                .eq(PayOrderChannel::getPayNo, order.getPayNo())
                .eq(PayOrderChannel::getChannelCode, channelCode));
        if (existing != null) {
            channelMapper.update(new PayOrderChannel(), Wrappers.<PayOrderChannel>lambdaUpdate()
                    .set(PayOrderChannel::getTerminal, terminal)
                    .set(PayOrderChannel::getStatus, PaymentConstants.ATTEMPT_STATUS_ACTIVE)
                    .eq(PayOrderChannel::getId, existing.getId()));
            return;
        }
        PayOrderChannel attempt = new PayOrderChannel();
        attempt.setPayNo(order.getPayNo());
        attempt.setChannelCode(channelCode);
        attempt.setTerminal(terminal);
        attempt.setStatus(PaymentConstants.ATTEMPT_STATUS_ACTIVE);
        try {
            channelMapper.insert(attempt);
        } catch (DuplicateKeyException e) {
            // 并发发起同渠道:回读并更新端形态
            channelMapper.update(new PayOrderChannel(), Wrappers.<PayOrderChannel>lambdaUpdate()
                    .set(PayOrderChannel::getTerminal, terminal)
                    .set(PayOrderChannel::getStatus, PaymentConstants.ATTEMPT_STATUS_ACTIVE)
                    .eq(PayOrderChannel::getPayNo, order.getPayNo())
                    .eq(PayOrderChannel::getChannelCode, channelCode));
        }
    }

    /**
     * 构造 H5 回跳地址:兼容普通查询串与 hash 路由(#/pages/...),在正确位置拼 payNo 查询参数。
     *
     * @param payNo 支付单号
     * @return 完整回跳地址
     */
    private String buildH5ReturnUrl(String payNo) {
        String base = properties.getH5ReturnUrl();
        if (StrUtil.isBlank(base)) {
            throw BizException.badRequest("H5 回跳地址未配置");
        }
        return PaymentSupport.appendQueryParam(base, "payNo", payNo);
    }

    /** 当前租户内查本人订单;非本人/不存在统一按"订单不存在"拒绝 */
    private PayOrder requireOwnOrder(String payNo, Long userId) {
        PayOrder order = orderMapper.selectOne(Wrappers.<PayOrder>lambdaQuery().eq(PayOrder::getPayNo, payNo));
        if (order == null || !Objects.equals(order.getUserId(), userId)) {
            throw new BizException(404, "订单不存在");
        }
        return order;
    }

    /** 端形态白名单归一 */
    private static String normalizeTerminal(String terminal) {
        String normalized = terminal == null ? "" : terminal.trim().toUpperCase(Locale.ROOT);
        if (!PaymentConstants.TERMINAL_H5.equals(normalized)
                && !PaymentConstants.TERMINAL_MINIAPP.equals(normalized)
                && !PaymentConstants.TERMINAL_APP.equals(normalized)) {
            throw BizException.badRequest("支付端仅支持 H5/MINIAPP/APP");
        }
        return normalized;
    }

    /** 取当前登录人,未登录抛 401。 */
    private static LoginUser requireLoginUser() {
        LoginUser user = LoginUserContextHolder.get();
        if (user == null || user.userId() == null) {
            throw BizException.unauthorized("未认证");
        }
        return user;
    }
}
