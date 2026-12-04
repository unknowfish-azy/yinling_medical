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
