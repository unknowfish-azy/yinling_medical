package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.mapper.IotEventMapper;
import com.example.ylysh.service.IotEventService;
import org.springframework.stereotype.Service;

@Service
public class IotEventServiceImpl extends ServiceImpl<IotEventMapper, IotEvent>
        implements IotEventService {
}
