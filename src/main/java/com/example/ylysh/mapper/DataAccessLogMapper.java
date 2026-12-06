package com.example.ylysh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.ylysh.entity.DataAccessLog;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface DataAccessLogMapper extends BaseMapper<DataAccessLog> {
}