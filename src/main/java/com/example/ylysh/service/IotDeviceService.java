package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.IotDevice;

import java.util.List;

public interface IotDeviceService extends IService<IotDevice> {

    /** 按设备序列号查询，未找到返回 null */
    IotDevice findBySn(String deviceSn);

    /** 查询当前家属绑定老人的设备 */
    List<IotDevice> listByElderIds(List<Long> elderIds);
}
