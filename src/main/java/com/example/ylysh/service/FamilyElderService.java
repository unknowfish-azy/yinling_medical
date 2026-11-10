package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.FamilyElder;

import java.util.List;

public interface FamilyElderService extends IService<FamilyElder> {

    /** 该家属绑定的老人ID列表 */
    List<Long> elderIdsOf(Long userId);

    /** 绑定了该老人的家属账号ID列表 */
    List<Long> userIdsOfElder(Long elderId);

    /** 该家属绑定的老人详情 */
    List<Elder> eldersOf(Long userId);

    /** 绑定，重复绑定时返回 false */
    boolean bind(Long userId, Long elderId, String relation);

    /** 解绑，未绑定时返回 false */
    boolean unbind(Long userId, Long elderId);
}
