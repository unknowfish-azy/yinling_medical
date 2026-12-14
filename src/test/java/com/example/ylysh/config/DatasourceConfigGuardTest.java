package com.example.ylysh.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasourceConfigGuardTest {

    private MockEnvironment env(String profile) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        environment.setProperty("spring.datasource.url", "jdbc:mysql://db:3306/ylysh_db");
        environment.setProperty("spring.datasource.username", "yinling");
        environment.setProperty("spring.datasource.password", "s3cret");
        return environment;
    }

    @Test
    @DisplayName("dev 允许空库密码：本地演示库不阻断启动")
    void devAllowsBlankPassword() {
        MockEnvironment environment = env("dev");
        environment.setProperty("spring.datasource.password", "");
        assertDoesNotThrow(() -> new DatasourceConfigGuard(environment).verifyProdDatasource());
    }

    @Test
    @DisplayName("prod 配置齐全时正常启动")
    void prodWithCompleteConfigPasses() {
        assertDoesNotThrow(() -> new DatasourceConfigGuard(env("prod")).verifyProdDatasource());
    }

    @Test
    @DisplayName("prod 空库密码：启动即失败，不再拖到首次连库报 1045")
    void prodRejectsBlankPassword() {
        MockEnvironment environment = env("prod");
        environment.setProperty("spring.datasource.password", " ");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> new DatasourceConfigGuard(environment).verifyProdDatasource());
        assertTrue(error.getMessage().contains("DB_PASSWORD"), error.getMessage());
    }

    @Test
    @DisplayName("prod 缺连接串或账号：同样启动即失败")
    void prodRejectsMissingUrlAndUsername() {
        MockEnvironment missingUrl = env("production");
        missingUrl.setProperty("spring.datasource.url", "");
        assertThrows(IllegalStateException.class,
                () -> new DatasourceConfigGuard(missingUrl).verifyProdDatasource());

        MockEnvironment missingUsername = env("prod");
        missingUsername.setProperty("spring.datasource.username", "");
        assertThrows(IllegalStateException.class,
                () -> new DatasourceConfigGuard(missingUsername).verifyProdDatasource());
    }
}