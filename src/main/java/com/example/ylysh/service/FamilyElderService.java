package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyElder;

import java.util.List;
import java.util.Map;

public interface FamilyElderService extends IService<FamilyElder> {

    /** 该家属绑定的老人ID列表（仅生效中的绑定） */
    List<Long> elderIdsOf(Long userId);

    /** 绑定了该老人的家属账号ID列表（仅生效中的绑定） */
    List<Long> userIdsOfElder(Long elderId);

    /** 该家属绑定的老人详情 */
    List<Elder> eldersOf(Long userId);

    /** 直接绑定（演示数据初始化等内部场景使用），重复绑定时返回 false */
    boolean bind(Long userId, Long elderId, String relation);

    /** 解绑（内部场景使用），未绑定时返回 false */
    boolean unbind(Long userId, Long elderId);

    /** 凭绑定码申请绑定：首位家属直接成为主联系人，其余进入待确认 */
    BindOutcome bindByCode(Long userId, String bindCode, String relation);

    /** 某位家属与某位老人的绑定关系，不存在返回 null */
    FamilyElder bindingOf(Long userId, Long elderId);

    /** 是否该老人的主联系人 */
    boolean isPrimary(Long userId, Long elderId);

    /** 是否可写（只读成员不可写） */
    boolean canWrite(Long userId, Long elderId);

    /** 老人全部家属成员（含待确认与解绑冷静期），用于成员管理页 */
    List<Map<String, Object>> memberViews(Long elderId);

    /** 待主联系人确认的申请 */
    List<Map<String, Object>> pendingViews(Long elderId);

    /** 审批通过待确认的家属 */
    boolean approve(Long operatorId, Long elderId, Long targetUserId);

    /** 驳回并删除待确认申请 */
    boolean reject(Long operatorId, Long elderId, Long targetUserId);

    /** 申请解绑，进入 24 小时冷静期 */
    boolean requestUnbind(Long userId, Long elderId);

    /** 撤销解绑申请 */
    boolean cancelUnbind(Long userId, Long elderId);

    /** 主联系人将成员移出家庭组 */
    boolean removeMember(Long operatorId, Long elderId, Long targetUserId);

    /** 转让主联系人 */
    boolean transferPrimary(Long operatorId, Long elderId, Long targetUserId);

    /** 调整成员角色、紧急联系人优先级与值班状态 */
    boolean updateMember(Long operatorId, Long elderId, Long targetUserId,
                         String role, Integer priority, Boolean onDuty);

    /** 清理冷静期已到期的解绑关系 */
    int purgeExpiredUnbind();

    /** 按优先级取紧急联系人（含值班优先），limit 为联系人数上限 */
    List<Long> contactUserIds(Long elderId, int limit);

    /** 绑定结果 */
    record BindOutcome(String status, String message, Long elderId, String elderName) {
        public boolean ok() {
            return "PRIMARY".equals(status) || "PENDING".equals(status) || "REACTIVATED".equals(status);
        }
    }
}
