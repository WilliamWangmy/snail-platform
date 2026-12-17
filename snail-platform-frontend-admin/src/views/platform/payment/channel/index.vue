<script setup lang="ts">
/** 组件名与路由 meta.viewName 对应,多页签 KeepAlive include 依此缓存。 */
defineOptions({ name: 'PlatformPaymentChannel' });
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import AppIcon from '@/components/AppIcon.vue';
import {
  listChannelConfigs,
  saveChannelConfig,
  type ChannelCode,
  type ChannelConfigSavePayload,
  type ChannelConfigVO,
} from '@/api/payment';

/** 渠道配置页:两渠道脱敏展示、编辑保存、启停/环境切换;密钥输入框只接收新值，不回显不缓存。 */
/** 两渠道脱敏配置列表(GET 恒返回 ALIPAY/WECHAT) */
const configs = ref<ChannelConfigVO[]>([]);
/** 当前选中的渠道页签 */
const active = ref<ChannelCode>('ALIPAY');
/** 配置加载在途标记 */
const loading = ref(false);
/** 保存提交在途标记 */
const saving = ref(false);
/** 加载失败提示 */
const loadError = ref('');

type SecretKey =
  | 'merchantPrivateKey'
  | 'alipayPublicKey'
  | 'wechatPublicKey'
  | 'apiV3Key'
  | 'miniappAppSecret';

interface ChannelForm {
  environment: string;
  appIdH5: string;
  appIdMiniapp: string;
  appIdApp: string;
  merchantId: string;
  merchantCertSerial: string;
  wechatPublicKeyId: string;
  merchantPrivateKey: string;
  alipayPublicKey: string;
  wechatPublicKey: string;
  apiV3Key: string;
  miniappAppSecret: string;
}

/** 表单非密字段 + 本次新输入密钥(仅内存态,保存/卸载即清) */
const form = reactive<ChannelForm>({
  environment: '',
  appIdH5: '',
  appIdMiniapp: '',
  appIdApp: '',
  merchantId: '',
  merchantCertSerial: '',
  wechatPublicKeyId: '',
  merchantPrivateKey: '',
  alipayPublicKey: '',
  wechatPublicKey: '',
  apiV3Key: '',
  miniappAppSecret: '',
});
/** 当前渠道启用开关 */
const enabled = ref(false);

/** 当前选中渠道的配置对象 */
const current = computed(() => configs.value.find((item) => item.channelCode === active.value) ?? null);

/** 各渠道环境枚举选项 */
const ENV_OPTIONS: Record<ChannelCode, Array<{ value: string; label: string }>> = {
  ALIPAY: [
    { value: 'SANDBOX', label: '沙箱环境' },
    { value: 'PROD', label: '生产环境' },
  ],
  WECHAT: [
    { value: 'TEST', label: '联调测试' },
    { value: 'PROD', label: '生产环境' },
  ],
};

/** 端形态中文标签 */
const END_LABELS: Record<string, string> = {
  H5: 'H5',
  MINIAPP: '小程序',
  APP: 'App',
};

const ALL_SECRET_KEYS: SecretKey[] = [
  'merchantPrivateKey',
  'alipayPublicKey',
  'wechatPublicKey',
  'apiV3Key',
  'miniappAppSecret',
];

/** 各渠道敏感密钥字段(仅用于输入展示与提交收集,不绑定旧值) */
const SECRET_FIELDS: Record<ChannelCode, Array<{ key: SecretKey; label: string }>> = {
  ALIPAY: [
    { key: 'merchantPrivateKey', label: '应用私钥' },
    { key: 'alipayPublicKey', label: '支付宝公钥' },
  ],
  WECHAT: [
    { key: 'merchantPrivateKey', label: '商户 API 私钥' },
    { key: 'wechatPublicKey', label: '微信支付公钥' },
    { key: 'apiV3Key', label: 'APIv3 密钥' },
    { key: 'miniappAppSecret', label: '小程序 appSecret' },
  ],
};

/** 当前渠道的密钥输入字段列表 */
const secretFields = computed(() => SECRET_FIELDS[active.value]);

/**
 * 密钥输入框占位提示:按配置状态提示留空保留或需要填写。
 *
 * @param key 密钥字段名
 * @returns 占位文案
 */
function secretPlaceholder(key: string): string {
  return current.value?.secretConfigured[key] ? '已配置，留空保持不变' : '未配置，请填写';
}

/**
 * 用后端脱敏配置填充表单非密字段并清空全部密钥输入。
 *
 * @param config 渠道脱敏配置
 */
