<script setup lang="ts">
import { computed, onMounted, ref, useTemplateRef } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, type FormInstance, type FormRules } from 'element-plus';
import AppIcon from '@/components/AppIcon.vue';
import PasswordHintInput from '@/components/PasswordHintInput.vue';
import {
  fetchLoginOptions,
  resetPasswordByForgot,
  sendForgotPasswordEmailCode,
  sendForgotPasswordSmsCode,
  verifyForgotPasswordCode,
  type ForgotChannel,
} from '@/api/auth';
import { passwordConfirmRules } from '@/utils/passwordFormRules';
import { useCaptchaFlow } from './useCaptchaFlow';
import './login.css';

const router = useRouter();
const formRef = useTemplateRef<FormInstance>('formRef');
const { captcha, captchaState, countdown, sending, refreshCaptcha, sendCode } = useCaptchaFlow();

/** 找回通道:phone=短信验证码;email=邮件验证码,切换即换新图形码。 */
const channel = ref<ForgotChannel>('phone');
/** 两步式流程:1=验证身份(通道+目标+验证码);2=设置新密码(验码通过后才可达)。 */
const step = ref<1 | 2>(1);
const submitting = ref(false);

const form = ref({
  target: '',
  captchaCode: '',
  code: '',
  newPassword: '',
  confirmPassword: '',
});

const PHONE_PATTERN = /^1\d{10}$/;
const EMAIL_PATTERN = /^[\w.+-]+@[\w-]+(\.[\w-]+)+$/;

const rules = computed<FormRules>(() => ({
  target: [
    { required: true, message: channel.value === 'phone' ? '请输入手机号' : '请输入邮箱', trigger: 'blur' },
    channel.value === 'phone'
      ? { pattern: PHONE_PATTERN, message: '手机号格式不正确', trigger: 'blur' }
      : { pattern: EMAIL_PATTERN, message: '邮箱格式不正确', trigger: 'blur' },
  ],
  captchaCode: [
    { required: true, message: '请输入图形验证码', trigger: 'blur' },
    { len: 4, message: '验证码为 4 位', trigger: 'blur' },
  ],
  code: [
    { required: true, message: '请输入验证码', trigger: 'blur' },
    { len: 6, message: '验证码为 6 位', trigger: 'blur' },
  ],
  ...passwordConfirmRules(() => form.value.newPassword),
}));

/** 脱敏回显:手机号留前 3 后 4,邮箱留首字符与域名。 */
const maskedTarget = computed<string>(() => {
  const t = form.value.target.trim();
  if (channel.value === 'phone' && PHONE_PATTERN.test(t)) {
    return `${t.slice(0, 3)}****${t.slice(7)}`;
  }
  const at = t.indexOf('@');
  if (at > 0) {
    return `${t.slice(0, 1)}***${t.slice(at)}`;
  }
  return t;
});

/** 切通道:换新图形码(旧码已随口径作废),清空目标与已输入的码,退回第一步。 */
async function switchChannel(next: ForgotChannel): Promise<void> {
  if (channel.value === next) return;
  channel.value = next;
  step.value = 1;
  form.value.target = '';
  form.value.captchaCode = '';
  form.value.code = '';
  await refreshCaptcha();
}

/** 发送验证码:人机闸(图形码)在先;后端防枚举,命中与否都按已发送响应。 */
async function onSendCode(): Promise<void> {
  await sendCode(
    async () => {
      const valid = await formRef.value?.validateField(['target', 'captchaCode']).catch(() => false);
      return valid === true;
    },
    (current) =>
      channel.value === 'phone'
        ? sendForgotPasswordSmsCode({
            phone: form.value.target.trim(),
            captchaKey: current.captchaKey,
            captchaCode: form.value.captchaCode.trim(),
          })
        : sendForgotPasswordEmailCode({
            email: form.value.target.trim(),
            captchaKey: current.captchaKey,
            captchaCode: form.value.captchaCode.trim(),
          }),
    channel.value === 'phone' ? '验证码已发送,请查收短信' : '验证码已发送,请查收邮件',
  );
}

/** 第一步「下一步」:预检验证码(只比对不核销),通过后才进入设置新密码界面。 */
async function verifyIdentity(): Promise<void> {
  const valid = await formRef.value?.validateField(['target', 'code']).catch(() => false);
  if (valid !== true) return;
  submitting.value = true;
  try {
    await verifyForgotPasswordCode({
      channel: channel.value,
      target: form.value.target.trim(),
      code: form.value.code.trim(),
    });
    ElMessage.success('验证通过,请设置新密码');
    step.value = 2;
  } catch {
    // 失败文案由拦截器弹出;预检不核销,修正验证码即可重试
  } finally {
    submitting.value = false;
  }
}

