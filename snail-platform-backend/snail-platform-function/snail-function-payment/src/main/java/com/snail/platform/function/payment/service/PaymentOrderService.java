package com.snail.platform.function.payment.service;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.snail.platform.framework.core.context.LoginUser;
import com.snail.platform.framework.core.context.LoginUserContextHolder;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.response.PageResult;
import com.snail.platform.framework.db.PageAssembler;
import com.snail.platform.framework.security.authority.AuthorityChecker;
import com.snail.platform.function.external.api.ChannelQueryRequest;
import com.snail.platform.function.external.api.ChannelResult;
import com.snail.platform.function.external.api.ChannelCredential;
import com.snail.platform.function.payment.api.PaymentApi;
import com.snail.platform.function.payment.api.PaymentCreateCommand;
import com.snail.platform.function.payment.api.PaymentOrderBrief;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.dto.ChannelRecordVO;
import com.snail.platform.function.payment.dto.CloseOrderResultVO;
import com.snail.platform.function.payment.dto.MobileOrderCreateRequest;
import com.snail.platform.function.payment.dto.MobileOrderQuery;
import com.snail.platform.function.payment.dto.PayOrderCreateRequest;
import com.snail.platform.function.payment.dto.PayOrderDetailVO;
import com.snail.platform.function.payment.dto.PayOrderListVO;
import com.snail.platform.function.payment.dto.PayOrderQuery;
import com.snail.platform.function.payment.dto.PayOrderVO;
import com.snail.platform.function.payment.entity.PayChannelRecord;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderChannel;
import com.snail.platform.function.payment.entity.PayOrderIdem;
import com.snail.platform.function.payment.mapper.PayChannelRecordMapper;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderIdemMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PayOrderStatus;
import com.snail.platform.function.payment.support.PaymentConstants;
import com.snail.platform.function.payment.support.PaymentOrderLock;
import com.snail.platform.function.payment.support.PaymentSupport;
import com.snail.platform.function.system.api.TenantBriefPort;
import com.snail.platform.function.system.api.TenantBriefPort.TenantBrief;
import com.snail.platform.function.system.api.UserBriefPort;
import com.snail.platform.function.system.api.UserBriefPort.UserBrief;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 职责:支付单核心服务——HTTP 通用创建/PaymentApi/移动端最小创建、(tenant, caller, biz_no) 幂等与
 * 已关闭 CAS 重建、平台/租户/移动端分页与详情、管理端同步编排、关闭委托;不实现渠道协议。
 * 口径:创建按目标租户 asTenant 包裹租户/付款人校验与落库;查询数据范围由权限+租户拦截器/withoutTenant 窄窗控制;
 * 状态出参统一 PENDING/PAID/CLOSED,金额同时返回分与两位小数元。
 */
@Service
public class PaymentOrderService implements PaymentApi {

    private static final Logger log = LoggerFactory.getLogger(PaymentOrderService.class);

    /** 支付单号时间戳格式:17 位 yyyyMMddHHmmssSSS */
    private static final DateTimeFormatter PAY_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    /** 业务单号金额正则 */
    private static final String AMOUNT_PATTERN = "^\\d+(\\.\\d{1,2})?$";

    private final PayOrderMapper orderMapper;
    private final PayOrderIdemMapper idemMapper;
    private final PayOrderChannelMapper channelMapper;
    private final PayChannelRecordMapper recordMapper;
    private final PaymentChannelConfigService configService;
    private final PaymentChannelClientFacade channelClient;
    private final PaymentStateService stateService;
    private final PaymentNotifyService notifyService;
    private final PaymentCloseService closeService;
    private final PaymentOrderLock orderLock;
    private final UserBriefPort userBriefPort;
    private final TenantBriefPort tenantBriefPort;
    private final SnailPaymentProperties properties;

