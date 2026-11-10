package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.VoiceRecord;
import com.example.ylysh.mapper.VoiceRecordMapper;
import com.example.ylysh.service.VoiceRecordService;
import org.springframework.stereotype.Service;

@Service
public class VoiceRecordServiceImpl extends ServiceImpl<VoiceRecordMapper, VoiceRecord>
        implements VoiceRecordService {
}
