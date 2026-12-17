package com.snail.platform.function.payment.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.snail.platform.framework.core.context.TenantContextHolder;
import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.function.payment.api.PaymentCreateCommand;
import com.snail.platform.function.payment.api.PaymentOrderBrief;
import com.snail.platform.function.payment.config.SnailPaymentProperties;
import com.snail.platform.function.payment.entity.PayOrder;
import com.snail.platform.function.payment.entity.PayOrderIdem;
import com.snail.platform.function.payment.mapper.PayChannelRecordMapper;
import com.snail.platform.function.payment.mapper.PayOrderChannelMapper;
import com.snail.platform.function.payment.mapper.PayOrderIdemMapper;
import com.snail.platform.function.payment.mapper.PayOrderMapper;
import com.snail.platform.function.payment.support.PaymentTableInfoTestSupport;
import com.snail.platform.function.system.api.TenantBriefPort;
import com.snail.platform.function.system.api.UserBriefPort;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

/**
 * 职责:支付单幂等创建单测——返回原单、已关闭 CAS 重建、并发 CAS 冲突当前读胜出单、
 * 唯一键冲突回读胜出单与租户权限校验;不依赖真实数据库。
 */
class PaymentOrderServiceCreateTest {

    private PayOrderMapper orderMapper;
    private PayOrderIdemMapper idemMapper;
    private TenantBriefPort tenantBriefPort;
    private UserBriefPort userBriefPort;
    private PaymentOrderService service;
    private SnailPaymentProperties properties;

    private final PaymentCreateCommand command = new PaymentCreateCommand("order", "BIZ1", "测试订单",
            100L, 11L, 1L);