    /** 注入订单、幂等、渠道、状态、通知、关闭与摘要端口依赖。 */
    public PaymentOrderService(PayOrderMapper orderMapper, PayOrderIdemMapper idemMapper,
                               PayOrderChannelMapper channelMapper, PayChannelRecordMapper recordMapper,
                               PaymentChannelConfigService configService,
                               PaymentChannelClientFacade channelClient, PaymentStateService stateService,
                               PaymentNotifyService notifyService, PaymentCloseService closeService,
                               PaymentOrderLock orderLock, UserBriefPort userBriefPort,
                               TenantBriefPort tenantBriefPort, SnailPaymentProperties properties) {
        this.orderMapper = orderMapper;
        this.idemMapper = idemMapper;
        this.channelMapper = channelMapper;
        this.recordMapper = recordMapper;
        this.configService = configService;
        this.channelClient = channelClient;
        this.stateService = stateService;
        this.notifyService = notifyService;
        this.closeService = closeService;
        this.orderLock = orderLock;
        this.userBriefPort = userBriefPort;
        this.tenantBriefPort = tenantBriefPort;
        this.properties = properties;
    }

    /**
     * HTTP 通用创建支付单:权限由控制器 @PreAuthorize 保证,服务层校验目标租户/付款人与幂等。
     *
     * @param request 创建入参(金额为元字符串)
     * @return 支付单出参(幂等命中返回原单)
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PayOrderVO createFromHttp(PayOrderCreateRequest request) {
        long amountFen = parseAmountFen(request.amount());
        PaymentCreateCommand command = new PaymentCreateCommand(request.caller().trim(), request.bizNo().trim(),
                request.title().trim(), amountFen, request.payerUserId(), request.tenantId());
        return PayOrderVO.of(createWithTenantCheck(command));
    }

    /**
     * 移动端最小创建支付单:caller=mobile,业务单号系统生成,付款人/租户取当前登录上下文。
     *
     * @param request 标题 + 元金额
     * @return 支付单出参
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PayOrderVO createMobileOrder(MobileOrderCreateRequest request) {
        LoginUser loginUser = requireLoginUser();
        long amountFen = parseAmountFen(request.amount());
        String bizNo = "MOB" + LocalDateTime.now().format(PAY_NO_TIME)
                + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase(Locale.ROOT);
        PaymentCreateCommand command = new PaymentCreateCommand(PaymentConstants.CALLER_MOBILE, bizNo,
                request.title().trim(), amountFen, loginUser.userId(), loginUser.tenantId());
        return PayOrderVO.of(createWithTenantCheck(command));
    }

    /**
     * PaymentApi 创建支付单(进程内模块调用):校验当前租户与目标租户权限后按目标租户上下文执行。
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PaymentOrderBrief createOrder(PaymentCreateCommand command) {
        validateCommand(command);
        PayOrder order = createWithTenantCheck(command);
        long amountFen = order.getAmount() == null ? 0L : order.getAmount();
        return new PaymentOrderBrief(order.getPayNo(), order.getBizNo(),
                PayOrderStatus.fromCode(order.getStatus()).name(), amountFen,
                PayOrderVO.yuanOf(amountFen), order.getCurrency());
    }

    /** 目标租户权限校验 + asTenant 窗口内校验租户/付款人与幂等落库 */
    private PayOrder createWithTenantCheck(PaymentCreateCommand command) {
        validateCommand(command);
        Long currentTenant = TenantContextHolder.get();
        boolean platformPermission = AuthorityChecker.has(PaymentConstants.PERM_ORDER_CREATE);
        if (currentTenant != null && !Objects.equals(currentTenant, command.tenantId())
                && !platformPermission) {
            throw BizException.forbidden("无权为其它租户创建支付单");
        }
        return TenantContextHolder.asTenant(command.tenantId(), () -> {
            if (!tenantBriefPort.isAvailable(command.tenantId())) {
                throw BizException.badRequest("目标租户无效或已停用");
            }
            if (userBriefPort.briefInTenant(command.tenantId(), command.payerUserId()).isEmpty()) {
                throw BizException.badRequest("付款人无效或不属于目标租户");
            }
            return createIdempotent(command);
        });
    }

