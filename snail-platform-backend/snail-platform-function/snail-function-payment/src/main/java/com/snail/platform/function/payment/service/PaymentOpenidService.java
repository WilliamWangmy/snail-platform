package com.snail.platform.function.payment.service;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.snail.platform.framework.core.context.LoginUser;
import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.external.api.ExternalCallException;
import com.snail.platform.function.payment.dto.MobileOpenidBindVO;
import com.snail.platform.function.payment.entity.PayWechatMiniappOpenid;
import com.snail.platform.function.payment.mapper.PayWechatMiniappOpenidMapper;
import com.snail.platform.function.payment.support.PaymentConstants;
import java.util.Objects;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 职责:微信小程序 openid 绑定服务——用 uni.login code 调 external WechatMiniappPort 换 openid,
 * 校验 appid/当前用户一致并维护 (appid, openid) / (appid, user_id) 唯一绑定;不保存/不返回 session_key。
 * 口径:外呼在事务外完成,写入用 TransactionTemplate 单事务;唯一键兜底并发;不改变现有登录会话。
 */
@Service
public class PaymentOpenidService {

    private final PayWechatMiniappOpenidMapper openidMapper;
    private final PaymentChannelConfigService configService;
    private final PaymentChannelClientFacade channelClient;
    private final TransactionTemplate transactionTemplate;

    /** 注入绑定读写、渠道配置、openid 端口与事务管理器。 */
    public PaymentOpenidService(PayWechatMiniappOpenidMapper openidMapper,
                                PaymentChannelConfigService configService,
                                PaymentChannelClientFacade channelClient,
                                PlatformTransactionManager transactionManager) {
        this.openidMapper = openidMapper;
        this.configService = configService;
        this.channelClient = channelClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 绑定当前登录用户的小程序 openid:校验 WECHAT 小程序渠道可用 → 调 jscode2session → 唯一性校验与落库。
     *
     * @param code uni.login 临时凭证
     * @return 绑定结果(仅 bound + appId,不返回 openid/session_key)
     */
    public MobileOpenidBindVO bind(String code) {
        LoginUser loginUser = requireLoginUser();
        if (StrUtil.isBlank(code)) {
            throw BizException.badRequest("微信授权 code 不能为空");
        }
        if (!configService.isChannelAvailable(PaymentConstants.CHANNEL_WECHAT, PaymentConstants.TERMINAL_MINIAPP)) {
            throw BizException.badRequest("微信小程序支付渠道未启用或配置不完整");
        }
        ChannelCredential credential = configService.requireCredential(PaymentConstants.CHANNEL_WECHAT);
        String appId = credential.appIdMiniapp();
        String appSecret = credential.miniappAppSecret();
        if (StrUtil.isBlank(appId) || StrUtil.isBlank(appSecret)) {
            throw BizException.badRequest("微信小程序渠道配置不完整");
        }
        String openid;
        try {
            openid = channelClient.wechatMiniappPort().exchangeOpenid(appId, appSecret, code.trim());
        } catch (ExternalCallException e) {
            if (e.getMessage() != null && e.getMessage().contains("无效")) {
                throw BizException.badRequest(e.getMessage());
            }
            throw new BizException(502, "微信接口调用失败，请稍后重试");
        }
        if (StrUtil.isBlank(openid) || openid.length() > 128) {
            throw BizException.badRequest("微信授权返回的 openid 不合法");
        }
        String finalOpenid = openid;
        MobileOpenidBindVO result = transactionTemplate.execute(status ->
                saveBinding(appId, finalOpenid, loginUser.userId(), loginUser.tenantId()));
        return result == null ? new MobileOpenidBindVO(true, appId) : result;
    }

    /**
     * 小程序 openid 是否已绑定到指定用户(供收银台展示与发起支付前校验)。
     *
     * @param appId  小程序 appId
     * @param userId 用户 ID
     * @return 已绑定即 true
     */
    public boolean isBound(String appId, Long userId) {
        if (StrUtil.isBlank(appId) || userId == null) {
            return false;
        }
        return openidMapper.selectCount(Wrappers.<PayWechatMiniappOpenid>lambdaQuery()
                .eq(PayWechatMiniappOpenid::getAppId, appId)
                .eq(PayWechatMiniappOpenid::getUserId, userId)) > 0;
    }

    /**
     * 取指定用户在当前 appId 下的 openid。
     *
     * @param appId  小程序 appId
     * @param userId 用户 ID
     * @return openid,未绑定返回 null
     */
    public String openidOf(String appId, Long userId) {
        if (StrUtil.isBlank(appId) || userId == null) {
            return null;
        }
        PayWechatMiniappOpenid binding = openidMapper.selectOne(Wrappers.<PayWechatMiniappOpenid>lambdaQuery()
                .eq(PayWechatMiniappOpenid::getAppId, appId)
                .eq(PayWechatMiniappOpenid::getUserId, userId));
        return binding == null ? null : binding.getOpenId();
    }

    /** 单事务保存绑定:校验跨用户冲突,同用户覆盖(释放旧 openid),唯一键冲突兜底 */
    private MobileOpenidBindVO saveBinding(String appId, String openId, Long userId, Long tenantId) {
        PayWechatMiniappOpenid byOpenid = openidMapper.selectOne(
                Wrappers.<PayWechatMiniappOpenid>lambdaQuery()
                        .eq(PayWechatMiniappOpenid::getAppId, appId)
                        .eq(PayWechatMiniappOpenid::getOpenId, openId));
        if (byOpenid != null && !Objects.equals(byOpenid.getUserId(), userId)) {
            throw BizException.badRequest("该微信已绑定其他账号");
        }
        PayWechatMiniappOpenid byUser = openidMapper.selectOne(
                Wrappers.<PayWechatMiniappOpenid>lambdaQuery()
                        .eq(PayWechatMiniappOpenid::getAppId, appId)
                        .eq(PayWechatMiniappOpenid::getUserId, userId));
        if (byOpenid != null) {
            return new MobileOpenidBindVO(true, appId);
        }
        if (byUser != null) {
            try {
                openidMapper.update(new PayWechatMiniappOpenid(), Wrappers.<PayWechatMiniappOpenid>lambdaUpdate()
                        .set(PayWechatMiniappOpenid::getOpenId, openId)
                        .set(PayWechatMiniappOpenid::getTenantId, tenantId)
                        .eq(PayWechatMiniappOpenid::getId, byUser.getId()));
            } catch (DuplicateKeyException e) {
                throw BizException.badRequest("该微信已绑定其他账号");
            }
            return new MobileOpenidBindVO(true, appId);
        }
        PayWechatMiniappOpenid binding = new PayWechatMiniappOpenid();
        binding.setAppId(appId);
        binding.setOpenId(openId);
        binding.setUserId(userId);
        binding.setTenantId(tenantId);
        try {
            openidMapper.insert(binding);
        } catch (DuplicateKeyException e) {
            // 并发唯一键冲突:按已存在/绑定他人二义收敛
            PayWechatMiniappOpenid conflict = openidMapper.selectOne(
                    Wrappers.<PayWechatMiniappOpenid>lambdaQuery()
                            .eq(PayWechatMiniappOpenid::getAppId, appId)
                            .eq(PayWechatMiniappOpenid::getOpenId, openId));
            if (conflict != null && Objects.equals(conflict.getUserId(), userId)) {
                return new MobileOpenidBindVO(true, appId);
            }
            throw BizException.badRequest("该微信已绑定其他账号");
        }
        return new MobileOpenidBindVO(true, appId);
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
