package com.snail.platform.function.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 职责:用户注册请求契约——登录名自填 + 姓名 + 手机号(短信码核验归属)+ 邮箱 + 自设口令。
 * 注册成功即归属默认租户(tenant_id=1)、分配默认租户的普通角色、状态正常免审核直接可登录。
 * 上游:注册页;下游:RegisterService。
 * 口令强度不在 DTO 层判:PasswordPolicy 是唯一裁决,DTO 的 @Size 只做同区间兜底;
 * 登录名格式(3-30 位、字符集)与服务端单点口径一致,由 RegisterService 校验。
 */
@Schema(description = "用户注册请求")
public record RegisterRequest(

        @Schema(description = "登录名,全表唯一,3-30 位,只允许字母数字下划线点@连字符", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入登录名")
        @Size(max = 30, message = "登录名过长")
        String username,

        @Schema(description = "姓名(显示名)", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入姓名")
        @Size(max = 30, message = "姓名过长")
        String nickname,

        @Schema(description = "手机号,默认租户内唯一,提交前需通过短信验证码核验", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入手机号")
        @Pattern(regexp = "1\\d{10}", message = "手机号格式不正确")
        String phone,

        @Schema(description = "邮箱,全局唯一(保证邮箱找回通道唯一命中)", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入邮箱")
        @Email(message = "邮箱格式不正确")
        @Size(max = 50, message = "邮箱过长")
        String email,

        @Schema(description = "登录口令明文,8-20 位且四类字符全含,服务端只做强度校验与 BCrypt 落库", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入密码")
        @Size(max = 64, message = "密码过长")
        String password,

        @Schema(description = "确认口令,必须与 password 一致", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请再次输入密码")
        @Size(max = 64, message = "密码过长")
        String confirmPassword,

        @Schema(description = "手机短信验证码", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "请输入短信验证码")
        @Size(max = 8, message = "验证码过长")
        String smsCode) {
}
