package com.example.ylysh.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.example.ylysh.entity.EmergencyEvent;

public interface EmergencyEventService extends IService<EmergencyEvent> {

    /**
     * 事务内落库一条 SOS 事件并返回主键。
     * <p>
     * 事务边界只包写库：SSE 推送、短信/电话通知、社区建单一律在事务提交后执行，
     * 避免长事务包裹外部调用；通知/建单失败通过 updateById 回写状态，保证可追踪、可补偿。
     */
    Long saveSos(EmergencyEvent event);
}
