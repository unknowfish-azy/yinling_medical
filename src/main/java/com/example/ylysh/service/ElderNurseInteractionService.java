package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.ElderNurseInteraction;
import com.example.ylysh.mapper.ElderNurseInteractionMapper;
import org.springframework.stereotype.Service;

/**
 * 数字护士交互留痕与满意度。
 */
@Service
public class ElderNurseInteractionService
        extends ServiceImpl<ElderNurseInteractionMapper, ElderNurseInteraction> {
}
