package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CaregiverAssessment;
import com.example.ylysh.mapper.CaregiverAssessmentMapper;
import org.springframework.stereotype.Service;

/**
 * 照护者负担评估。
 */
@Service
public class CaregiverAssessmentService
        extends ServiceImpl<CaregiverAssessmentMapper, CaregiverAssessment> {
}
