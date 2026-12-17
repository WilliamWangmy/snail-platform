package com.snail.platform.function.system.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 职责:用户简要信息查询端口——跨模块取收件人/展示名的唯一合法出口,跨模块不得再触达 user 子域内部。
 * 返回的 UserBrief 是发送时刻的快照原料,消费方自行落快照列,不回查用户档案。
 * 上游:notify 等业务模块;下游:user 子域实现。
 * 口径:briefs 对不存在的/跨租户的 ID 直接缺席返回,不报错——由调用方决定部分成功的语义。
 */
public interface UserBriefPort {

    /** 按用户 ID 集取简要信息,当前租户口径;入参去重由实现处理 */
    List<UserBrief> briefs(Collection<Long> userIds);

    /** 指定租户的全部启用用户(平台公告扇出用);租户不存在/停用抛业务拒绝 */
    List<UserBrief> enabledUsersOfTenant(Long tenantId);

    /**
     * 目标租户内按用户 ID 取启用用户简要信息(支付付款人归属校验用)。
     * 口径:内部切到目标租户窗口查询;用户不存在、已停用或不属于该租户时返回 empty。
     *
     * @param tenantId 目标租户 ID,不可为 null
     * @param userId   用户 ID,可为 null(返回 empty)
     * @return 启用用户简要信息或 empty
     */
    Optional<UserBrief> briefInTenant(Long tenantId, Long userId);

    /**
     * 按用户名 / 昵称 / 手机号模糊匹配用户 ID(支付管理端订单按付款人关键字筛选用)。
     * 口径:tenantId 非 null 时限定该租户,为 null 时跨租户检索(平台面调用方需具备跨租户权限);
     * 匹配结果超过上限(500)时抛业务拒绝提示缩小关键字,避免一次拉全量。
     *
     * @param keyword  关键字,空白返回空集
     * @param tenantId 目标租户 ID,可为 null 表示跨租户
     * @return 匹配的用户 ID 列表(最多 500 个)
     */
    List<Long> searchUserIdsByKeyword(String keyword, Long tenantId);

    /**
     * 当前租户内某个角色的启用成员 ID(流程待办按候选角色扇出用);无人即空集。
     * 口径:授权行不带租户列,成员按 sys_user 的租户过滤现出——所以"他租户的同一角色"天然查不到人。
     */
    List<Long> enabledUserIdsOfRole(Long roleId);

    /**
     * 用户简要快照:认证展示名与出站通道地址的最小集合;
     * email/phone 供出站通道寻址,属平台内部流转,不进任何对外接口出参。
     */
    record UserBrief(
            /** 用户 ID */
            Long userId,
            /** 登录名 */
            String username,
            /** 显示名 */
            String nickname,
            /** 邮箱,出站邮件通道寻址 */
            String email,
            /** 手机号,出站短信通道寻址 */
            String phone,
            /** 状态:0 正常 1 停用 */
            Integer status) {
    }
}