    /** 幂等创建主体:查幂等行 → 待支付/已支付返回原单;已关闭 CAS 重建;无行插入唯一键冲突回读 */
    private PayOrder createIdempotent(PaymentCreateCommand command) {
        Long tenantId = command.tenantId();
        String caller = command.caller();
        String bizNo = command.bizNo();
        PayOrderIdem idem = findIdem(tenantId, caller, bizNo);
        if (idem != null) {
            PayOrder existing = findOrderByPayNo(idem.getPayNo());
            if (existing != null && !isClosed(existing)) {
                return existing;
            }
            // 原单已关闭(或映射指向已不存在):CAS 替换 pay_no 后新建
            for (int attempt = 0; attempt < 2; attempt++) {
                String newPayNo = generatePayNo();
                int updated = idemMapper.compareAndSetPayNo(tenantId, caller, bizNo, idem.getPayNo(), newPayNo);
                if (updated == 1) {
                    return insertOrder(newPayNo, command);
                }
                PayOrderIdem latest = findIdemForUpdate(tenantId, caller, bizNo);
                if (latest == null) {
                    break;
                }
                idem = latest;
                PayOrder winner = findOrderByPayNo(latest.getPayNo());
                if (winner != null && !isClosed(winner)) {
                    return winner;
                }
            }
            throw new BizException(409, "订单创建并发冲突，请重试");
        }
        String payNo = generatePayNo();
        PayOrderIdem fresh = new PayOrderIdem();
        fresh.setTenantId(tenantId);
        fresh.setCaller(caller);
        fresh.setBizNo(bizNo);
        fresh.setPayNo(payNo);
        try {
            idemMapper.insert(fresh);
        } catch (DuplicateKeyException e) {
            // 并发无行插入撞唯一键:当前读回读胜出幂等行与原单(失败语句未写入任何订单)
            PayOrderIdem winnerIdem = findIdemForUpdate(tenantId, caller, bizNo);
            if (winnerIdem != null) {
                PayOrder winner = findOrderByPayNo(winnerIdem.getPayNo());
                if (winner != null && !isClosed(winner)) {
                    return winner;
                }
            }
            throw new BizException(409, "订单创建并发冲突，请重试");
        }
        return insertOrder(payNo, command);
    }

    /** 插入新支付单 */
    private PayOrder insertOrder(String payNo, PaymentCreateCommand command) {
        LocalDateTime now = LocalDateTime.now();
        PayOrder order = new PayOrder();
        order.setPayNo(payNo);
        order.setCaller(command.caller());
        order.setBizNo(command.bizNo());
        order.setUserId(command.payerUserId());
        order.setTitle(command.title());
        order.setAmount(command.amountFen());
        order.setCurrency(PaymentConstants.CURRENCY_CNY);
        order.setStatus(PaymentConstants.ORDER_STATUS_PENDING);
        order.setExpireTime(now.plusMinutes(properties.getOrderTimeoutMinutes()));
        order.setNotifyState(PaymentConstants.NOTIFY_STATE_NONE);
        order.setNotifyRetryCount(0);
        orderMapper.insert(order);
        return order;
    }

    /**
     * 管理端同步渠道状态:仅待支付订单;逐进行中渠道尝试查单并应用结果,任一渠道确认已支付即完成并触发一次通知;
     * 渠道查询失败本地状态不变并返回 502 业务拒绝。
     *
     * @param payNo 支付单号
     * @return 最新支付单状态
     */
    public PayOrderVO syncOrder(String payNo) {
        PayOrder probe = TenantContextHolder.withoutTenant(() -> findOrderByPayNo(payNo));
        if (probe == null) {
            throw new BizException(404, "订单不存在");
        }
        String token = orderLock.tryLock(payNo);
        if (token == null) {
            throw new BizException(409, "订单正在处理中，请稍后重试");
        }
        SyncOutcome outcome;
        try {
            outcome = TenantContextHolder.asTenant(probe.getTenantId(), () -> doSync(payNo));
        } finally {
            orderLock.unlock(payNo, token);
        }
        if (outcome.notifyOrderId() != null) {
            // 通知服务内部会再次抢同一把支付单锁,必须在释放同步订单锁后发送
            notifyService.sendPendingNotification(outcome.notifyOrderId(), outcome.tenantId());
        }
        return outcome.result();
    }

