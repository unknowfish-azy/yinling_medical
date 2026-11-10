package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.CommunityUser;

public interface CommunityUserService extends IService<CommunityUser> {

    /** 按登录账号查询，未找到返回 null */
    CommunityUser findByUsername(String username);
}
