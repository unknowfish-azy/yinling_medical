package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.Elder;

public interface ElderService extends IService<Elder> {

    /** 按老人端登录账号查询老人 */
    Elder findByUsername(String username);
}
