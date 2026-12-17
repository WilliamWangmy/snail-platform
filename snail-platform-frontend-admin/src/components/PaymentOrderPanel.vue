<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import AppIcon from '@/components/AppIcon.vue';
import {
  closePlatformOrder,
  getPlatformOrder,
  getTenantOrder,
  pagePlatformOrders,
  pageTenantOrders,
  syncPlatformOrder,
  type PayOrderDetailVO,
  type PayOrderListVO,
  type PayOrderQuery,
  type PayOrderStatus,
} from '@/api/payment';
import { usePageList } from '@/composables/usePageList';
import { buildPayOrderQuery } from '@/utils/paymentQuery';
import { dateTime } from '@/utils/format';

/**
 * 职责:支付订单列表面板——平台面(跨租户 + 关闭/同步)与租户面(只读)共用筛选/分页/详情/刷新逻辑。
 * 边界:只做展示与交互,状态机/数据范围由后端裁决;不提供删除/导出/退款入口。
 */
const props = defineProps<{ scope: 'platform' | 'tenant' }>();

/** 当前面板是否为平台面(跨租户 + 关闭/同步操作) */
const isPlatform = computed(() => props.scope === 'platform');

/** 订单列表筛选条件(页面内响应式对象) */
const query = reactive<PayOrderQuery>({
  payNo: '',
  bizNo: '',
  channelCode: '',
  status: '',
  userKeyword: '',
});
/** 创建时间范围(Element Plus 清空时运行期可能为 null,读取处做安全兜底) */
const range = ref<string[]>([]);

const STATUS_OPTIONS: Array<{ value: PayOrderStatus; label: string }> = [
  { value: 'PENDING', label: '待支付' },
  { value: 'PAID', label: '已支付' },
  { value: 'CLOSED', label: '已关闭' },
];
const CHANNEL_OPTIONS = [
  { value: 'ALIPAY', label: '支付宝' },
  { value: 'WECHAT', label: '微信支付' },
];

/** 状态字符串枚举转中文标签,未知值原样回显 */
function statusLabel(status: string): string {
  return STATUS_OPTIONS.find((item) => item.value === status)?.label ?? status;
}

/** 状态字符串枚举转状态标签样式:已支付 success、待支付 warning、其余 info */
function statusTone(status: string): string {
  if (status === 'PAID') return 'success';
  if (status === 'PENDING') return 'warning';
  return 'info';
}

/** 渠道代码转中文名称,空值显示破折号 */
function channelLabel(code: string | null): string {
  if (!code) return '—';
  return CHANNEL_OPTIONS.find((item) => item.value === code)?.label ?? code;
}

const { rows, total, loading, pageNum, pageSize, refresh, search } = usePageList<PayOrderListVO>(
  (page) => (isPlatform.value ? pagePlatformOrders : pageTenantOrders)(
    buildPayOrderQuery(query, range.value as string[] | null, page),
  ),
  10,
);

/** 页面挂载后加载第一页订单 */
onMounted(refresh);

/** 重置全部筛选条件并回第一页查询 */
function reset(): void {
  query.payNo = '';
  query.bizNo = '';
  query.channelCode = '';
  query.status = '';
  query.userKeyword = '';
  range.value = [];
  void search();
}

/* ------------------------------- 详情抽屉 ------------------------------- */
/** 详情抽屉可见性 */
const detailOpen = ref(false);
/** 当前打开的支付单详情 */
const detail = ref<PayOrderDetailVO | null>(null);
/** 详情加载在途标记 */
const detailLoading = ref(false);

/**
 * 打开订单详情抽屉:按平台/租户范围调用对应详情接口。
 *
 * @param raw 表格行对象(ElTable 插槽宽类型在此收窄)
 */
async function openDetail(raw: unknown): Promise<void> {
  const row = raw as PayOrderListVO;
  detailOpen.value = true;
  detailLoading.value = true;
  try {
    detail.value = await (isPlatform.value ? getPlatformOrder : getTenantOrder)(row.payNo);
  } catch {
    detailOpen.value = false;
  } finally {
    detailLoading.value = false;
  }
}

