package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.mapper.EmergencyEventMapper;
import com.example.ylysh.service.EmergencyEventService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EmergencyEventServiceImpl extends ServiceImpl<EmergencyEventMapper, EmergencyEvent>
        implements EmergencyEventService {

    /**
     * 事务边界：仅落库 emergency_event，提交后再做通知/建单。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long saveSos(EmergencyEvent event) {
        save(event);
        return event.getId();
    }
}
