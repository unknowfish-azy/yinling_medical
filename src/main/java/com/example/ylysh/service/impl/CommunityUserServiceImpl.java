package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.mapper.CommunityUserMapper;
import com.example.ylysh.service.CommunityUserService;
import org.springframework.stereotype.Service;

@Service
public class CommunityUserServiceImpl extends ServiceImpl<CommunityUserMapper, CommunityUser>
        implements CommunityUserService {

    @Override
    public CommunityUser findByUsername(String username) {
        return getOne(Wrappers.<CommunityUser>lambdaQuery()
                .eq(CommunityUser::getUsername, username)
                .last("LIMIT 1"));
    }
}
