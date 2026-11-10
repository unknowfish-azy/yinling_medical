package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.mapper.FamilyUserMapper;
import com.example.ylysh.service.FamilyUserService;
import org.springframework.stereotype.Service;

@Service
public class FamilyUserServiceImpl extends ServiceImpl<FamilyUserMapper, FamilyUser> implements FamilyUserService {

    @Override
    public FamilyUser findByUsername(String username) {
        return getOne(Wrappers.<FamilyUser>lambdaQuery()
                .eq(FamilyUser::getUsername, username)
                .last("LIMIT 1"));
    }
}
