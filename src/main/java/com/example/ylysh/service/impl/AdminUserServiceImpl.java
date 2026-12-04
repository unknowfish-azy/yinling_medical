package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.AdminUser;
import com.example.ylysh.mapper.AdminUserMapper;
import com.example.ylysh.service.AdminUserService;
import org.springframework.stereotype.Service;

@Service
public class AdminUserServiceImpl extends ServiceImpl<AdminUserMapper, AdminUser>
        implements AdminUserService {

    @Override
    public AdminUser findByUsername(String username) {
        return getOne(Wrappers.<AdminUser>lambdaQuery()
                .eq(AdminUser::getUsername, username)
                .last("LIMIT 1"));
    }
}