/** 第二步「重置密码」:验证码在此一次性核销;成功后旧会话全部吊销,回登录页。 */
async function submit(): Promise<void> {
  const valid = await formRef.value?.validateField(['newPassword', 'confirmPassword']).catch(() => false);
  if (valid !== true) return;
  submitting.value = true;
  try {
    await resetPasswordByForgot({
      channel: channel.value,
      target: form.value.target.trim(),
      code: form.value.code.trim(),
      newPassword: form.value.newPassword,
      confirmPassword: form.value.confirmPassword,
    });
    ElMessage.success('密码已重置,请使用新密码登录');
    await router.replace('/login');
  } catch {
    // 失败文案由拦截器弹出;验证码一次一用已核销或已过期,退回第一步重新取码
    form.value.code = '';
    step.value = 1;
    form.value.captchaCode = '';
    await refreshCaptcha();
  } finally {
    submitting.value = false;
  }
}

/** 第二步退回第一步:目标与验证码在 TTL 内仍有效,可修正后重新预检。 */
function backToIdentity(): void {
  step.value = 1;
  form.value.newPassword = '';
  form.value.confirmPassword = '';
}

/** 开关守卫:忘记密码总开关关闭时直敲 URL 也进不来,提示后回登录页。
 *  端点缺席(旧后端)视为开启,保持旧行为。 */
onMounted(async () => {
  try {
    const options = await fetchLoginOptions();
    if (!options.forgotPasswordEnabled) {
      ElMessage.warning('找回密码功能未开放');
      await router.replace('/login');
      return;
    }
  } catch {
    /* 端点不可达不拦:交由后端各端点的"功能未开放"闸兜底 */
  }
  void refreshCaptcha();
});
</script>