function fillForm(config: ChannelConfigVO): void {
  form.environment = config.environment;
  form.appIdH5 = config.appIdH5 ?? '';
  form.appIdMiniapp = config.appIdMiniapp ?? '';
  form.appIdApp = config.appIdApp ?? '';
  form.merchantId = config.merchantId ?? '';
  form.merchantCertSerial = config.merchantCertSerial ?? '';
  form.wechatPublicKeyId = config.wechatPublicKeyId ?? '';
  enabled.value = config.enabled;
  clearSecrets();
}

/** 清空全部渠道密钥输入(含 KeepAlive 切页与跨渠道字段,避免明文滞留内存) */
function clearSecrets(): void {
  for (const key of ALL_SECRET_KEYS) {
    form[key] = '';
  }
}

/** 加载两渠道脱敏配置并把当前页签表单重置为服务端最新值 */
async function load(): Promise<void> {
  if (loading.value) return;
  loading.value = true;
  loadError.value = '';
  try {
    configs.value = await listChannelConfigs();
    const target = configs.value.find((item) => item.channelCode === active.value) ?? configs.value[0];
    if (target) {
      active.value = target.channelCode;
      fillForm(target);
    }
  } catch (error) {
    loadError.value = error instanceof Error ? error.message : '加载失败';
  } finally {
    loading.value = false;
  }
}

/**
 * 切换渠道页签:重新用该渠道配置填充表单并清空密钥输入。
 *
 * @param name ElTabs 页签 name
 */
function switchChannel(name: string | number): void {
  active.value = String(name) as ChannelCode;
  const config = current.value;
  if (config) fillForm(config);
  else clearSecrets();
}

/** 环境切换提示:提醒管理员同步填写对应环境凭据 */
function onEnvironmentChange(): void {
  const config = current.value;
  if (config && form.environment !== config.environment) {
    ElMessage.warning('切换环境需同步填写该环境的渠道凭据');
  }
}

/** 保存当前渠道配置:非密字段 + 仅本次新输入的密钥,成功后刷新脱敏展示并清空密钥输入 */
async function save(): Promise<void> {
  if (saving.value) return;
  saving.value = true;
  try {
    const payload: ChannelConfigSavePayload = {
      environment: form.environment,
      enabled: enabled.value,
      appIdH5: form.appIdH5.trim() || undefined,
      appIdMiniapp: form.appIdMiniapp.trim() || undefined,
      appIdApp: form.appIdApp.trim() || undefined,
      merchantId: form.merchantId.trim() || undefined,
      merchantCertSerial: form.merchantCertSerial.trim() || undefined,
      wechatPublicKeyId: form.wechatPublicKeyId.trim() || undefined,
    };
    // 密钥字段仅用户本次输入非空时提交;空值由后端保留已存密文
    const secretPayload: Partial<Record<SecretKey, string>> = {};
    for (const field of secretFields.value) {
      const value = form[field.key].trim();
      if (value) secretPayload[field.key] = value;
    }
    Object.assign(payload, secretPayload);
    const updated = await saveChannelConfig(active.value, payload);
    const index = configs.value.findIndex((item) => item.channelCode === updated.channelCode);
    if (index >= 0) configs.value[index] = updated;
    else configs.value.push(updated);
    fillForm(updated);
    ElMessage.success('渠道配置已保存并立即生效');
  } catch {
    // 错误提示由统一 axios 拦截器展示,保留表单供修改
  } finally {
    saving.value = false;
  }
}

