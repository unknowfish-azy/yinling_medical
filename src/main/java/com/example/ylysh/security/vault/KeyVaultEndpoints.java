package com.example.ylysh.security.vault;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * 上游端点安全校验：密钥外发的最后一道闸门。
 * <p>
 * 规则：
 * <ul>
 *   <li>只允许 {@code https://}，杜绝明文外发密钥；</li>
 *   <li>主机名必须存在，拒绝 localhost / *.local / *.internal 等伪内网名；</li>
 *   <li>解析后的地址拒绝环回、内网、链路本地、组播与通配地址（防 SSRF）；</li>
 *   <li>转发路径必须是相对路径，禁止用 path 参数夹带完整 URL 绕过端点校验。</li>
 * </ul>
 * 该类无状态，可在创建/更新凭证、连接测试与中转转发前重复调用（纵深防御）。
 */
public final class KeyVaultEndpoints {

    private KeyVaultEndpoints() {
    }

    /**
     * 校验端点合法，返回去尾斜杠的规范形式；非法时抛 {@link IllegalArgumentException}。
     */
    public static String requireHttps(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("接口地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(endpoint.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("接口地址格式非法");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("接口地址必须使用 https，禁止明文外发密钥");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("接口地址缺少主机名");
        }
        rejectPseudoInternalHost(host);
        rejectInternalAddress(host);
        String normalized = endpoint.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * 校验并拼接转发路径：path 必须是以 / 开头的相对路径，且不含 {@code ..} 段。
     */
    public static String joinPath(String endpoint, String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("转发路径不能为空");
        }
        if (!path.startsWith("/")) {
            throw new IllegalArgumentException("转发路径必须以 / 开头");
        }
        if (path.contains("://") || hasParentTraversal(path)) {
            throw new IllegalArgumentException("转发路径非法，禁止绝对地址或目录穿越");
        }
        return requireHttps(endpoint) + path;
    }

    private static boolean hasParentTraversal(String path) {
        String[] segments = path.split("/");
        for (String segment : segments) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static void rejectPseudoInternalHost(String host) {
        String lower = host.toLowerCase();
        if (lower.equals("localhost") || lower.endsWith(".localhost")
                || lower.endsWith(".local") || lower.endsWith(".internal")
                || lower.endsWith(".lan") || lower.endsWith(".home.arpa")) {
            throw new IllegalArgumentException("接口地址不能使用内网保留域名");
        }
    }

    private static void rejectInternalAddress(String host) {
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("接口地址无法解析，拒绝连接");
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("接口地址无法解析，拒绝连接");
        }
        for (InetAddress address : addresses) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                    || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                    || address.isMulticastAddress()) {
                throw new IllegalArgumentException("接口地址指向内网/保留网段，拒绝转发");
            }
        }
    }
}
