<template>
  <wd-config-provider :theme="theme.wotTheme">
    <view class="page" :class="{ 'page--dark': theme.isDark }">
      <view class="content">
        <view v-if="loading && !detail" class="empty">
          <text>加载中…</text>
        </view>

        <template v-else-if="detail">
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
              <text class="k">创建时间</text>
              <text class="v">{{ formatPaymentTime(detail.createTime) }}</text>
            </view>
          </view>

          <view v-if="detail.status === 'PENDING'" class="card">
            <text class="section-title">选择支付方式</text>
            <text v-if="detail.availableChannels.length === 0" class="hint">
              暂无可用支付渠道，请稍后重试或联系管理员
            </text>
            <view
              v-for="channel in detail.availableChannels"
              :key="channel.channelCode"
              class="channel-item"
            >
              <text class="name">{{ channel.channelName }}</text>
              <text class="go" @click="onPay(channel.channelCode)">
                {{ payingChannel === channel.channelCode ? '处理中…' : '立即支付' }}
              </text>
            </view>
            <text v-if="terminal === 'MINIAPP' && !detail.wxMiniappOpenidBound" class="hint">
              微信小程序首次支付需完成授权绑定 openid
            </text>
          </view>

          <view v-else class="card">
            <text class="hint">订单当前状态不可支付。</text>
            <view class="btn-plain" @click="goResult">查看支付结果</view>
          </view>

          <view class="link-row">
            <text class="link-text" @click="goResult">支付结果</text>
            <text class="link-text" @click="goRecords">我的支付记录</text>
          </view>
        </template>

        <view v-else class="card">
          <text class="hint">{{ errorText || '订单加载失败' }}</text>
          <button class="btn-plain" :disabled="loading" @click="load">
            {{ loading ? '加载中…' : '重新加载' }}
          </button>
        </view>
      </view>
      <wd-toast />
    </view>
  </wd-config-provider>
</template>

<script setup lang="ts">
/** 收银台:展示订单与按端可用渠道,处理小程序 openid 绑定、发起支付与适配层拉起;结果始终以服务端为准。 */
import { ref } from 'vue';
import { onLoad, onShow } from '@dcloudio/uni-app';
import { useToast } from 'wot-design-uni';
import { useThemeStore } from '@/stores/theme';
import { useAuthStore } from '@/stores/auth';
import {
  bindWechatMiniappOpenid,
  getMobileOrder,
  initiatePayment,
  type MobileOrderDetailVO,
} from '@/api/payment';
import { currentTerminal, getWechatMiniappCode, launchPayment } from '@/adapter/payment';
import { redirectToLogin } from '@/utils/authRedirect';
import { formatPaymentTime, paymentStatusClass, paymentStatusLabel } from '@/utils/payment';

const theme = useThemeStore();
const auth = useAuthStore();
const toast = useToast();

/** 当前支付单号(来自页面查询参数) */
const payNo = ref('');
/** 当前运行端形态(仅由适配层识别,作为参数传给服务端) */
const terminal = ref(currentTerminal());
/** 服务端返回的订单与可用渠道详情 */
const detail = ref<MobileOrderDetailVO | null>(null);
/** 订单查询在途标记 */
const loading = ref(false);
/** 订单加载失败提示 */
const errorText = ref('');
/** 正在发起支付的渠道代码,空串表示空闲 */
const payingChannel = ref('');
/** 请求序号:仅最新一次查询结果允许回写页面,防并发旧响应覆盖新状态 */
let loadSeq = 0;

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

/** 页面参数解析:读取 payNo 并以当前端形态初始化 */
onLoad((options) => {
  payNo.value = options?.payNo ? decodeURIComponent(options.payNo) : '';
  terminal.value = currentTerminal();
});

/** 页面显示守卫:登录后加载订单详情 */
onShow(() => {
  if (!ensureLogin()) return;
  if (payNo.value) void load();
  else errorText.value = '缺少支付单号';
});

/** 加载收银台订单与可用渠道:在途守卫 + 请求序号,仅最新请求可更新 detail/errorText */
async function load(): Promise<void> {
  if (!payNo.value || loading.value) return;
  const seq = ++loadSeq;
  loading.value = true;
  errorText.value = '';
  try {
    const data = await getMobileOrder(payNo.value, terminal.value);
    if (seq !== loadSeq) return;
    detail.value = data;
  } catch (error) {
    if (seq !== loadSeq) return;
    errorText.value = error instanceof Error ? error.message : '订单加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/**
 * 选择渠道发起支付:小程序微信先绑定 openid → 后端下单 → 适配层拉起;
 * 客户端成功/取消/失败均进入结果页以服务端状态为准。
 *
 * @param channelCode 渠道代码 ALIPAY/WECHAT
 */
async function onPay(channelCode: string): Promise<void> {
  if (payingChannel.value || !detail.value) return;
  if (!ensureLogin()) return;
  if (detail.value.status !== 'PENDING') {
    toast.show({ msg: '订单当前状态不可支付', iconName: 'warning' });
    return;
  }
  payingChannel.value = channelCode;
  try {
    // 微信小程序支付前先确保 openid 已绑定
    if (terminal.value === 'MINIAPP' && channelCode === 'WECHAT' && !detail.value.wxMiniappOpenidBound) {
      const code = await getWechatMiniappCode();
      await bindWechatMiniappOpenid({ code });
      detail.value.wxMiniappOpenidBound = true;
    }
    const launch = await initiatePayment(payNo.value, { channelCode, terminal: terminal.value });
    const outcome = await launchPayment(launch);
    if (launch.payloadType === 'H5_REDIRECT') {
      if (outcome.outcome === 'FAILED') {
        toast.show({ msg: outcome.message ?? '无法跳转支付', iconName: 'error' });
      }
      return;
    }
    if (outcome.outcome === 'FAILED' || outcome.outcome === 'CANCELLED') {
      toast.show({ msg: outcome.message ?? '未完成支付', iconName: 'warning' });
    }
    // 无论客户端成功/取消/失败均进入结果页查询服务端状态
    uni.redirectTo({ url: `/pages/payment/result?payNo=${encodeURIComponent(payNo.value)}` });
  } catch (error) {
    toast.show({ msg: error instanceof Error ? error.message : '发起支付失败', iconName: 'error' });
    await load();
  } finally {
    payingChannel.value = '';
  }
}

/** 跳转支付结果页(以服务端状态为准) */
function goResult(): void {
  if (!payNo.value) return;
  uni.redirectTo({ url: `/pages/payment/result?payNo=${encodeURIComponent(payNo.value)}` });
}

/** 跳转我的支付记录页 */
function goRecords(): void {
  uni.redirectTo({ url: '/pages/payment/records' });
}
</script>

<style lang="scss" src="./payment.scss" scoped></style>
