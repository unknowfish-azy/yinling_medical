package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.FamilyUser;

public interface FamilyUserService extends IService<FamilyUser> {

    FamilyUser findByUsername(String username);
}
