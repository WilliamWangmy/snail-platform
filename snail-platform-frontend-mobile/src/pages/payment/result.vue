<template>
  <wd-config-provider :theme="theme.wotTheme">
    <view class="page" :class="{ 'page--dark': theme.isDark }">
      <view class="status-hero">
        <view class="icon-wrap" :class="heroClass">
          <wd-icon :name="heroIcon" size="30px" :color="heroColor" />
        </view>
        <text class="title">{{ heroTitle }}</text>
        <text class="desc">{{ heroDesc }}</text>
      </view>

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
              <text class="v">{{ paymentStatusLabel(detail.status) }}</text>
            </view>
            <view class="meta-row">
              <text class="k">支付时间</text>
              <text class="v">{{ formatPaymentTime(detail.paidTime) }}</text>
            </view>
            <view class="meta-row">
              <text class="k">成功渠道</text>
              <text class="v">{{ detail.channelCode ?? '—' }}</text>
            </view>
          </view>

          <view v-if="detail.status === 'PENDING'" class="btn-primary" @click="goCashier">
            重新支付
          </view>
          <view v-if="detail.status === 'PAID'" class="btn-primary" @click="goRecords">
            查看支付记录
          </view>
          <view v-if="detail.status === 'CLOSED'" class="btn-plain" @click="goRecords">
            查看支付记录
          </view>
          <button class="btn-plain" :disabled="loading" @click="load">
            {{ loading ? '查询中…' : '刷新支付结果' }}
          </button>
        </template>

        <view v-else class="card">
          <text class="hint">{{ errorText || '正在查询支付结果…' }}</text>
          <button class="btn-plain" :disabled="loading" @click="load">刷新重试</button>
          <view class="btn-plain" @click="goRecords">查看支付记录</view>
        </view>
      </view>
      <wd-toast />
    </view>
  </wd-config-provider>
</template>

<script setup lang="ts">
/** 支付结果页:进入与刷新一律查询服务端状态,绝不凭客户端支付回调展示成功。 */
import { computed, ref } from 'vue';
import { onLoad, onShow } from '@dcloudio/uni-app';
import { useThemeStore } from '@/stores/theme';
import { useAuthStore } from '@/stores/auth';
import { getMobileOrder, type MobileOrderDetailVO } from '@/api/payment';
import { currentTerminal } from '@/adapter/payment';
import { redirectToLogin } from '@/utils/authRedirect';
import { formatPaymentTime, paymentStatusLabel } from '@/utils/payment';

const theme = useThemeStore();
const auth = useAuthStore();

/** 当前支付单号(来自页面查询参数) */
const payNo = ref('');
/** 服务端返回的订单详情 */
const detail = ref<MobileOrderDetailVO | null>(null);
/** 查询在途标记(按钮真实禁用与重复触发守卫) */
const loading = ref(false);
/** 查询失败提示 */
const errorText = ref('');
/** 请求序号:仅最新请求允许回写 detail/errorText,防慢旧响应覆盖新状态 */
let loadSeq = 0;

/** 顶部状态图标容器样式类:已支付 success、已关闭 closed、待支付/查询中 pending */
const heroClass = computed(() => {
  if (!detail.value) return 'pending';
  if (detail.value.status === 'PAID') return '';
  if (detail.value.status === 'CLOSED') return 'closed';
  return 'pending';
});
/** 顶部状态图标名 */
const heroIcon = computed(() => {
  if (!detail.value) return 'clock';
  if (detail.value.status === 'PAID') return 'check-circle';
  if (detail.value.status === 'CLOSED') return 'close-circle';
  return 'clock';
});
/** 顶部状态图标颜色 */
const heroColor = computed(() => {
  if (!detail.value) return '#ef9f27';
  if (detail.value.status === 'PAID') return '#1D9E75';
  if (detail.value.status === 'CLOSED') return '#888780';
  return '#ef9f27';
});
/** 顶部状态标题:仅服务端 PAID 展示支付成功 */
const heroTitle = computed(() => {
  if (!detail.value) return errorText.value ? '查询失败' : '查询中…';
  if (detail.value.status === 'PAID') return '支付成功';
  if (detail.value.status === 'CLOSED') return '订单已关闭';
  return '支付结果确认中';
});
/** 顶部状态说明文案 */
const heroDesc = computed(() => {
  if (!detail.value) return errorText.value || '正在向服务端确认订单状态';
  if (detail.value.status === 'PAID') return '可在支付记录中查看订单详情';
  if (detail.value.status === 'CLOSED') return '订单已关闭，不可继续支付';
  return '若已完成支付请稍后刷新，结果以服务端为准';
});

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

/** 页面显示守卫:登录后查询服务端状态 */
onShow(() => {
  if (!ensureLogin()) return;
  if (payNo.value) void load();
  else errorText.value = '缺少支付单号';
});

/** 刷新支付结果:在途守卫 + 请求序号,确保仅最新请求更新页面状态 */
async function load(): Promise<void> {
  if (!payNo.value || loading.value) return;
  const seq = ++loadSeq;
  loading.value = true;
  errorText.value = '';
  try {
    const data = await getMobileOrder(payNo.value, currentTerminal());
    if (seq !== loadSeq) return;
    detail.value = data;
  } catch (error) {
    if (seq !== loadSeq) return;
    errorText.value = error instanceof Error ? error.message : '查询失败，请重试';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/** 待支付状态返回收银台重新支付(同一支付单,不新建订单) */
function goCashier(): void {
  if (!payNo.value) return;
  uni.redirectTo({ url: `/pages/payment/cashier?payNo=${encodeURIComponent(payNo.value)}` });
}

/** 跳转我的支付记录页 */
function goRecords(): void {
  uni.redirectTo({ url: '/pages/payment/records' });
}
</script>

<style lang="scss" src="./payment.scss" scoped></style>
