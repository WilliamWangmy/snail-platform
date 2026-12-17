<template>
  <wd-config-provider :theme="theme.wotTheme">
    <view class="page" :class="{ 'page--dark': theme.isDark }">
      <view class="content">
        <view class="card">
          <text class="section-title">创建支付单</text>
          <view class="field">
            <text class="label">订单标题</text>
            <input v-model="form.title" class="input" placeholder="请输入订单标题" maxlength="200" />
          </view>
          <view class="field">
            <text class="label">支付金额</text>
            <input v-model="form.amount" class="input" type="digit" placeholder="元，最多两位小数" />
          </view>
          <view class="btn-primary" :class="{ disabled: creating }" @click="onCreate">
            {{ creating ? '创建中…' : '创建并去支付' }}
          </view>
          <text class="hint">系统将生成业务单号并进入收银台，金额单位为人民币元</text>
        </view>

        <view class="card">
          <text class="section-title">按支付单号进入</text>
          <view class="field">
            <text class="label">支付单号</text>
            <input v-model="payNoInput" class="input" placeholder="输入或粘贴支付单号" maxlength="32" />
          </view>
          <view class="btn-plain" @click="onEnterByPayNo">进入收银台 / 查看订单</view>
          <view class="link-row">
            <text class="link-text" @click="goRecords">我的支付记录</text>
            <text class="link-text" @click="goCashierByInput">直接去收银台</text>
          </view>
        </view>
      </view>
      <wd-toast />
    </view>
  </wd-config-provider>
</template>

<script setup lang="ts">
/** 支付中心入口:最小创建支付单(标题+金额)与按支付单号进入收银台;未登录跳登录并支持回跳。 */
import { reactive, ref } from 'vue';
import { onShow } from '@dcloudio/uni-app';
import { useToast } from 'wot-design-uni';
import { useThemeStore } from '@/stores/theme';
import { useAuthStore } from '@/stores/auth';
import { createMobileOrder, getMobileOrder } from '@/api/payment';
import { currentTerminal } from '@/adapter/payment';
import { redirectToLogin } from '@/utils/authRedirect';

const theme = useThemeStore();
const auth = useAuthStore();
const toast = useToast();

/** 最小创建表单:标题与金额(元字符串) */
const form = reactive({ title: '', amount: '' });
/** 按支付单号进入收银台的输入值 */
const payNoInput = ref('');
/** 创建提交在途标记 */
const creating = ref(false);
/** 按单号进入查询在途标记 */
const entering = ref(false);

/**
 * 校验登录态;未登录跳登录页并保存当前路由回跳。
 *
 * @returns 已登录返回 true
 */
function isLoggedInGuard(): boolean {
  if (!auth.isLoggedIn) {
    redirectToLogin();
    return false;
  }
  return true;
}

/** 页面显示守卫:确保已登录访问支付中心 */
onShow(() => {
  isLoggedInGuard();
});

/**
 * 校验最小创建表单:标题非空且不超 200 字,金额最多两位小数且大于 0。
 *
 * @returns 错误提示,通过返回 null
 */
function validateForm(): string | null {
  const title = form.title.trim();
  if (!title) return '请输入订单标题';
  if (title.length > 200) return '订单标题不能超过 200 字';
  const amount = form.amount.trim();
  if (!/^\d+(\.\d{1,2})?$/.test(amount)) return '金额格式不正确，最多两位小数';
  if (Number(amount) <= 0) return '金额必须大于 0';
  return null;
}

/** 提交最小创建:校验通过后创建支付单并跳转收银台,失败保留输入提示原因 */
async function onCreate(): Promise<void> {
  if (creating.value || !isLoggedInGuard()) return;
  const problem = validateForm();
  if (problem) {
    toast.show({ msg: problem, iconName: 'warning' });
    return;
  }
  creating.value = true;
  try {
    const order = await createMobileOrder({ title: form.title.trim(), amount: form.amount.trim() });
    form.title = '';
    form.amount = '';
    uni.navigateTo({ url: `/pages/payment/cashier?payNo=${encodeURIComponent(order.payNo)}` });
  } catch (error) {
    toast.show({ msg: error instanceof Error ? error.message : '创建失败，请稍后重试', iconName: 'error' });
  } finally {
    creating.value = false;
  }
}

/** 按支付单号进入:查询订单状态,待支付去收银台,其它状态提示并跳详情 */
async function onEnterByPayNo(): Promise<void> {
  const payNo = payNoInput.value.trim();
  if (!payNo) {
    toast.show({ msg: '请输入支付单号', iconName: 'warning' });
    return;
  }
  if (entering.value || !isLoggedInGuard()) return;
  entering.value = true;
  try {
    const detail = await getMobileOrder(payNo, currentTerminal());
    if (detail.status === 'PENDING') {
      uni.navigateTo({ url: `/pages/payment/cashier?payNo=${encodeURIComponent(payNo)}` });
    } else {
      toast.show({ msg: '订单当前状态不可支付，请查看详情', iconName: 'warning' });
      uni.navigateTo({ url: `/pages/payment/detail?payNo=${encodeURIComponent(payNo)}` });
    }
  } catch (error) {
    toast.show({ msg: error instanceof Error ? error.message : '查询订单失败', iconName: 'error' });
  } finally {
    entering.value = false;
  }
}

/** 直接带当前输入支付单号进入收银台(服务端仍会校验归属/状态) */
function goCashierByInput(): void {
  const payNo = payNoInput.value.trim();
  if (!payNo) {
    toast.show({ msg: '请输入支付单号', iconName: 'warning' });
    return;
  }
  uni.navigateTo({ url: `/pages/payment/cashier?payNo=${encodeURIComponent(payNo)}` });
}

/** 跳转我的支付记录页 */
function goRecords(): void {
  uni.navigateTo({ url: '/pages/payment/records' });
}
</script>

<style lang="scss" src="./payment.scss" scoped></style>
