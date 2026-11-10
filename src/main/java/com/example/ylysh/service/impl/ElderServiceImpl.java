package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.mapper.ElderMapper;
import com.example.ylysh.service.ElderService;
import org.springframework.stereotype.Service;

@Service
public class ElderServiceImpl extends ServiceImpl<ElderMapper, Elder> implements ElderService {

    @Override
    public Elder findByUsername(String username) {
        return getOne(Wrappers.<Elder>lambdaQuery().eq(Elder::getUsername, username), false);
    }
}