/** 当前正在执行关闭/同步操作的支付单号(行级 loading 防重复点击) */
const actingPayNo = ref<string | null>(null);

/**
 * 关闭待支付订单:二次确认后调用后端关闭,按最终状态提示并刷新列表/详情;失败刷新避免状态陈旧。
 *
 * @param raw 表格行对象
 */
async function closeOrder(raw: unknown): Promise<void> {
  const row = raw as PayOrderListVO;
  const confirmed = await ElMessageBox.confirm('关闭后该订单不可继续支付，确认关闭?', '关闭订单', {
    type: 'warning',
    confirmButtonText: '确认关闭',
    cancelButtonText: '取消',
  })
    .then(() => true)
    .catch(() => false);
  if (!confirmed) return;
  actingPayNo.value = row.payNo;
  try {
    const result = await closePlatformOrder(row.payNo);
    ElMessage.success(result.status === 'PAID' ? '渠道确认已支付，订单已转为已支付' : '订单已关闭');
    await refresh();
    if (detail.value?.payNo === row.payNo) {
      detail.value = await getPlatformOrder(row.payNo);
    }
  } catch {
    // 400/409/502 等提示由统一拦截器展示;刷新避免状态陈旧
    await refresh().catch(() => undefined);
    if (detail.value?.payNo === row.payNo) {
      detail.value = await getPlatformOrder(row.payNo).catch(() => detail.value);
    }
  } finally {
    actingPayNo.value = null;
  }
}

/**
 * 同步渠道状态:调用后端查单并应用结果,成功提示状态并刷新;失败由统一拦截器提示并刷新。
 *
 * @param raw 表格行对象
 */
