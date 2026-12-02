<script setup lang="ts">
import { onMounted, ref, useTemplateRef } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, type FormInstance, type FormRules } from 'element-plus';
import AppIcon from '@/components/AppIcon.vue';
import PasswordHintInput from '@/components/PasswordHintInput.vue';
import { fetchLoginOptions, registerAccount, sendRegisterSmsCode } from '@/api/auth';
import { passwordConfirmRules } from '@/utils/passwordFormRules';
import { useCaptchaFlow } from './useCaptchaFlow';
import './login.css';

const router = useRouter();
const formRef = useTemplateRef<FormInstance>('formRef');
const { captcha, captchaState, countdown, sending, refreshCaptcha, sendCode } = useCaptchaFlow();

const submitting = ref(false);

const form = ref({
  username: '',
  nickname: '',
  phone: '',
  email: '',
  captchaCode: '',
  smsCode: '',
  newPassword: '',
  confirmPassword: '',
});

const rules: FormRules = {
  username: [
    { required: true, message: '请输入登录名', trigger: 'blur' },
    { min: 3, max: 30, message: '登录名长度需 3-30 位', trigger: 'blur' },
    { pattern: /^[A-Za-z0-9_.@-]+$/, message: '只允许字母、数字、下划线、点、@、连字符', trigger: 'blur' },
  ],
  nickname: [
    { required: true, message: '请输入姓名', trigger: 'blur' },
    { max: 30, message: '姓名过长', trigger: 'blur' },
  ],
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    { pattern: /^1\d{10}$/, message: '手机号格式不正确', trigger: 'blur' },
  ],
  email: [
    { required: true, message: '请输入邮箱', trigger: 'blur' },
    { type: 'email', message: '邮箱格式不正确', trigger: 'blur' },
    { max: 50, message: '邮箱过长', trigger: 'blur' },
  ],
  captchaCode: [
    { required: true, message: '请输入图形验证码', trigger: 'blur' },
    { len: 4, message: '验证码为 4 位', trigger: 'blur' },
  ],
  smsCode: [
    { required: true, message: '请输入短信验证码', trigger: 'blur' },
    { len: 6, message: '短信验证码为 6 位', trigger: 'blur' },
  ],
  ...passwordConfirmRules(() => form.value.newPassword),
};

/** 发送注册验证码:人机闸(图形码)在先;后端不预检占用,占用在提交步反馈。 */
async function onSendCode(): Promise<void> {
  await sendCode(
    async () => {
      const valid = await formRef.value?.validateField(['phone', 'captchaCode']).catch(() => false);
      return valid === true;
    },
    (current) =>
      sendRegisterSmsCode({
        phone: form.value.phone.trim(),
        captchaKey: current.captchaKey,
        captchaCode: form.value.captchaCode.trim(),
      }),
    '验证码已发送,请查收短信',
  );
}

/** 提交注册:成功即归属默认租户、免审核,提示后回登录页。 */
async function submit(): Promise<void> {
  const valid = await formRef.value?.validate().catch(() => false);
  if (!valid) return;
  submitting.value = true;
  try {
    await registerAccount({
      username: form.value.username.trim(),
      nickname: form.value.nickname.trim(),
      phone: form.value.phone.trim(),
      email: form.value.email.trim(),
      password: form.value.newPassword,
      confirmPassword: form.value.confirmPassword,
      smsCode: form.value.smsCode.trim(),
    });
    ElMessage.success('注册成功,请登录');
    await router.replace('/login');
  } catch {
    // 占用/格式类失败文案由拦截器弹出;短信码一次一用已核销,清空等重新获取
    form.value.smsCode = '';
  } finally {
    submitting.value = false;
  }
}

/** 开关守卫:开放注册总开关关闭时直敲 URL 也进不来,提示后回登录页。
 *  端点缺席(旧后端)视为开启,保持旧行为。 */
onMounted(async () => {
  try {
    const options = await fetchLoginOptions();
    if (!options.registerEnabled) {
      ElMessage.warning('注册功能未开放');
      await router.replace('/login');
      return;
    }
  } catch {
    /* 端点不可达不拦:交由后端注册端点的"功能未开放"闸兜底 */
  }
  void refreshCaptcha();
});
</script>

<template>
  <div class="login-page single">
    <section class="login-panel-wrap">
      <div class="login-panel">
        <div class="login-panel-top">
          <span>CREATE ACCOUNT</span>
          <span
            class="online"
            :class="{ warning: captchaState !== 'ready' }"
          ><i></i>{{ captchaState === 'ready' ? '认证服务正常' : captchaState === 'failed' ? '认证服务不可用' : '认证服务连接中' }}</span>
        </div>

        <h2>注册账号</h2>
        <p class="login-lead">
          注册后加入 <b>默认租户</b>,成功即可直接登录。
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

        <ElForm
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          @submit.prevent="submit"
        >
          <ElFormItem
            label="登录名"
            prop="username"
          >
            <ElInput
              v-model="form.username"
              size="large"
              maxlength="30"
              autocomplete="username"
              placeholder="3-30 位,登录使用,注册后不可修改"
              @keydown.enter.prevent="submit"
            >
              <template #prefix>
                <AppIcon
                  name="user"
                  :size="16"
                />
              </template>
            </ElInput>
          </ElFormItem>
          <ElFormItem
            label="姓名"
            prop="nickname"
          >
            <ElInput
              v-model="form.nickname"
              size="large"
              maxlength="30"
              placeholder="请输入真实姓名"
              @keydown.enter.prevent="submit"
            >
              <template #prefix>
                <AppIcon
                  name="users"
                  :size="16"
                />
              </template>
            </ElInput>
          </ElFormItem>

          <ElFormItem
            label="手机号"
            prop="phone"
          >
            <div class="sms-code-row">
              <ElInput
                v-model="form.phone"
                size="large"
                maxlength="11"
                autocomplete="tel"
                placeholder="请输入 11 位手机号"
              >
                <template #prefix>
                  <AppIcon
                    name="phone"
                    :size="16"
                  />
                </template>
              </ElInput>
            </div>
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
            label="短信验证码"
            prop="smsCode"
          >
            <div class="sms-code-row">
              <ElInput
                v-model="form.smsCode"
                size="large"
                maxlength="6"
                autocomplete="one-time-code"
                placeholder="6 位短信验证码"
                @keydown.enter.prevent="submit"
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

          <ElFormItem
            label="邮箱"
            prop="email"
          >
            <ElInput
              v-model="form.email"
              size="large"
              maxlength="50"
              autocomplete="email"
              placeholder="用于找回密码,注册后不可重复绑定"
              @keydown.enter.prevent="submit"
            >
              <template #prefix>
                <AppIcon
                  name="mail"
                  :size="16"
                />
              </template>
            </ElInput>
          </ElFormItem>

          <ElFormItem
            label="密码"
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
            label="确认密码"
            prop="confirmPassword"
          >
            <ElInput
              v-model="form.confirmPassword"
              type="password"
              show-password
              size="large"
              autocomplete="new-password"
              placeholder="再次输入密码"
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
            注册 <AppIcon
              name="user-plus"
              :size="15"
            />
          </ElButton>
        </ElForm>

        <div class="login-foot">
          © 2026 Snail Platform
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.login-page.single {
  grid-template-columns: 1fr;
  place-items: center;
  padding: 32px 16px;
}

.login-panel-wrap {
  width: 100%;
  max-width: 464px;
}
</style>