    /**
     * 同步主流程(当前租户上下文内执行,不在此处发送通知)。
     *
     * @param payNo 支付单号
     * @return 最新订单视图与待通知订单信息
     */
    private SyncOutcome doSync(String payNo) {
        PayOrder order = findOrderByPayNo(payNo);
        if (order == null) {
            throw new BizException(404, "订单不存在");
        }
        if (order.getStatus() == null || order.getStatus() != PaymentConstants.ORDER_STATUS_PENDING) {
            throw BizException.badRequest("仅待支付订单可同步渠道状态");
        }
        Long notifyOrderId = null;
        List<PayOrderChannel> attempts = channelMapper.selectList(Wrappers.<PayOrderChannel>lambdaQuery()
                .eq(PayOrderChannel::getPayNo, payNo)
                .eq(PayOrderChannel::getStatus, PaymentConstants.ATTEMPT_STATUS_ACTIVE)
                .orderByAsc(PayOrderChannel::getId));
        for (PayOrderChannel attempt : attempts) {
            String channelCode = attempt.getChannelCode();
            ChannelCredential credential;
            try {
                credential = configService.requireCredential(channelCode);
            } catch (Exception e) {
                throw BizException.badRequest("渠道配置不完整，请先在管理端完善渠道配置");
            }
            ChannelResult result;
            try {
                result = channelClient.port(channelCode).queryPayment(new ChannelQueryRequest(channelCode,
                        credential.environment(), payNo, attempt.getTerminal(), credential));
            } catch (Exception e) {
                log.warn("同步查单失败 payNo={} channel={}: {}", payNo, channelCode,
                        PaymentSupport.safeMessage(e));
                stateService.recordResult(order, null, channelCode, PaymentConstants.RECORD_SYNC,
                        PaymentConstants.RESULT_FAILED, null, null, null, PaymentSupport.safeMessage(e), null,
                        LocalDateTime.now(), order.getTenantId());
                throw new BizException(502, "渠道查询失败，请稍后重试");
            }
            boolean transitioned = stateService.applyQueryResult(order, attempt, result,
                    PaymentConstants.RECORD_SYNC, PaymentConstants.RESULT_SUCCESS);
            if (result.state() == ChannelResult.State.PAID) {
                if (transitioned) {
                    notifyOrderId = order.getId();
                }
                break;
            }
        }
        PayOrder latest = findOrderByPayNo(payNo);
        return new SyncOutcome(PayOrderVO.of(latest == null ? order : latest), notifyOrderId,
                order.getTenantId());
    }

    /** 平台订单分页(跨租户,withoutTenant 窄窗;付款人/租户摘要批量取) */
    public PageResult<PayOrderListVO> pagePlatform(PayOrderQuery query) {
        return TenantContextHolder.withoutTenant(() -> doPage(query, true));
    }

    /** 租户订单分页(当前租户上下文由拦截器过滤) */
    public PageResult<PayOrderListVO> pageTenant(PayOrderQuery query) {
        return doPage(query, false);
    }

    /** 平台订单详情(跨租户) */
    public PayOrderDetailVO detailPlatform(String payNo) {
        return TenantContextHolder.withoutTenant(() -> doDetail(payNo, true));
    }

    /** 租户订单详情(仅本租户) */
    public PayOrderDetailVO detailTenant(String payNo) {
        return doDetail(payNo, false);
    }

    /** 移动端我的支付记录(强制本人) */
    public PageResult<PayOrderVO> pageMobile(MobileOrderQuery query) {
        LoginUser loginUser = requireLoginUser();
        Page<PayOrder> page = PageAssembler.from(query);
        IPage<PayOrder> result = orderMapper.selectPage(page, Wrappers.<PayOrder>lambdaQuery()
                .eq(PayOrder::getUserId, loginUser.userId())
                .orderByDesc(PayOrder::getCreateTime)
                .orderByDesc(PayOrder::getId));
        return PageResult.of(result.getRecords().stream().map(PayOrderVO::of).toList(), result.getTotal());
    }

