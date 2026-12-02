import { onUnmounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { fetchCaptcha, type Captcha } from '@/api/auth';

type CaptchaState = 'loading' | 'ready' | 'failed';

/** 发送验证码的重发间隔秒数(与后端 60s 间隔闸对齐)。 */
const RESEND_SECONDS = 60;

/**
 * 认证子页(忘记密码/注册)共用的小状态机:图形验证码生命周期 + 验证码重发倒计时。
 * 与登录页 useLogin 的口径一致但互相独立:验证码 GETDEL 一次即废,发送成功后必须换新图。
 */
export function useCaptchaFlow() {
  const captcha = ref<Captcha | null>(null);
  const captchaState = ref<CaptchaState>('loading');

  const countdown = ref(0);
  const sending = ref(false);
  let countdownTimer: number | undefined;

  function stopCountdown(): void {
    if (countdownTimer !== undefined) {
      window.clearInterval(countdownTimer);
      countdownTimer = undefined;
    }
  }

  function startCountdown(): void {
    countdown.value = RESEND_SECONDS;
    stopCountdown();
    countdownTimer = window.setInterval(() => {
      countdown.value -= 1;
      if (countdown.value <= 0) stopCountdown();
    }, 1000);
  }

  onUnmounted(stopCountdown);

  /** 验证码一次即失效:加载失败或发送失败都要换新图,并清空已输入的 4 位。 */
  async function refreshCaptcha(): Promise<void> {
    captchaState.value = 'loading';
    try {
      captcha.value = await fetchCaptcha();
      captchaState.value = 'ready';
    } catch {
      captcha.value = null;
      captchaState.value = 'failed';
    }
  }

  /**
   * 发码统一收口:图形码人机闸在先;发送成功即启动倒计时并换新图。
   * 后端防枚举口径下,目标未命中也按"已发送"响应,这里照常提示。
   */
  async function sendCode(
    validate: () => Promise<boolean>,
    doSend: (captcha: Captcha) => Promise<void>,
    successText: string,
  ): Promise<void> {
    if (!captcha.value || countdown.value > 0) return;
    if (!(await validate())) return;
    sending.value = true;
    try {
      await doSend(captcha.value);
      startCountdown();
      ElMessage.success(successText);
      await refreshCaptcha();
    } catch {
      // 失败文案由 http 拦截器统一弹出(人机闸/限流/超限等);图形码可能已被消费,换新
      await refreshCaptcha();
    } finally {
      sending.value = false;
    }
  }

  return { captcha, captchaState, countdown, sending, refreshCaptcha, sendCode };
}
