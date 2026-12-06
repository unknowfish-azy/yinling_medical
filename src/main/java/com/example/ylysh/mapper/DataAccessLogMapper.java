package com.example.ylysh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.ylysh.entity.DataAccessLog;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface DataAccessLogMapper extends BaseMapper<DataAccessLog> {

    /**
     * OPT-05：审计批量写入。复用 MyBatis-Plus 内置 {@code insert(Collection)} 批处理能力，
     * 由 {@code AuthorizationService} 的定时缓冲统一调用，避免读接口逐条写库。
     *
     * @return 实际处理的条数；空列表返回 0
     */
    default int insertBatch(List<DataAccessLog> logs) {
        if (logs == null || logs.isEmpty()) {
            return 0;
        }
        return insert(logs).size();
    }
}