async function syncOrder(raw: unknown): Promise<void> {
  const row = raw as PayOrderListVO;
  actingPayNo.value = row.payNo;
  try {
    const result = await syncPlatformOrder(row.payNo);
    ElMessage.success(result.status === 'PAID' ? '渠道确认已支付' : '渠道状态已同步，订单仍待支付');
    await refresh();
    if (detail.value?.payNo === row.payNo) {
      detail.value = await getPlatformOrder(row.payNo);
    }
  } catch {
    // 失败提示由统一拦截器展示;刷新当前行状态保持本地正确
    await refresh().catch(() => undefined);
  } finally {
    actingPayNo.value = null;
  }
}
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="eyebrow">
          PAYMENT ORDERS
        </div>
        <h1>{{ isPlatform ? '支付订单管理' : '支付订单' }}</h1>
        <p>
          {{ isPlatform ? '跨租户查看支付订单、关闭待支付订单、同步渠道状态' : '本租户支付订单只读查询与详情' }}
        </p>
      </div>
    </div>

    <ElCard
      shadow="never"
      class="filter-card"
    >
      <ElForm
        inline
        :model="query"
        @submit.prevent="search"
      >
        <ElFormItem label="支付单号">
          <ElInput
            v-model="query.payNo"
            clearable
            placeholder="模糊匹配"
            style="width: 190px"
            @keyup.enter="search"
          />
        </ElFormItem>
        <ElFormItem label="业务单号">
          <ElInput
            v-model="query.bizNo"
            clearable
            placeholder="模糊匹配"
            style="width: 170px"
            @keyup.enter="search"
          />
        </ElFormItem>
        <ElFormItem label="渠道">
          <ElSelect
            v-model="query.channelCode"
            clearable
            placeholder="不限"
            style="width: 130px"
          >
            <ElOption
              v-for="opt in CHANNEL_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </ElSelect>
        </ElFormItem>
        <ElFormItem label="状态">
          <ElSelect
            v-model="query.status"
            clearable
            placeholder="不限"
            style="width: 120px"
          >
            <ElOption
              v-for="opt in STATUS_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </ElSelect>
        </ElFormItem>
        <ElFormItem label="付款人">
          <ElInput
            v-model="query.userKeyword"
            clearable
            placeholder="用户名 / 昵称 / 手机号"
            style="width: 180px"
            @keyup.enter="search"
          />
        </ElFormItem>
        <ElFormItem label="创建时间">
          <ElDatePicker
            v-model="range"
            type="datetimerange"
            value-format="YYYY-MM-DDTHH:mm:ss"
            start-placeholder="起始"
            end-placeholder="截止"
            range-separator="至"
          />
        </ElFormItem>
        <ElFormItem>
          <ElButton @click="reset">
            重置
          </ElButton>
          <ElButton
            type="primary"
            @click="search"
          >
            查询
          </ElButton>
        </ElFormItem>
      </ElForm>
    </ElCard>

    <ElCard
      shadow="never"
      class="table-card"
    >
      <template #header>
        <div class="table-card-head">
          <h3>支付订单 <span>共 {{ total }} 条</span></h3>
          <ElButton
            class="icon-btn"
            :loading="loading"
            @click="refresh"
          >
            <AppIcon
              name="refresh"
              :size="15"
            />
          </ElButton>
        </div>
      </template>

      <ElTable
        v-loading="loading"
        :data="rows"
        row-key="payNo"
        @row-click="openDetail"
      >
        <ElTableColumn
          label="支付单号"
          min-width="210"
        >
          <template #default="{ row }">
            <span class="mono">{{ row.payNo }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="业务单号"
          min-width="140"
          show-overflow-tooltip
        >
          <template #default="{ row }">
            <span class="mono">{{ row.bizNo }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="标题"
          min-width="160"
          show-overflow-tooltip
        >
          <template #default="{ row }">
            {{ row.title }}
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="金额"
          width="110"
          align="right"
        >
          <template #default="{ row }">
            <b class="mono">¥{{ row.amount }}</b>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="状态"
          width="96"
          align="center"
        >
          <template #default="{ row }">
            <span
              class="status-pill"
              :class="statusTone(row.status)"
            >{{ statusLabel(row.status) }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="渠道"
          width="96"
        >
          <template #default="{ row }">
            {{ channelLabel(row.channelCode) }}
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="付款人"
          min-width="130"
        >
          <template #default="{ row }">
            <div class="user-cell">
              <b>{{ row.userNickname ?? row.username ?? '—' }}</b>
              <small v-if="row.username">{{ row.username }}</small>
            </div>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="租户"
          min-width="130"
        >
          <template #default="{ row }">
            {{ row.tenantName ?? `#${row.tenantId}` }}
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="创建时间"
          min-width="155"
        >
          <template #default="{ row }">
            <span class="mono">{{ dateTime(row.createTime) }}</span>
          </template>
        </ElTableColumn>
        <ElTableColumn
          label="操作"
          :width="isPlatform ? 230 : 90"
          align="center"
        >
          <template #default="{ row }">
            <ElButton
              link
              type="primary"
              @click.stop="openDetail(row)"
            >
              详情
            </ElButton>
            <template v-if="isPlatform">
              <ElButton
                v-if="row.status === 'PENDING'"
                v-permission="'platform:payment:order:close'"
                link
                type="danger"
                :loading="actingPayNo === row.payNo"
                @click.stop="closeOrder(row)"
              >
                关闭订单
              </ElButton>
              <ElButton
                v-if="row.status === 'PENDING'"
                v-permission="'platform:payment:order:sync'"
                link
                type="primary"
                :loading="actingPayNo === row.payNo"
                @click.stop="syncOrder(row)"
              >
                同步渠道状态
              </ElButton>
            </template>
          </template>
        </ElTableColumn>
      </ElTable>

      <div class="table-footer">
        <span>共 {{ total }} 条</span>
        <ElPagination
          v-model:current-page="pageNum"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[10, 20, 50, 100]"
          layout="sizes, prev, pager, next"
          @change="refresh"
        />
      </div>
    </ElCard>

    <ElDrawer
      v-model="detailOpen"
      size="620px"
    >
      <template #header>
        <div class="detail-head">
          <div>
            <b>支付订单详情</b>
            <span class="mono">{{ detail?.payNo }}</span>
          </div>
          <span
            v-if="detail"
            class="status-pill"
            :class="statusTone(detail.status)"
          >{{ statusLabel(detail.status) }}</span>
        </div>
      </template>

      <div
        v-if="detailLoading"
        class="detail-loading"
      >
        加载中…
      </div>
      <div
        v-else-if="detail"
        class="detail-body"
      >
        <ElDescriptions
          :column="2"
          border
        >
          <ElDescriptionsItem label="支付单号">
            <span class="mono">{{ detail.payNo }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="业务单号">
            <span class="mono">{{ detail.bizNo }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="调用方">
            {{ detail.caller }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="订单标题">
            {{ detail.title }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="金额">
            ¥{{ detail.amount }} ({{ detail.amountFen }} 分)
          </ElDescriptionsItem>
          <ElDescriptionsItem label="币种">
            {{ detail.currency }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="付款人">
            {{ detail.userNickname ?? detail.username ?? '—' }}<span v-if="detail.userId"> (#{{ detail.userId }})</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="租户">
            {{ detail.tenantName ?? `#${detail.tenantId}` }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="成功渠道">
            {{ channelLabel(detail.channelCode) }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="渠道交易号">
            <span class="mono">{{ detail.channelTradeNo ?? '—' }}</span>
          </ElDescriptionsItem>
          <ElDescriptionsItem label="创建时间">
            {{ dateTime(detail.createTime) }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="过期时间">
            {{ dateTime(detail.expireTime) }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="支付时间">
            {{ dateTime(detail.paidTime) }}
          </ElDescriptionsItem>
          <ElDescriptionsItem label="最近查询时间">
            —
          </ElDescriptionsItem>
        </ElDescriptions>

        <h4 class="records-title">
          最近渠道记录
        </h4>
        <ElTable
          :data="detail.records"
          size="small"
          border
        >
          <ElTableColumn
            label="时间"
            min-width="145"
          >
            <template #default="{ row }">
              <span class="mono">{{ dateTime(row.createTime) }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="类型"
            width="80"
          >
            <template #default="{ row }">
              {{ row.recordType }}
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="渠道"
            width="90"
          >
            <template #default="{ row }">
              {{ channelLabel(row.channelCode) }}
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="渠道状态"
            min-width="110"
            show-overflow-tooltip
          >
            <template #default="{ row }">
              {{ row.channelStatus ?? '—' }}
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="处理结果"
            width="120"
          >
            <template #default="{ row }">
              <span
                class="status-pill"
                :class="row.processResult === 'SUCCESS' ? 'success' : 'info'"
              >{{ row.processResult }}</span>
            </template>
          </ElTableColumn>
          <ElTableColumn
            label="说明"
            min-width="160"
            show-overflow-tooltip
          >
            <template #default="{ row }">
              {{ row.errorMessage ?? '—' }}
            </template>
          </ElTableColumn>
        </ElTable>
      </div>
    </ElDrawer>
  </div>
</template>

<style scoped>
.table-card :deep(.el-table__row) {
  cursor: pointer;
}

.user-cell b {
  display: block;
  color: var(--app-ink);
  font-size: 11.5px;
}

.user-cell small {
  display: block;
  margin-top: 1px;
  color: var(--app-muted);
  font-family: var(--app-font-mono);
  font-size: 9px;
}

.mono {
  font-family: var(--app-font-mono);
  font-size: 11px;
}

.detail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.detail-head b {
  display: block;
  color: var(--app-ink);
  font-size: 15px;
}

.detail-head .mono {
  display: block;
  margin-top: 3px;
  color: var(--app-muted);
}

.detail-loading {
  padding: 40px 0;
  color: var(--app-muted);
  text-align: center;
}

.detail-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.records-title {
  margin: 4px 0 0;
  color: var(--app-ink);
  font-size: 13px;
}
</style>