    /** 管理端关闭订单(委托关闭服务) */
    public CloseOrderResultVO closeOrder(String payNo) {
        return closeService.closeByAdmin(payNo);
    }

    /** 超时关闭单笔(供调度任务调用) */
    public void closeTimeoutOrder(String payNo) {
        closeService.closeByTimeout(payNo);
    }

    /** 分页主体:组装筛选条件、批量取摘要并转列表 VO */
    private PageResult<PayOrderListVO> doPage(PayOrderQuery query, boolean platform) {
        PayOrderStatus status = PayOrderStatus.parseQueryValue(query.status());
        String channelCode = normalizeQueryChannel(query.channelCode());
        LocalDateTime begin = parseDateTime(query.beginTime(), "开始时间");
        LocalDateTime end = parseDateTime(query.endTime(), "结束时间");
        if (begin != null && end != null && begin.isAfter(end)) {
            throw BizException.badRequest("开始时间不能晚于结束时间");
        }
        List<Long> keywordUserIds = null;
        if (StrUtil.isNotBlank(query.userKeyword())) {
            Long tenantContext = platform ? null : TenantContextHolder.get();
            keywordUserIds = userBriefPort.searchUserIdsByKeyword(query.userKeyword().trim(), tenantContext);
            if (keywordUserIds.isEmpty()) {
                return PageResult.of(List.of(), 0);
            }
        }
        Page<PayOrder> page = PageAssembler.from(query);
        var wrapper = Wrappers.<PayOrder>lambdaQuery()
                .like(StrUtil.isNotBlank(query.payNo()), PayOrder::getPayNo, trim(query.payNo()))
                .like(StrUtil.isNotBlank(query.bizNo()), PayOrder::getBizNo, trim(query.bizNo()))
                .eq(channelCode != null, PayOrder::getChannelCode, channelCode)
                .eq(status != null, PayOrder::getStatus, status == null ? null : status.code())
                .ge(begin != null, PayOrder::getCreateTime, begin)
                .le(end != null, PayOrder::getCreateTime, end)
                .in(keywordUserIds != null, PayOrder::getUserId, keywordUserIds)
                .orderByDesc(PayOrder::getCreateTime)
                .orderByDesc(PayOrder::getId);
        IPage<PayOrder> result = orderMapper.selectPage(page, wrapper);
        if (result.getRecords().isEmpty()) {
            return PageResult.of(List.of(), result.getTotal());
        }
        List<Long> userIds = result.getRecords().stream().map(PayOrder::getUserId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, UserBrief> users = userBriefPort.briefs(userIds).stream()
                .collect(Collectors.toMap(UserBrief::userId, Function.identity()));
        List<Long> tenantIds = result.getRecords().stream().map(PayOrder::getTenantId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, TenantBrief> tenants = tenantBriefPort.briefs(tenantIds).stream()
                .collect(Collectors.toMap(TenantBrief::tenantId, Function.identity()));
        List<PayOrderListVO> rows = result.getRecords().stream().map(order -> {
            UserBrief user = users.get(order.getUserId());
            TenantBrief tenant = tenants.get(order.getTenantId());
            long amountFen = order.getAmount() == null ? 0L : order.getAmount();
            return new PayOrderListVO(order.getPayNo(), order.getBizNo(), order.getCaller(), order.getTitle(),
                    amountFen, PayOrderVO.yuanOf(amountFen), order.getCurrency(),
                    PayOrderStatus.fromCode(order.getStatus()).name(), order.getChannelCode(),
                    order.getUserId(), user == null ? null : user.username(),
                    user == null ? null : user.nickname(), order.getTenantId(),
                    tenant == null ? null : tenant.name(), order.getPaidTime(), order.getExpireTime(),
                    order.getCreateTime());
        }).toList();
        return PageResult.of(rows, result.getTotal());
    }

    /** 详情主体:订单 + 付款人/租户摘要 + 最近 10 条渠道记录摘要 */
    private PayOrderDetailVO doDetail(String payNo, boolean platform) {
        PayOrder order = findOrderByPayNo(payNo);
        if (order == null) {
            throw new BizException(404, "订单不存在");
        }
        UserBrief user = userBriefPort.briefs(List.of(order.getUserId())).stream().findFirst().orElse(null);
        TenantBrief tenant = tenantBriefPort.briefs(List.of(order.getTenantId())).stream().findFirst().orElse(null);
        List<PayChannelRecord> records = recordMapper.selectList(Wrappers.<PayChannelRecord>lambdaQuery()
                .eq(PayChannelRecord::getPayNo, payNo)
                .orderByDesc(PayChannelRecord::getCreateTime)
                .orderByDesc(PayChannelRecord::getId)
                .last("LIMIT 10"));
        List<ChannelRecordVO> recordVOs = records.stream().map(record -> new ChannelRecordVO(
                record.getChannelCode(), record.getRecordType(), record.getChannelTradeNo(),
                record.getChannelStatus(), record.getProcessResult(), record.getErrorMessage(),
                record.getCreateTime())).toList();
        long amountFen = order.getAmount() == null ? 0L : order.getAmount();
        return new PayOrderDetailVO(order.getPayNo(), order.getBizNo(), order.getCaller(), order.getTitle(),
                amountFen, PayOrderVO.yuanOf(amountFen), order.getCurrency(),
                PayOrderStatus.fromCode(order.getStatus()).name(), order.getChannelCode(),
                order.getChannelTradeNo(), order.getPaidTime(), order.getExpireTime(), order.getCreateTime(),
                order.getUserId(), user == null ? null : user.username(),
                user == null ? null : user.nickname(), order.getTenantId(),
                tenant == null ? null : tenant.name(), recordVOs);
    }

    /**
     * 按 payNo 查当前租户上下文内订单(租户拦截器自动加 tenant_id 条件)。
     *
     * @param payNo 支付单号
     * @return 订单或 null
     */
    private PayOrder findOrderByPayNo(String payNo) {
        return orderMapper.selectOne(Wrappers.<PayOrder>lambdaQuery().eq(PayOrder::getPayNo, payNo));
    }

    /** 按 (tenantId, caller, bizNo) 快照读幂等行(首次存在性判断;并发冲突后的回读必须用锁定读) */
    private PayOrderIdem findIdem(Long tenantId, String caller, String bizNo) {
        return idemMapper.selectOne(Wrappers.<PayOrderIdem>lambdaQuery()
                .eq(PayOrderIdem::getTenantId, tenantId)
                .eq(PayOrderIdem::getCaller, caller)
                .eq(PayOrderIdem::getBizNo, bizNo));
    }

    /**
     * 按 (tenantId, caller, bizNo) 当前读幂等行(FOR UPDATE):REPEATABLE READ 下绕过快照读回读并发胜出映射。
     *
     * @param tenantId 租户 ID
     * @param caller   调用方标识
     * @param bizNo    业务单号
     * @return 最新幂等行或 null
     */
    private PayOrderIdem findIdemForUpdate(Long tenantId, String caller, String bizNo) {
        return idemMapper.selectByKeyForUpdate(tenantId, caller, bizNo);
    }

    /**
     * 生成 28 位支付单号:PAY + 17 位时间戳 + 8 位随机十六进制。
     *
     * @return 全局唯一支付单号
     */
    private static String generatePayNo() {
        return "PAY" + LocalDateTime.now().format(PAY_NO_TIME)
                + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase(Locale.ROOT);
    }

    /**
     * 判断支付单是否为已关闭终态(仅已关闭允许幂等重建新单)。
     *
     * @param order 支付单,非空
     * @return 状态为 CLOSED 返回 true
     */
    private static boolean isClosed(PayOrder order) {
        return order.getStatus() != null && order.getStatus() == PaymentConstants.ORDER_STATUS_CLOSED;
    }

    /**
     * 校验创建命令:调用方/业务单号/标题非空与长度上限、金额为正、付款人与目标租户非空。
     *
     * @param command 创建命令
     * @throws BizException 参数不合法时抛 400
     */
    private static void validateCommand(PaymentCreateCommand command) {
        if (command == null) {
            throw BizException.badRequest("创建命令不能为空");
        }
        if (StrUtil.isBlank(command.caller()) || StrUtil.isBlank(command.bizNo())) {
            throw BizException.badRequest("调用方标识与业务单号不能为空");
        }
        if (command.caller().length() > 64 || command.bizNo().length() > 64) {
            throw BizException.badRequest("调用方标识与业务单号不能超过 64 字符");
        }
        if (StrUtil.isBlank(command.title()) || command.title().length() > 200) {
            throw BizException.badRequest("订单标题不能为空且不能超过 200 字符");
        }
        if (command.amountFen() <= 0) {
            throw BizException.badRequest("金额必须大于 0");
        }
        if (command.payerUserId() == null || command.tenantId() == null) {
            throw BizException.badRequest("付款人与目标租户不能为空");
        }
    }

    /**
     * 元字符串精确转分;格式/正数校验失败按 400 拒绝。
     *
     * @param amount 人民币元字符串,最多两位小数
     * @return 金额分
     */
    static long parseAmountFen(String amount) {
        if (amount == null || !amount.trim().matches(AMOUNT_PATTERN)) {
            throw BizException.badRequest("金额格式不正确，最多两位小数");
        }
        try {
            long fen = new BigDecimal(amount.trim()).movePointRight(2).longValueExact();
            if (fen <= 0) {
                throw BizException.badRequest("金额必须大于 0");
            }
            return fen;
        } catch (ArithmeticException e) {
            throw BizException.badRequest("金额格式不正确");
        }
    }

    /**
     * 查询渠道白名单校验与归一化:去空白转大写后仅接受 ALIPAY/WECHAT。
     *
     * @param channelCode 原始渠道筛选值,可空
     * @return 规范化渠道代码;空输入返回 null 表示不限
     * @throws BizException 非空且非法时抛 400
     */
    private static String normalizeQueryChannel(String channelCode) {
        if (StrUtil.isBlank(channelCode)) {
            return null;
        }
        String normalized = channelCode.trim().toUpperCase(Locale.ROOT);
        if (!PaymentConstants.CHANNEL_ALIPAY.equals(normalized)
                && !PaymentConstants.CHANNEL_WECHAT.equals(normalized)) {
            throw BizException.badRequest("渠道仅支持 ALIPAY/WECHAT");
        }
        return normalized;
    }

    /**
     * 解析 ISO 局部日期时间(兼容空格分隔的日期时间文本)。
     *
     * @param text  原始时间字符串,可空
     * @param label 字段中文名,用于错误提示
     * @return 解析后的时间;空输入返回 null
     * @throws BizException 格式非法时按 400 拒绝
     */
    private static LocalDateTime parseDateTime(String text, String label) {
        if (StrUtil.isBlank(text)) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.trim().replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            throw BizException.badRequest(label + "格式不正确");
        }
    }

    /**
     * 查询条件去空白;空值原样返回。
     *
     * @param value 原值,可空
     * @return 去空白字符串或 null
     */
    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    /**
     * 取当前登录人,未登录或缺少用户 ID 时按 401 拒绝。
     *
     * @return 当前登录人
     * @throws BizException 未认证时抛 401
     */
    private static LoginUser requireLoginUser() {
        LoginUser user = LoginUserContextHolder.get();
        if (user == null || user.userId() == null) {
            throw BizException.unauthorized("未认证");
        }
        return user;
    }

    /** 同步结果与待通知订单信息,保证通知在释放订单锁之后发送 */
    private record SyncOutcome(
            PayOrderVO result, // 同步后的最新订单视图
            Long notifyOrderId, // 本次发生首次已支付跃迁时的订单主键,可空
            Long tenantId) { // 通知发送目标租户 ID,可空
    }
}
