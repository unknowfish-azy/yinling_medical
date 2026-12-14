package com.example.ylysh.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 连接测试结果：只含状态、耗时与提示，不含密钥。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ApiCredentialTestResult {

    /** 是否连通并鉴权成功 */
    private boolean success;

    /** HTTP 状态码；网络异常时为 0 */
    private int httpStatus;

    /** 耗时（毫秒） */
    private long costMs;

    /** 结果说明 */
    private String message;
}
