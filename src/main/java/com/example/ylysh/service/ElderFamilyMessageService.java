package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.ElderFamilyMessage;
import com.example.ylysh.mapper.ElderFamilyMessageMapper;
import org.springframework.stereotype.Service;

/**
 * 家属亲情留言：家属写、数字护士读给老人听。
 */
@Service
public class ElderFamilyMessageService
        extends ServiceImpl<ElderFamilyMessageMapper, ElderFamilyMessage> {
}
