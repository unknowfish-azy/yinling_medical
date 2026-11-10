package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.EmergencyEvent;
import com.example.ylysh.mapper.EmergencyEventMapper;
import com.example.ylysh.service.EmergencyEventService;
import org.springframework.stereotype.Service;

@Service
public class EmergencyEventServiceImpl extends ServiceImpl<EmergencyEventMapper, EmergencyEvent>
        implements EmergencyEventService {
}