    @BeforeEach
    void setUp() {
        PaymentTableInfoTestSupport.init(PayOrder.class);
        orderMapper = mock(PayOrderMapper.class);
        idemMapper = mock(PayOrderIdemMapper.class);
        tenantBriefPort = mock(TenantBriefPort.class);
        userBriefPort = mock(UserBriefPort.class);
        properties = new SnailPaymentProperties();
        properties.setOrderTimeoutMinutes(30);
        service = new PaymentOrderService(orderMapper, idemMapper, mock(PayOrderChannelMapper.class),
                mock(PayChannelRecordMapper.class), mock(PaymentChannelConfigService.class),
                mock(PaymentChannelClientFacade.class), mock(PaymentStateService.class),
                mock(PaymentNotifyService.class), mock(PaymentCloseService.class),
                mock(com.snail.platform.function.payment.support.PaymentOrderLock.class),
                userBriefPort, tenantBriefPort, properties);
        when(tenantBriefPort.isAvailable(1L)).thenReturn(true);
        when(userBriefPort.briefInTenant(1L, 11L)).thenReturn(Optional.of(
                new UserBriefPort.UserBrief(11L, "u", "nick", null, null, 0)));
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    private PayOrder existingOrder(String payNo, int status) {
        PayOrder order = new PayOrder();
        order.setId(5L);
        order.setPayNo(payNo);
        order.setBizNo("BIZ1");
        order.setCaller("order");
        order.setTenantId(1L);
        order.setUserId(11L);
        order.setTitle("测试订单");
        order.setAmount(100L);
        order.setCurrency("CNY");
        order.setStatus(status);
        order.setNotifyState(0);
        return order;
    }

    private PayOrderIdem idem(String payNo) {
        PayOrderIdem idem = new PayOrderIdem();
        idem.setTenantId(1L);
        idem.setCaller("order");
        idem.setBizNo("BIZ1");
        idem.setPayNo(payNo);
        return idem;
    }

    @Test
    void existingPendingOrderShouldReturnOriginal() {
        when(idemMapper.selectOne(any())).thenReturn(idem("PAY-OLD"));
        when(orderMapper.selectOne(any())).thenReturn(existingOrder("PAY-OLD", 0));
        PaymentOrderBrief brief = service.createOrder(command);
        assertEquals("PAY-OLD", brief.payNo());
        assertEquals("PENDING", brief.status());
        verify(orderMapper, never()).insert(any(PayOrder.class));
        verify(idemMapper, never()).compareAndSetPayNo(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void closedOrderRebuildShouldReplaceIdemAndInsertNewOrder() {
        when(idemMapper.selectOne(any())).thenReturn(idem("PAY-OLD"));
        when(orderMapper.selectOne(any())).thenReturn(existingOrder("PAY-OLD", 2));
        when(idemMapper.compareAndSetPayNo(eq(1L), eq("order"), eq("BIZ1"), eq("PAY-OLD"), anyString()))
                .thenReturn(1);
        PaymentOrderBrief brief = service.createOrder(command);
        assertTrue(brief.payNo().startsWith("PAY"));
        assertEquals("PENDING", brief.status());
        verify(idemMapper).compareAndSetPayNo(eq(1L), eq("order"), eq("BIZ1"), eq("PAY-OLD"), eq(brief.payNo()));
        ArgumentCaptor<PayOrder> captor = ArgumentCaptor.forClass(PayOrder.class);
        verify(orderMapper).insert(captor.capture());
        assertEquals(brief.payNo(), captor.getValue().getPayNo());
        assertEquals(0, captor.getValue().getStatus());
    }

    @Test
    void casConflictShouldUseCurrentReadToReturnWinner() {
        when(idemMapper.selectOne(any())).thenReturn(idem("PAY-OLD"));
        when(orderMapper.selectOne(any()))
                .thenReturn(existingOrder("PAY-OLD", 2))
                .thenReturn(existingOrder("PAY-WIN", 0));
        when(idemMapper.compareAndSetPayNo(eq(1L), eq("order"), eq("BIZ1"), eq("PAY-OLD"), anyString()))
                .thenReturn(0);
        when(idemMapper.selectByKeyForUpdate(1L, "order", "BIZ1")).thenReturn(idem("PAY-WIN"));
        PaymentOrderBrief brief = service.createOrder(command);
        assertEquals("PAY-WIN", brief.payNo());
        verify(idemMapper).selectByKeyForUpdate(1L, "order", "BIZ1");
        verify(orderMapper, never()).insert(any(PayOrder.class));
    }

    @Test
    void duplicateIdemInsertShouldCurrentReadToReturnWinner() {
        when(idemMapper.selectOne(any())).thenReturn(null);
        when(idemMapper.insert(any(PayOrderIdem.class))).thenThrow(new DuplicateKeyException("duplicate"));
        when(idemMapper.selectByKeyForUpdate(1L, "order", "BIZ1")).thenReturn(idem("PAY-WIN"));
        when(orderMapper.selectOne(any())).thenReturn(existingOrder("PAY-WIN", 1));
        PaymentOrderBrief brief = service.createOrder(command);
        assertEquals("PAY-WIN", brief.payNo());
        assertEquals("PAID", brief.status());
        verify(idemMapper).selectByKeyForUpdate(1L, "order", "BIZ1");
        verify(orderMapper, never()).insert(any(PayOrder.class));
    }

    @Test
    void crossTenantWithoutPlatformPermissionShouldBeForbidden() {
        TenantContextHolder.set(2L);
        BizException error = assertThrows(BizException.class, () -> service.createOrder(command));
        assertEquals(403, error.getCode());
    }

    @Test
    void invalidTenantOrPayerShouldBeRejected() {
        when(tenantBriefPort.isAvailable(1L)).thenReturn(false);
        assertThrows(BizException.class, () -> service.createOrder(command));
        when(tenantBriefPort.isAvailable(1L)).thenReturn(true);
        when(userBriefPort.briefInTenant(1L, 11L)).thenReturn(Optional.empty());
        assertThrows(BizException.class, () -> service.createOrder(command));
    }

    @Test
    void concurrentCreateWithoutExistingIdemShouldReturnSameWinner() throws Exception {
        PayOrderMapper concurrentOrderMapper = mock(PayOrderMapper.class);
        PayOrderIdemMapper concurrentIdemMapper = mock(PayOrderIdemMapper.class);
        Map<String, PayOrderIdem> idemStore = new ConcurrentHashMap<>();
        Map<String, PayOrder> orderStore = new ConcurrentHashMap<>();
        AtomicLong ids = new AtomicLong(100);
        CountDownLatch bothReadNull = new CountDownLatch(2);
        CountDownLatch winnerOrderInserted = new CountDownLatch(1);

        when(concurrentIdemMapper.selectOne(any())).thenAnswer(invocation -> {
            bothReadNull.countDown();
            assertTrue(bothReadNull.await(5, TimeUnit.SECONDS));
            return null;
        });
        when(concurrentIdemMapper.insert(any(PayOrderIdem.class))).thenAnswer(invocation -> {
            PayOrderIdem row = invocation.getArgument(0);
            synchronized (idemStore) {
                String key = idemKey(row);
                if (idemStore.containsKey(key)) {
                    // 模拟数据库唯一键冲突在胜出事务提交后返回
                    assertTrue(winnerOrderInserted.await(5, TimeUnit.SECONDS));
                    throw new DuplicateKeyException("duplicate");
                }
                idemStore.put(key, copyIdem(row));
                return 1;
            }
        });
        when(concurrentIdemMapper.selectByKeyForUpdate(anyLong(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    assertTrue(winnerOrderInserted.await(5, TimeUnit.SECONDS));
                    return idemStore.get("1|order|BIZ1");
                });
        when(concurrentOrderMapper.insert(any(PayOrder.class))).thenAnswer(invocation -> {
            PayOrder row = invocation.getArgument(0);
            row.setId(ids.incrementAndGet());
            orderStore.put(row.getPayNo(), row);
            winnerOrderInserted.countDown();
            return 1;
        });
        when(concurrentOrderMapper.selectOne(any())).thenAnswer(invocation ->
                orderStore.get(payNoFrom(invocation.getArgument(0))));

        PaymentOrderService concurrentService = serviceWith(concurrentOrderMapper, concurrentIdemMapper);
        List<PaymentOrderBrief> results = runConcurrently(concurrentService);
        assertEquals(results.get(0).payNo(), results.get(1).payNo());
        assertEquals("PENDING", results.get(0).status());
        assertEquals(1, orderStore.size());
    }

    @Test
    void concurrentClosedRebuildShouldReturnSameWinner() throws Exception {
        PayOrderMapper concurrentOrderMapper = mock(PayOrderMapper.class);
        PayOrderIdemMapper concurrentIdemMapper = mock(PayOrderIdemMapper.class);
        Map<String, PayOrderIdem> idemStore = new ConcurrentHashMap<>();
        Map<String, PayOrder> orderStore = new ConcurrentHashMap<>();
        AtomicLong ids = new AtomicLong(200);
        CountDownLatch bothReadClosed = new CountDownLatch(2);
        CountDownLatch winnerOrderInserted = new CountDownLatch(1);

        PayOrderIdem oldIdem = idem("PAY-OLD");
        idemStore.put("1|order|BIZ1", oldIdem);
        orderStore.put("PAY-OLD", existingOrder("PAY-OLD", 2));

        when(concurrentIdemMapper.selectOne(any())).thenAnswer(invocation -> {
            bothReadClosed.countDown();
            assertTrue(bothReadClosed.await(5, TimeUnit.SECONDS));
            return copyIdem(oldIdem);
        });
        when(concurrentIdemMapper.compareAndSetPayNo(anyLong(), anyString(), anyString(), anyString(),
                anyString())).thenAnswer(invocation -> {
            String expected = invocation.getArgument(3);
            String replacement = invocation.getArgument(4);
            synchronized (idemStore) {
                PayOrderIdem current = idemStore.get("1|order|BIZ1");
                if (current != null && current.getPayNo().equals(expected)) {
                    PayOrderIdem next = copyIdem(current);
                    next.setPayNo(replacement);
                    idemStore.put("1|order|BIZ1", next);
                    return 1;
                }
                return 0;
            }
        });
        when(concurrentIdemMapper.selectByKeyForUpdate(anyLong(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    assertTrue(winnerOrderInserted.await(5, TimeUnit.SECONDS));
                    return idemStore.get("1|order|BIZ1");
                });
        when(concurrentOrderMapper.insert(any(PayOrder.class))).thenAnswer(invocation -> {
            PayOrder row = invocation.getArgument(0);
            row.setId(ids.incrementAndGet());
            orderStore.put(row.getPayNo(), row);
            winnerOrderInserted.countDown();
            return 1;
        });
        when(concurrentOrderMapper.selectOne(any())).thenAnswer(invocation ->
                orderStore.get(payNoFrom(invocation.getArgument(0))));

        PaymentOrderService concurrentService = serviceWith(concurrentOrderMapper, concurrentIdemMapper);
        List<PaymentOrderBrief> results = runConcurrently(concurrentService);
        assertEquals(results.get(0).payNo(), results.get(1).payNo());
        assertTrue(results.get(0).payNo().startsWith("PAY"));
        assertTrue(!"PAY-OLD".equals(results.get(0).payNo()));
        assertEquals(2, orderStore.size());
    }

    private PaymentOrderService serviceWith(PayOrderMapper orderMapper, PayOrderIdemMapper idemMapper) {
        SnailPaymentProperties props = new SnailPaymentProperties();
        props.setOrderTimeoutMinutes(30);
        return new PaymentOrderService(orderMapper, idemMapper, mock(PayOrderChannelMapper.class),
                mock(PayChannelRecordMapper.class), mock(PaymentChannelConfigService.class),
                mock(PaymentChannelClientFacade.class), mock(PaymentStateService.class),
                mock(PaymentNotifyService.class), mock(PaymentCloseService.class),
                mock(com.snail.platform.function.payment.support.PaymentOrderLock.class),
                userBriefPort, tenantBriefPort, props);
    }

    private List<PaymentOrderBrief> runConcurrently(PaymentOrderService target) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<PaymentOrderBrief>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> target.createOrder(command)));
            futures.add(pool.submit(() -> target.createOrder(command)));
            List<PaymentOrderBrief> results = new ArrayList<>();
            for (Future<PaymentOrderBrief> future : futures) {
                results.add(future.get(5, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static String idemKey(PayOrderIdem idem) {
        return idem.getTenantId() + "|" + idem.getCaller() + "|" + idem.getBizNo();
    }

    private static PayOrderIdem copyIdem(PayOrderIdem source) {
        PayOrderIdem copy = new PayOrderIdem();
        copy.setTenantId(source.getTenantId());
        copy.setCaller(source.getCaller());
        copy.setBizNo(source.getBizNo());
        copy.setPayNo(source.getPayNo());
        return copy;
    }

    private static String payNoFrom(Object wrapper) {
        if (wrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper) {
            abstractWrapper.getSqlSegment();
            for (Object value : abstractWrapper.getParamNameValuePairs().values()) {
                if (value instanceof String text && text.startsWith("PAY")) {
                    return text;
                }
            }
        }
        return null;
    }
}
