package com.example.ylysh.common;

import com.example.ylysh.dto.request.AuthLoginRequest;
import jakarta.validation.Valid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B-R1 回归：{@code @RequestBody} 强类型 DTO + {@code @Valid} 的端到端校验链路。
 * <p>
 * 缺必填字段必须落到 {@link GlobalExceptionHandler#handleMethodArgumentNotValid}，
 * 返回真实 400 与字段级提示；否则会掉进兜底分支变成 200 + 「服务暂时不可用」，
 * 前端既拿不到原因，也会把参数错误误判成服务端故障。
 */
class RequestBodyValidationTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new SampleController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("缺少必填字段返回 400 与字段提示")
    void missingFieldReturns400() throws Exception {
        mockMvc.perform(post("/sample/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1))
                .andExpect(jsonPath("$.message").value("请输入账号和密码"));
    }

    @Test
    @DisplayName("字段齐全时正常通过")
    void validBodyPasses() throws Exception {
        mockMvc.perform(post("/sample/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"abc\",\"password\":\"123456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @RestController
    static class SampleController {

        @PostMapping("/sample/login")
        public Result<Void> login(@Valid @RequestBody AuthLoginRequest body) {
            return Result.ok();
        }
    }
}
