package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.ElderReminder;
import com.example.ylysh.mapper.ElderReminderMapper;
import org.springframework.stereotype.Service;

/**
 * 家属主动提醒：家属发起、老人端数字护士朗读、老人确认后回执。
 */
@Service
public class ElderReminderService extends ServiceImpl<ElderReminderMapper, ElderReminder> {
}
