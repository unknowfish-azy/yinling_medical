package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.mapper.IotDeviceMapper;
import com.example.ylysh.service.IotDeviceService;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

@Service
public class IotDeviceServiceImpl extends ServiceImpl<IotDeviceMapper, IotDevice>
        implements IotDeviceService {

    @Override
    public IotDevice findBySn(String deviceSn) {
        if (deviceSn == null || deviceSn.isBlank()) {
            return null;
        }
        return getOne(Wrappers.<IotDevice>lambdaQuery()
                .eq(IotDevice::getDeviceSn, deviceSn.trim())
                .last("LIMIT 1"));
    }

    @Override
    public List<IotDevice> listByElderIds(List<Long> elderIds) {
        if (elderIds == null || elderIds.isEmpty()) {
            return Collections.emptyList();
        }
        return list(Wrappers.<IotDevice>lambdaQuery()
                .in(IotDevice::getElderId, elderIds)
                .orderByAsc(IotDevice::getElderId)
                .orderByAsc(IotDevice::getDeviceType));
    }
}
