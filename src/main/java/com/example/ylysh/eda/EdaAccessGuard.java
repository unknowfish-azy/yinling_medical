package com.example.ylysh.eda;

import com.example.ylysh.common.UserContext;
import com.example.ylysh.service.FamilyElderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 任务数据范围校验：所有 EDA 接口先过这里，再谈业务。
 * <p>
 * 规则与照护智能体一致——家属只能操作已绑定老人，老人只能操作自己；
 * 管理员在管理端可跨范围查看，但不能替用户提交任务。
 */
@Component
@RequiredArgsConstructor
public class EdaAccessGuard {

    private final FamilyElderService familyElderService;

    /**
     * 校验当前登录身份能否对该老人提交任务。
     *
     * @return 最终生效的 elderId
     */
    public Long requireSubmitScope(Long elderId) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new IllegalStateException("未登录，请先登录");
        }
        if (UserContext.isElder()) {
            if (elderId != null && !elderId.equals(userId)) {
                throw new IllegalStateException("无权访问该老人的数据");
            }
            return userId;
        }
        if (UserContext.isAdmin()) {
            throw new IllegalStateException("管理员不代用户提交任务，请在管理端查看任务记录");
        }
        if (UserContext.isCommunity()) {
            throw new IllegalStateException("社区端暂未开放任务提交，请在管理端查看任务记录");
        }
        List<Long> elderIds = familyElderService.elderIdsOf(userId);
        if (elderIds.isEmpty()) {
            throw new IllegalStateException("当前账号还没有绑定老人，请先在「老人绑定」中添加");
        }
        if (elderId == null) {
            return elderIds.get(0);
        }
        if (!elderIds.contains(elderId)) {
            throw new IllegalStateException("无权访问该老人的数据");
        }
        return elderId;
    }

    /**
     * 校验当前登录身份能否对该老人执行「写任务」（创建会调用写工具的任务、确认高风险步骤）。
     * <p>
     * 查看权限不等于写权限：只读成员（canWrite=false）可以提只读问题，
     * 但不能创建/确认会写入数据的任务。判定必须落在绑定关系本身的 canWrite 上，
     * 不能因为 task.userId 是提交人就默认可写。
     *
     * @return 最终生效的 elderId
     */
    public Long requireWriteScope(Long elderId) {
        Long effectiveElderId = requireSubmitScope(elderId);
        if (UserContext.isElder()) {
            return effectiveElderId;
        }
        Long userId = UserContext.getUserId();
        if (!familyElderService.canWrite(userId, effectiveElderId)) {
            throw new IllegalStateException(
                    "当前账号对该老人只有查看权限，不能提交会写入数据的任务；"
                            + "如需开药、改计划等写操作，请由有写权限的家属发起");
        }
        return effectiveElderId;
    }

    /** 查看任务：本人、本人绑定的老人、或管理员 */
    public void requireViewScope(Long userId, Long elderId) {
        if (UserContext.isAdmin()) {
            return;
        }
        Long current = UserContext.getUserId();
        if (current == null) {
            throw new IllegalStateException("未登录，请先登录");
        }
        if (current.equals(userId)) {
            return;
        }
        if (UserContext.isElder() && current.equals(elderId)) {
            return;
        }
        if (familyElderService.elderIdsOf(current).contains(elderId)) {
            return;
        }
        throw new IllegalStateException("无权查看该任务");
    }
}