<template>
  <div class="login-page single">
    <section class="login-panel-wrap">
      <div class="login-panel">
        <div class="login-panel-top">
          <span>ACCOUNT RECOVERY</span>
          <span
            class="online"
            :class="{ warning: captchaState !== 'ready' }"
          ><i></i>{{ captchaState === 'ready' ? '认证服务正常' : captchaState === 'failed' ? '认证服务不可用' : '认证服务连接中' }}</span>
        </div>

        <h2>找回密码</h2>
        <p
          v-if="step === 1"
          class="login-lead"
        >
          通过绑定的 <b>手机号</b> 或 <b>邮箱</b> 验证身份后,即可设置新密码。
        </p>
        <p
          v-else
          class="login-lead"
        >
          身份验证已通过,请为账号设置新密码。
        </p>

        <button
          type="button"
          class="login-back"
          @click="router.replace('/login')"
        >
          <AppIcon
            name="chevron-left"
            :size="13"
          />返回登录
        </button>

        <div class="channel-tabs">
          <button
            type="button"
            :class="{ active: channel === 'phone' }"
            @click="switchChannel('phone')"
          >
            <AppIcon
              name="phone"
              :size="14"
            />手机号找回
          </button>
          <button
            type="button"
            :class="{ active: channel === 'email' }"
            @click="switchChannel('email')"
          >
            <AppIcon
              name="mail"
              :size="14"
            />邮箱找回
          </button>
        </div>

        <ElForm
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          @submit.prevent="step === 1 ? verifyIdentity() : submit()"
        >
          <template v-if="step === 1">
            <ElFormItem
              :label="channel === 'phone' ? '手机号' : '邮箱'"
              prop="target"
            >
              <ElInput
                v-model="form.target"
                size="large"
                :maxlength="channel === 'phone' ? 11 : 50"
                :autocomplete="channel === 'phone' ? 'tel' : 'email'"
                :placeholder="channel === 'phone' ? '请输入绑定的 11 位手机号' : '请输入绑定的邮箱'"
              >
                <template #prefix>
                  <AppIcon
                    :name="channel === 'phone' ? 'phone' : 'mail'"
                    :size="16"
                  />
                </template>
              </ElInput>
            </ElFormItem>

            <ElFormItem
              label="图形验证码"
              prop="captchaCode"
            >
              <div class="captcha-row">
                <ElInput
                  v-model="form.captchaCode"
                  size="large"
                  maxlength="4"
                  autocomplete="off"
                  placeholder="输入右侧 4 位验证码"
                  @keydown.enter.prevent="onSendCode"
                >
                  <template #prefix>
                    <AppIcon
                      name="shield"
                      :size="16"
                    />
                  </template>
                </ElInput>
                <button
                  type="button"
                  class="captcha-box"
                  title="点击刷新验证码"
                  @click="refreshCaptcha"
                >
                  <img
                    v-if="captcha"
                    :src="captcha.image"
                    alt="验证码"
                  />
                  <span
                    v-else
                    class="captcha-loading"
                  >{{ captchaState === 'failed' ? '点击重试' : '加载中' }}</span>
                </button>
              </div>
            </ElFormItem>

            <ElFormItem
              :label="channel === 'phone' ? '短信验证码' : '邮箱验证码'"
              prop="code"
            >
              <div class="sms-code-row">
                <ElInput
                  v-model="form.code"
                  size="large"
                  maxlength="6"
                  autocomplete="one-time-code"
                  placeholder="6 位验证码"
                  @keydown.enter.prevent="verifyIdentity"
                >
                  <template #prefix>
                    <AppIcon
                      name="bell"
                      :size="16"
                    />
                  </template>
                </ElInput>
                <ElButton
                  size="large"
                  class="send-btn"
                  native-type="button"
                  :loading="sending"
                  :disabled="countdown > 0 || !captcha"
                  @click="onSendCode"
                >
                  {{ countdown > 0 ? `${countdown}s 后重发` : '获取验证码' }}
                </ElButton>
              </div>
            </ElFormItem>

            <ElButton
              type="primary"
              size="large"
              native-type="button"
              class="login-submit"
              :loading="submitting"
              @click="verifyIdentity"
            >
              下一步:验证身份 <AppIcon
                name="chevron-right"
                :size="15"
              />
            </ElButton>
          </template>

          <template v-else>
            <div class="verified-banner">
              <AppIcon
                name="check"
                :size="14"
              />
              <span>{{ channel === 'phone' ? '手机号' : '邮箱' }} <b>{{ maskedTarget }}</b> 已通过验证</span>
            </div>

            <ElFormItem
              label="新密码"
              prop="newPassword"
            >
              <PasswordHintInput
                v-model="form.newPassword"
                size="large"
                placeholder="8-20 位,含大小写字母、数字和特殊符号"
                @keydown.enter.prevent="submit"
              >
                <template #prefix>
                  <AppIcon
                    name="lock"
                    :size="16"
                  />
                </template>
              </PasswordHintInput>
            </ElFormItem>
            <ElFormItem
              label="确认新密码"
              prop="confirmPassword"
            >
              <ElInput
                v-model="form.confirmPassword"
                type="password"
                show-password
                size="large"
                autocomplete="new-password"
                placeholder="再次输入新密码"
                @keydown.enter.prevent="submit"
              >
                <template #prefix>
                  <AppIcon
                    name="lock"
                    :size="16"
                  />
                </template>
              </ElInput>
            </ElFormItem>

            <ElButton
              type="primary"
              size="large"
              native-type="button"
              class="login-submit"
              :loading="submitting"
              @click="submit"
            >
              重置密码 <AppIcon
                name="check"
                :size="15"
              />
            </ElButton>
            <ElButton
              size="large"
              native-type="button"
              class="login-submit back-btn"
              :disabled="submitting"
              @click="backToIdentity"
            >
              <AppIcon
                name="chevron-left"
                :size="15"
              /> 上一步
            </ElButton>
          </template>
        </ElForm>

        <div class="login-foot">
          © 2026 Snail Platform
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
/* 单栏收窄布局:无品牌侧栏,面板居中(与登录页同一套设计变量) */
.login-page.single {
  grid-template-columns: 1fr;
  place-items: center;
  padding: 32px 16px;
}

.login-panel-wrap {
  width: 100%;
  max-width: 464px;
}

.channel-tabs {
  display: flex;
  gap: 8px;
  margin-bottom: 18px;
}

.channel-tabs button {
  flex: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 10px 0;
  border: 1px solid var(--app-border, rgba(0, 0, 0, 0.12));
  border-radius: 10px;
  background: transparent;
  color: var(--app-text-secondary, #64748b);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.channel-tabs button.active {
  border-color: var(--app-primary, #0f766e);
  background: color-mix(in srgb, var(--app-primary, #0f766e) 8%, transparent);
  color: var(--app-primary, #0f766e);
  font-weight: 500;
}

/* 第二步身份已验证的提示条 */
.verified-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 18px;
  padding: 10px 12px;
  border: 1px solid color-mix(in srgb, #16a34a 30%, transparent);
  border-radius: 10px;
  background: color-mix(in srgb, #16a34a 8%, transparent);
  color: #16a34a;
  font-size: 12.5px;
}

.back-btn {
  margin-top: 8px;
}
</style>
