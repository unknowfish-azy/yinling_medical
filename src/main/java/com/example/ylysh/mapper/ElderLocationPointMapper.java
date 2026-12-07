package com.example.ylysh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.ylysh.entity.ElderLocationPoint;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public interface ElderLocationPointMapper extends BaseMapper<ElderLocationPoint> {

    /** 按天聚合定位点数量，供前端日期日历选择有轨迹的日期；演示/模拟来源不计入 */
    @Select("SELECT DATE(record_time) AS day, COUNT(*) AS total FROM elder_location_point " +
            "WHERE elder_id = #{elderId} AND record_time >= #{from} " +
            "AND (source IS NULL OR source <> #{excludeSource}) " +
            "GROUP BY DATE(record_time) ORDER BY day DESC")
    List<Map<String, Object>> countByDay(@Param("elderId") Long elderId, @Param("from") LocalDateTime from,
                                         @Param("excludeSource") String excludeSource);
}
