<template>
  <wd-config-provider :theme="theme.wotTheme">
    <view class="page" :class="{ 'page--dark': theme.isDark }">
      <view class="content">
        <template v-if="detail">
          <view class="card">
            <text class="order-title">{{ detail.title }}</text>
            <text class="amount">¥{{ detail.amount }}</text>
            <view class="meta-row">
              <text class="k">支付单号</text>
              <text class="v mono">{{ detail.payNo }}</text>
            </view>
            <view class="meta-row">
              <text class="k">订单状态</text>
              <text class="v">
                <text class="status-tag" :class="paymentStatusClass(detail.status)">{{ paymentStatusLabel(detail.status) }}</text>
              </text>
            </view>
            <view class="meta-row">
              <text class="k">业务单号</text>
              <text class="v mono">{{ detail.bizNo }}</text>
            </view>
            <view class="meta-row">
              <text class="k">成功渠道</text>
              <text class="v">{{ detail.channelCode ?? '—' }}</text>
            </view>
            <view class="meta-row">
              <text class="k">渠道交易号</text>
              <text class="v mono">{{ detail.channelTradeNo ?? '—' }}</text>
            </view>
            <view class="meta-row">
              <text class="k">创建时间</text>
              <text class="v">{{ formatPaymentTime(detail.createTime) }}</text>
            </view>
            <view class="meta-row">
              <text class="k">支付时间</text>
              <text class="v">{{ formatPaymentTime(detail.paidTime) }}</text>
            </view>
            <view class="meta-row">
              <text class="k">过期时间</text>
              <text class="v">{{ formatPaymentTime(detail.expireTime) }}</text>
            </view>
          </view>

          <view v-if="detail.status === 'PENDING'" class="btn-primary" @click="goCashier">
            去支付
          </view>
          <view class="btn-plain" :class="{ disabled: loading }" @click="load">
            {{ loading ? '刷新中…' : '刷新订单状态' }}
          </view>
        </template>

        <view v-else class="card">
          <text class="hint">{{ errorText || '加载中…' }}</text>
          <view class="btn-plain" @click="load">重新加载</view>
          <view class="btn-plain" @click="goRecords">返回支付记录</view>
        </view>
      </view>
      <wd-toast />
    </view>
  </wd-config-provider>
</template>

<script setup lang="ts">
/** 支付详情页:展示本人订单完整字段与状态,支持刷新服务端状态与待支付重试。 */
import { ref } from 'vue';
import { onLoad, onShow } from '@dcloudio/uni-app';
import { useToast } from 'wot-design-uni';
import { useThemeStore } from '@/stores/theme';
import { useAuthStore } from '@/stores/auth';
import { getMobileOrder, type MobileOrderDetailVO } from '@/api/payment';
import { formatPaymentTime, paymentStatusClass, paymentStatusLabel } from '@/utils/payment';
import { currentTerminal } from '@/adapter/payment';
import { redirectToLogin } from '@/utils/authRedirect';

const theme = useThemeStore();
const auth = useAuthStore();
const toast = useToast();

/** 当前支付单号(来自页面查询参数) */
const payNo = ref('');
/** 服务端返回的订单详情 */
const detail = ref<MobileOrderDetailVO | null>(null);
/** 查询在途标记 */
const loading = ref(false);
/** 加载失败提示 */
const errorText = ref('');

/**
 * 校验登录态;未登录跳登录页并保存当前路由回跳。
 *
 * @returns 已登录返回 true
 */
function ensureLogin(): boolean {
  if (!auth.isLoggedIn) {
    redirectToLogin();
    return false;
  }
  return true;
}

/** 页面参数解析:读取 payNo */
onLoad((options) => {
  payNo.value = options?.payNo ? decodeURIComponent(options.payNo) : '';
});

/** 页面显示守卫:登录后刷新服务端订单状态 */
onShow(() => {
  if (!ensureLogin()) return;
  if (payNo.value) void load();
  else errorText.value = '缺少支付单号';
});

/** 加载/刷新订单详情:在途守卫防重复请求,失败保留原详情并提示 */
async function load(): Promise<void> {
  if (!payNo.value || loading.value) return;
  loading.value = true;
  errorText.value = '';
  try {
    detail.value = await getMobileOrder(payNo.value, currentTerminal());
  } catch (error) {
    errorText.value = error instanceof Error ? error.message : '加载失败';
    toast.show({ msg: errorText.value, iconName: 'warning' });
  } finally {
    loading.value = false;
  }
}

/** 待支付订单跳转收银台继续支付(同一支付单) */
function goCashier(): void {
  if (!payNo.value) return;
  uni.navigateTo({ url: `/pages/payment/cashier?payNo=${encodeURIComponent(payNo.value)}` });
}

/** 返回支付记录页 */
function goRecords(): void {
  uni.redirectTo({ url: '/pages/payment/records' });
}
</script>

<style lang="scss" src="./payment.scss" scoped></style>
