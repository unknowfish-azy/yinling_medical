package com.example.ylysh.config;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 阶段 1/2 联调支持：直连本机 Nacos 开放接口，用于端到端刷新与优先级验证。
 * <p>仅测试代码使用，不参与生产构建。
 */
final class NacosTestServer {

    static final String SERVER_ADDR = "127.0.0.1:8848";
    private static final String BASE = "http://" + SERVER_ADDR + "/nacos";
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private NacosTestServer() {
    }

    /** Nacos 是否可用（不可用时相关测试应跳过，而不是失败）。 */
    static boolean available() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(BASE + "/v1/console/health/readiness"))
                    .timeout(Duration.ofSeconds(3))
                    .GET()
                    .build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 && "OK".equals(response.body());
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 发布配置，返回是否成功。
     * <p>
     * 发布后轮询开放接口直到配置可见：Open API 返回 {@code true} 只代表写入请求被接受，
     * 紧接着启动的客户端可能仍读到空配置（表现为导入成功但属性为 null）。
     * 用例 dataId 唯一，因此“可见”即为本用例刚写入的内容。
     */
    static boolean publish(String dataId, String group, String content) {
        String form = "dataId=" + encode(dataId)
                + "&group=" + encode(group)
                + "&type=yaml"
                + "&content=" + encode(content);
        if (!post("/v1/cs/configs", form)) {
            return false;
        }
        return awaitVisible(dataId, group, content);
    }

    /**
     * 轮询等待服务端内容与本次发布一致，最长 5 秒。
     * <p>
     * Nacos 写入是异步落盘的：POST 成功后立刻 GET 可能还是旧值或 404。
     * 只判断「能读到」不够——固定 dataId 上一次的旧值同样可读，
     * 此时服务端可能尚未应用本次写入，调用方会读到旧值。
     */
    private static boolean awaitVisible(String dataId, String group, String expected) {
        long deadline = System.currentTimeMillis() + 5_000;
        do {
            if (expected.equals(get(dataId, group))) {
                return true;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        } while (System.currentTimeMillis() < deadline);
        return false;
    }

    /**
     * 删除服务端配置，用于用例清理。
     * <p>测试用例复用固定 dataId 时，上一轮残留会让下一轮读到旧值；用例结束删除自己的 dataId 才能互不干扰。
     */
    static boolean remove(String dataId, String group) {
        String form = "dataId=" + encode(dataId)
                + "&group=" + encode(group)
                + "&tenant=";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(BASE + "/v1/cs/configs"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .timeout(Duration.ofSeconds(5))
                    .method("DELETE", HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200;
        } catch (Exception ex) {
            return false;
        }
    }

    /** 用例级唯一 dataId：同一 JVM、不同轮次、并发构建都不会复用同一 dataId。 */
    static String uniqueDataId(String prefix) {
        return "yinling-medguard-" + prefix + "-"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 12) + ".yml";
    }

    /** 读取配置内容，不存在时返回 null。 */
    static String get(String dataId, String group) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(BASE + "/v1/cs/configs?dataId=" + encode(dataId)
                            + "&group=" + encode(group) + "&tenant="))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return null;
            }
            String body = response.body();
            // dataId 不存在时 Nacos 返回错误 JSON，而非 YAML 内容
            return body == null || body.isEmpty() || body.trim().startsWith("{") ? null : body;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 清理 nacos-client 的本地快照。
     * <p>
     * 测试通过 Open API 直接发布配置，客户端快照不会同步更新；若不清理，
     * 客户端启动时可能读到 {@code ~/nacos/config} 中的旧值，导致用例间相互污染。
     */
    static void clearClientSnapshots() {
        Path root = Path.of(System.getProperty("user.home"), "nacos", "config");
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile)
                    .filter(NacosTestServer::isUnderSnapshotDir)
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // 快照清理失败不阻断测试
                        }
                    });
        } catch (IOException ignored) {
            // 快照目录不可用时按无快照处理
        }
    }

    /**
     * 快照文件实际位于 {@code .../snapshot/<group>/<dataId>}（部分版本还有
     * {@code encrypted-data-key/snapshot/...}），父目录是 group 而非 snapshot，
     * 因此需要向上逐级判断是否处于 snapshot 目录下。
     */
    private static boolean isUnderSnapshotDir(Path file) {
        for (Path current = file.getParent(); current != null; current = current.getParent()) {
            if (current.getFileName() != null && "snapshot".equals(current.getFileName().toString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean post(String path, String form) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(BASE + path))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 && "true".equals(response.body());
        } catch (Exception ex) {
            return false;
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
