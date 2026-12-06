package com.example.ylysh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.ylysh.entity.OperationIdempotency;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface OperationIdempotencyMapper extends BaseMapper<OperationIdempotency> {
}