package com.snail.platform.function.auth.service;

import com.snail.platform.framework.redis.SnailRateGuard;
import java.security.SecureRandom;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 职责:邮件验证码(密码找回通道)的生成、登记、一次性核销、错码穷举计数与发送限流闸。
 * 形态镜像 SmsCaptchaService,键尺换成邮箱地址:答案只存 Valkey 不落表不落日志,
 * 取回即删(GETDEL)防重放,发送侧三道闸(60s 间隔/邮箱日额/IP 日额)按尝试计账失败不退额度。
 * 上游:ForgotPasswordService 的邮件找回链;下游:StringRedisTemplate 答案位、SnailRateGuard 计数桶。
 * 口径:6 位纯数字(SecureRandom),5 分钟有效;同一邮箱重发即覆盖旧码——用户手里永远只有最新一码。
 */
@Service
public class MailCaptchaService {

    /** Valkey 答案键前缀 */
    private static final String KEY_CODE_PREFIX = "snail:auth:mail:";

    /** 错码失败计数前缀:来源 IP + 邮箱 */
    private static final String KEY_FAIL_PREFIX = "snail:auth:mail-fail:";

    /** 验证码有效期 */
    private static final Duration CODE_TTL = Duration.ofMinutes(5);

    /** 验证码位数 */
    private static final int CODE_LENGTH = 6;

    /** 错码失败窗口与阈值:十分钟 10 次,和账号锁定互不干扰 */
    private static final Duration FAIL_WINDOW = Duration.ofMinutes(10);
    private static final int MAX_FAILS_PER_WINDOW = 10;

    /** 同一邮箱的发送间隔:60 秒 1 封 */
    private static final Duration SEND_INTERVAL_WINDOW = Duration.ofMinutes(1);
    private static final String KEY_INTERVAL_PREFIX = "snail:auth:mail-interval:";

    /** 同一邮箱的日发送额度:24 小时 10 封 */
    private static final Duration MAIL_DAILY_WINDOW = Duration.ofHours(24);
    private static final int MAX_SEND_PER_MAIL_DAILY = 10;
    private static final String KEY_MAIL_DAILY_PREFIX = "snail:auth:mail-daily:";

    /** 同一来源 IP 的日发送额度:24 小时 20 封 */
    private static final Duration IP_DAILY_WINDOW = Duration.ofHours(24);
    private static final int MAX_SEND_PER_IP_DAILY = 20;
    private static final String KEY_IP_DAILY_PREFIX = "snail:auth:mail-ip-daily:";

    /** 超限统一文案:与短信口径同构,不区分命中哪道闸 */
    public static final String SEND_FREQUENT_MESSAGE = "邮件发送过于频繁,请稍后再试";

    /** 随机源:验证码唯一随机性所在,复用同一实例 */
    private final SecureRandom random = new SecureRandom();

    /** Redis 存取模板 */
    private final StringRedisTemplate redisTemplate;

    /** 错码穷举计数与发送限流计数 */
    private final SnailRateGuard rateGuard;

    public MailCaptchaService(StringRedisTemplate redisTemplate, SnailRateGuard rateGuard) {
        this.redisTemplate = redisTemplate;
        this.rateGuard = rateGuard;
    }

    /**
     * 生成验证码并登记答案;调用方在通过全部发送闸、确认要真实发送时调用,
     * 码值只在返回值里出现一次(进邮件正文),任何日志不得输出。
     */
    public String issue(String email) {
        String code = String.format("%0" + CODE_LENGTH + "d", random.nextInt(1_000_000));
        redisTemplate.opsForValue().set(KEY_CODE_PREFIX + email, code, CODE_TTL);
        return code;
    }

    /**
     * 核销式校验:GETDEL 原子取回即删,同一码无论对错只可能被取到一次。
     * 失败按 IP+邮箱计数,超限后不再比对答案;通过即清零该来源的历史失败。
     */
    public void verify(String ip, String email, String code) {
        String failKey = KEY_FAIL_PREFIX + clientKey(ip) + ":" + email;
        if (rateGuard.isLocked(failKey, MAX_FAILS_PER_WINDOW)) {
            throw new LoginRejects.Credential("验证码错误次数过多,请稍后再试");
        }
        if (code == null || code.isBlank()) {
            countFail(failKey);
            throw new LoginRejects.Credential("请输入邮箱验证码");
        }
        String cached = redisTemplate.opsForValue().getAndDelete(KEY_CODE_PREFIX + email);
        if (cached == null) {
            countFail(failKey);
            throw new LoginRejects.Credential("验证码已过期,请重新获取");
        }
        if (!cached.equals(code.trim())) {
            countFail(failKey);
            throw new LoginRejects.Credential("验证码错误");
        }
        rateGuard.clear(failKey);
    }

    /**
     * 预检(只比对不核销):两步式找回的第一步验码用——码在这里不删除,
     * 仍保持有效,第二步重置时才经 verify 做一次性核销。错码照常按 IP+邮箱计数防穷举。
     */
    public void verifyPeek(String ip, String email, String code) {
        String failKey = KEY_FAIL_PREFIX + clientKey(ip) + ":" + email;
        if (rateGuard.isLocked(failKey, MAX_FAILS_PER_WINDOW)) {
            throw new LoginRejects.Credential("验证码错误次数过多,请稍后再试");
        }
        if (code == null || code.isBlank()) {
            countFail(failKey);
            throw new LoginRejects.Credential("请输入邮箱验证码");
        }
        String cached = redisTemplate.opsForValue().get(KEY_CODE_PREFIX + email);
        if (cached == null) {
            countFail(failKey);
            throw new LoginRejects.Credential("验证码已过期,请重新获取");
        }
        if (!cached.equals(code.trim())) {
            countFail(failKey);
            throw new LoginRejects.Credential("验证码错误");
        }
        rateGuard.clear(failKey);
    }

    /**
     * 发送侧三道限流闸(人机闸归 CaptchaService,在调用方先行):同邮箱 60 秒 1 封、
     * 邮箱日额 10 封、IP 日额 20 封。按尝试计账——闸一过就记数,后面的定位/发送失败不退还额度;
     * 超限统一文案,不区分命中哪道闸。
     */
    public void checkSendQuota(String ip, String email) {
        String intervalKey = KEY_INTERVAL_PREFIX + email;
        if (rateGuard.isLocked(intervalKey, 1)) {
            throw new LoginRejects.Credential(SEND_FREQUENT_MESSAGE);
        }
        rateGuard.record(intervalKey, SEND_INTERVAL_WINDOW);
        String mailDailyKey = KEY_MAIL_DAILY_PREFIX + email;
        if (rateGuard.isLocked(mailDailyKey, MAX_SEND_PER_MAIL_DAILY)) {
            throw new LoginRejects.Credential(SEND_FREQUENT_MESSAGE);
        }
        rateGuard.record(mailDailyKey, MAIL_DAILY_WINDOW);
        String ipDailyKey = KEY_IP_DAILY_PREFIX + clientKey(ip);
        if (rateGuard.isLocked(ipDailyKey, MAX_SEND_PER_IP_DAILY)) {
            throw new LoginRejects.Credential(SEND_FREQUENT_MESSAGE);
        }
        rateGuard.record(ipDailyKey, IP_DAILY_WINDOW);
    }

    private void countFail(String failKey) {
        rateGuard.record(failKey, FAIL_WINDOW);
    }

    /** 来源键:空值归一成 unknown,避免拼出前缀相同的歧义键 */
    private static String clientKey(String ip) {
        return ip == null || ip.isBlank() ? "unknown" : ip;
    }
}
