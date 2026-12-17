import type { PaymentTerminal, PaymentLaunchVO } from '@/api/payment';

/**
 * 职责:移动端支付平台适配层——唯一允许条件编译与调用 uni.login / uni.requestPayment 的文件。
 * 口径:平台差异全部收敛在此;业务页面只按服务端返回的载荷类型调用本层,不拼渠道字段、不裁决结果。
 */

export interface LaunchOutcome {
  outcome: 'SUCCESS' | 'CANCELLED' | 'FAILED';
  message?: string;
}

/** 当前端形态:由编译平台决定,业务页面只把该值传给后端接口 */
export function currentTerminal(): PaymentTerminal {
  // #ifdef MP-WEIXIN
  return 'MINIAPP';
  // #endif
  // #ifdef APP-PLUS
  return 'APP';
  // #endif
  // #ifdef H5
  return 'H5';
  // #endif
  return 'H5';
}

/** 从 uni.requestPayment 失败回调中判断是否用户取消 */
function isCancelled(error: unknown): boolean {
  const errMsg = (error as { errMsg?: string } | undefined)?.errMsg ?? '';
  return errMsg.toLowerCase().includes('cancel');
}

/** 包装 uni.requestPayment:统一返回 SUCCESS / CANCELLED / FAILED,不以客户端成功当支付结果 */
function requestPayment(options: Record<string, unknown>): Promise<LaunchOutcome> {
  return new Promise((resolve) => {
    uni.requestPayment({
      ...(options as unknown as UniApp.RequestPaymentOptions),
      success: () => resolve({ outcome: 'SUCCESS' }),
      fail: (error: unknown) => {
        if (isCancelled(error)) {
          resolve({ outcome: 'CANCELLED', message: '已取消支付' });
        } else {
          resolve({ outcome: 'FAILED', message: '支付未完成，请稍后重试' });
        }
      },
    });
  });
}

/**
 * 按服务端载荷类型拉起支付:
 * H5 浏览器跳转 payUrl;支付宝 App 传 orderStr;微信小程序传顶层参数;微信 App 传小写键 orderInfo 对象。
 *
 * @param payload 服务端 PaymentLaunchVO
 * @returns 拉起结果(客户端成功仅作体验提示,最终以结果页服务端查询为准)
 */
export async function launchPayment(payload: PaymentLaunchVO): Promise<LaunchOutcome> {
  switch (payload.payloadType) {
    case 'H5_REDIRECT': {
      // #ifdef H5
      if (!payload.payUrl) {
        return { outcome: 'FAILED', message: '支付地址为空' };
      }
      window.location.assign(payload.payUrl);
      return { outcome: 'SUCCESS' };
      // #endif
      // #ifndef H5
      return { outcome: 'FAILED', message: '当前端不支持 H5 跳转支付' };
      // #endif
    }
    case 'ALIPAY_APP': {
      if (!payload.orderStr) return { outcome: 'FAILED', message: '支付参数缺失' };
      return requestPayment({ provider: 'alipay', orderInfo: payload.orderStr });
    }
    case 'WECHAT_MINIAPP': {
      if (!payload.paySign || !payload.packageValue || !payload.timeStamp) {
        return { outcome: 'FAILED', message: '支付参数缺失' };
      }
      // 微信小程序调起使用顶层参数,不使用 orderInfo
      return requestPayment({
        provider: 'wxpay',
        timeStamp: payload.timeStamp,
        nonceStr: payload.nonceStr ?? '',
        package: payload.packageValue,
        signType: payload.signType ?? 'RSA',
        paySign: payload.paySign,
      });
    }
    case 'WECHAT_APP': {
      if (!payload.prepayId || !payload.sign) {
        return { outcome: 'FAILED', message: '支付参数缺失' };
      }
      // App 微信支付 orderInfo 使用小写键对象(以 uni-app 文档/真机为准)
      const orderInfo = {
        appid: payload.appId ?? '',
        partnerid: payload.partnerId ?? '',
        prepayid: payload.prepayId,
        package: payload.packageValue ?? 'Sign=WXPay',
        noncestr: payload.nonceStr ?? '',
        timestamp: payload.timeStamp ?? '',
        sign: payload.sign,
      };
      return requestPayment({ provider: 'wxpay', orderInfo });
    }
    default:
      return { outcome: 'FAILED', message: '不支持的支付方式' };
  }
}

/**
 * 获取微信小程序登录 code(仅微信小程序端可用)。
 * @returns 微信临时 code
 */
export function getWechatMiniappCode(): Promise<string> {
  return new Promise((resolve, reject) => {
    // #ifdef MP-WEIXIN
    uni.login({
      provider: 'weixin',
      success: (result) => {
        if (result.code) resolve(result.code);
        else reject(new Error('获取微信授权失败，请重试'));
      },
      fail: () => reject(new Error('获取微信授权失败，请重试')),
    });
    // #endif
    // #ifndef MP-WEIXIN
    reject(new Error('当前端不支持微信小程序授权'));
    // #endif
  });
}
