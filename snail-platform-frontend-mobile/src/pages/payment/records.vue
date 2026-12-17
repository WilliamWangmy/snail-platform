<template>
  <wd-config-provider :theme="theme.wotTheme">
    <view class="page" :class="{ 'page--dark': theme.isDark }">
      <view class="content">
        <view v-if="items.length === 0 && !loading" class="card">
          <view class="empty">
            <wd-icon name="wallet" size="42px" color="#d5d4cc" />
            <text>{{ errorText || '暂无支付记录' }}</text>
            <view v-if="errorText" class="btn-plain" @click="reload">重新加载</view>
          </view>
        </view>

        <view v-else class="card">
          <view
            v-for="item in items"
            :key="item.payNo"
            class="record-item"
            @click="goDetail(item.payNo)"
          >
            <view class="record-main">
              <text class="record-title">{{ item.title }}</text>
              <text class="record-sub">
                {{ item.payNo }} · {{ formatPaymentTime(item.createTime) }}
              </text>
            </view>
            <view class="record-amount">
              <text>¥{{ item.amount }}</text>
              <text class="status-tag" :class="paymentStatusClass(item.status)">{{ paymentStatusLabel(item.status) }}</text>
            </view>
          </view>
          <view class="empty" v-if="loading">
            <text>加载中…</text>
          </view>
          <view class="empty" v-else-if="items.length >= total">
            <text>没有更多了</text>
          </view>
        </view>
      </view>
      <wd-toast />
    </view>
  </wd-config-provider>
</template>

<script setup lang="ts">
/** 我的支付记录:仅本人全部状态订单,创建时间倒序、分页加载、空态与失败保留已加载数据。 */
import { computed, ref } from 'vue';
import { onPullDownRefresh, onReachBottom, onShow } from '@dcloudio/uni-app';
import { useToast } from 'wot-design-uni';
import { useThemeStore } from '@/stores/theme';
import { useAuthStore } from '@/stores/auth';
import { pageMyOrders, type PayOrderVO } from '@/api/payment';
import { formatPaymentTime, paymentStatusClass, paymentStatusLabel } from '@/utils/payment';
import { redirectToLogin } from '@/utils/authRedirect';

const theme = useThemeStore();
const auth = useAuthStore();
const toast = useToast();

/** 每页条数:与后端 PageQuery 上限兼容 */
const PAGE_SIZE = 10;
/** 已加载的本人支付单列表 */
const items = ref<PayOrderVO[]>([]);
/** 服务端返回的匹配总数(用于加载更多判断) */
const total = ref(0);
/** 当前已加载到的页码 */
const pageNum = ref(1);
/** 列表加载在途标记 */
const loading = ref(false);
/** 加载失败提示 */
const errorText = ref('');

/** 是否已加载完全部记录 */
const finished = computed(() => items.value.length >= total.value);

/** 页面显示守卫:未登录跳登录,已登录刷新区部第一页 */
onShow(() => {
  if (!auth.isLoggedIn) {
    redirectToLogin();
    return;
  }
  void reload();
});

/** 重新加载第一页:带在途守卫,失败保留已加载数据并提示 */
async function reload(): Promise<void> {
  if (loading.value) return;
  loading.value = true;
  errorText.value = '';
  try {
    const result = await pageMyOrders({ pageNum: 1, pageSize: PAGE_SIZE });
    items.value = result.rows;
    total.value = result.total;
    pageNum.value = 1;
  } catch (error) {
    errorText.value = error instanceof Error ? error.message : '加载失败';
    toast.show({ msg: errorText.value, iconName: 'warning' });
  } finally {
    loading.value = false;
  }
}

/** 触底加载下一页:在途或已加载完时跳过,新页追加到现有列表 */
async function loadMore(): Promise<void> {
  if (loading.value || finished.value) return;
  loading.value = true;
  try {
    const next = pageNum.value + 1;
    const result = await pageMyOrders({ pageNum: next, pageSize: PAGE_SIZE });
    items.value = items.value.concat(result.rows);
    total.value = result.total;
    pageNum.value = next;
  } catch (error) {
    toast.show({ msg: error instanceof Error ? error.message : '加载失败', iconName: 'warning' });
  } finally {
    loading.value = false;
  }
}

/** 触底事件:加载更多记录 */
onReachBottom(() => {
  void loadMore();
});

/** 下拉刷新:重新拉取第一页后收起刷新态 */
onPullDownRefresh(async () => {
  try {
    await reload();
  } finally {
    uni.stopPullDownRefresh();
  }
});

/** 跳转支付详情页(本人订单,非本人由服务端按不存在拒绝) */
function goDetail(payNo: string): void {
  uni.navigateTo({ url: `/pages/payment/detail?payNo=${encodeURIComponent(payNo)}` });
}
</script>

<style lang="scss" src="./payment.scss" scoped></style>
