package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.AdminUser;

public interface AdminUserService extends IService<AdminUser> {

    /** 按登录账号查询，未找到返回 null */
    AdminUser findByUsername(String username);
}