/** 首次进入页面加载两渠道脱敏配置 */
onMounted(load);
/** KeepAlive 切走时清空全部密钥输入(组件不会卸载,必须显式清理明文) */
onDeactivated(clearSecrets);
/** KeepAlive 切回时重新拉取服务端最新配置并清空密钥 */
onActivated(() => {
  if (!loading.value) void load();
});
/** 页面真正卸载时兜底清空密钥输入 */
onBeforeUnmount(clearSecrets);
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <div class="eyebrow">
          PAYMENT CHANNELS
        </div>
        <h1>支付渠道配置</h1>
        <p>平台统一商户的支付宝 / 微信支付配置;密钥只显示已配置状态,留空保留、重填整项覆盖</p>
      </div>
      <div class="head-actions">
        <ElButton
          :loading="loading"
          @click="load"
        >
          <AppIcon
            name="refresh"
            :size="15"
          />
          刷新
        </ElButton>
      </div>
    </div>

    <ElAlert
      v-if="loadError"
      type="error"
      :title="loadError"
      :closable="false"
      show-icon
    />

    <ElCard
      v-loading="loading"
      shadow="never"
    >
      <ElTabs
        :model-value="active"
        @tab-change="switchChannel"
      >
        <ElTabPane
          v-for="item in configs"
          :key="item.channelCode"
          :label="`${item.channelName} · ${item.enabled ? '已启用' : '未启用'}`"
          :name="item.channelCode"
        />
      </ElTabs>

      <template v-if="current">
        <div class="channel-summary">
          <div class="summary-item">
            <span>回调地址(只读)</span>
            <b class="mono">{{ current.notifyUrl }}</b>
          </div>
          <div class="summary-item">
            <span>按端可用性</span>
            <div class="ready-row">
              <span
                v-for="(ready, end) in current.perEndReady"
                :key="end"
                class="status-pill"
                :class="ready ? 'success' : 'info'"
              >
                {{ END_LABELS[end] ?? end }} {{ ready ? '可用' : '不可用' }}
              </span>
            </div>
          </div>
          <div class="summary-item">
            <span>配置版本</span>
            <b class="mono">v{{ current.configVersion }}</b>
          </div>
        </div>

        <ElForm
          class="config-form"
          label-width="150px"
        >
          <ElFormItem label="启用状态">
            <ElSwitch v-model="enabled" />
            <span class="hint">
              禁用即不可发起新支付，不影响已有订单回调 / 查单 / 关闭
            </span>
          </ElFormItem>
          <ElFormItem label="环境">
            <ElSelect
              v-model="form.environment"
              style="width: 220px"
              @change="onEnvironmentChange"
            >
              <ElOption
                v-for="opt in ENV_OPTIONS[active]"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </ElSelect>
          </ElFormItem>
          <ElFormItem label="H5 appId">
            <ElInput
              v-model="form.appIdH5"
              placeholder="手机网站支付 / 微信 H5 应用标识"
              clearable
            />
          </ElFormItem>
          <ElFormItem
            v-if="active === 'WECHAT'"
            label="小程序 appId"
          >
            <ElInput
              v-model="form.appIdMiniapp"
              placeholder="微信小程序 appId"
              clearable
            />
          </ElFormItem>
          <ElFormItem label="App appId">
            <ElInput
              v-model="form.appIdApp"
              placeholder="App 支付应用标识"
              clearable
            />
          </ElFormItem>
          <ElFormItem label="商户号">
            <ElInput
              v-model="form.merchantId"
              placeholder="微信 mchid / 支付宝可选商户标识"
              clearable
            />
          </ElFormItem>
          <template v-if="active === 'WECHAT'">
            <ElFormItem label="商户证书序列号">
              <ElInput
                v-model="form.merchantCertSerial"
                placeholder="商户 API 证书序列号"
                clearable
              />
            </ElFormItem>
            <ElFormItem label="微信支付公钥 ID">
              <ElInput
                v-model="form.wechatPublicKeyId"
                placeholder="PUB_KEY_ID_ 开头"
                clearable
              />
            </ElFormItem>
          </template>
          <ElFormItem
            v-for="field in secretFields"
            :key="field.key"
            :label="field.label"
          >
            <ElInput
              v-model="form[field.key]"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="secretPlaceholder(field.key)"
            />
          </ElFormItem>
          <ElFormItem>
            <ElButton
              v-permission="'platform:payment:channel:update'"
              type="primary"
              :loading="saving"
              @click="save"
            >
              <AppIcon
                name="check"
                :size="14"
              />
              保存配置
            </ElButton>
            <span class="hint">
              保存后立即生效;不提供清除密钥按钮
            </span>
          </ElFormItem>
        </ElForm>
      </template>
    </ElCard>
  </div>
</template>

<style scoped>
.channel-summary {
  display: grid;
  grid-template-columns: minmax(260px, 2fr) minmax(260px, 1.4fr) 100px;
  gap: 14px;
  margin-bottom: 18px;
  padding: 14px 16px;
  border: 1px solid var(--app-line);
  border-radius: 12px;
  background: var(--app-soft);
}

.summary-item > span {
  display: block;
  margin-bottom: 5px;
  color: var(--app-muted);
  font-size: 10px;
}

.summary-item b {
  display: block;
  color: var(--app-ink);
  font-size: 12px;
  word-break: break-all;
}

.summary-item .mono {
  font-family: var(--app-font-mono);
  font-weight: 500;
}

.ready-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.config-form {
  max-width: 760px;
}

.hint {
  margin-left: 10px;
  color: var(--app-muted);
  font-size: 11px;
}

@media (max-width: 1000px) {
  .channel-summary {
    grid-template-columns: 1fr;
  }
}
</style>
