package io.qaiu.preview.source;

import io.vertx.core.Future;
import io.vertx.core.Vertx;

import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * 回源地址校验。网盘直链由业务方传入，等于把出网能力交给了调用者，必须拦。
 *
 * 注意：这里只在下载前做一次解析检查，理论上仍有 DNS rebinding 窗口。
 * 要彻底封死，出网走独立 egress 代理 + 网络策略（见 README）。
 */
public final class SsrfGuard {

    private SsrfGuard() {}

    public static Future<Void> check(Vertx vertx, String rawUrl,
                                     boolean blockPrivate, Set<String> allowedHosts) {
        final URI uri;
        try {
            uri = URI.create(rawUrl);
        } catch (Exception e) {
            return Future.failedFuture(new RejectedException("invalid url"));
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https"))
            return Future.failedFuture(new RejectedException("scheme not allowed: " + scheme));

        String host = uri.getHost();
        if (host == null || host.isBlank())
            return Future.failedFuture(new RejectedException("missing host"));

        if (!allowedHosts.isEmpty() && !hostAllowed(host, allowedHosts))
            return Future.failedFuture(new RejectedException("host not in allowlist: " + host));

        if (!blockPrivate) return Future.succeededFuture();

        return vertx.executeBlocking(() -> {
            InetAddress[] addrs = InetAddress.getAllByName(host);
            for (InetAddress a : addrs) {
                if (isInternal(a))
                    throw new RejectedException("resolves to internal address: " + a.getHostAddress());
            }
            return null;
        }, false).mapEmpty();
    }

    private static boolean hostAllowed(String host, Set<String> allowed) {
        String h = host.toLowerCase(Locale.ROOT);
        for (String pattern : allowed) {
            String p = pattern.toLowerCase(Locale.ROOT);
            if (p.startsWith("*.")) {
                if (h.endsWith(p.substring(1)) || h.equals(p.substring(2))) return true;
            } else if (h.equals(p)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInternal(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress()
                || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) return true;

        byte[] b = a.getAddress();
        if (b.length == 4) {
            int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return true;   // 100.64/10 CGNAT
            if (b0 == 192 && b1 == 0) return true;                 // 192.0.0/24, 192.0.2/24
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true;  // 198.18/15 benchmark
            if (b0 >= 224) return true;                            // 组播 / 保留
        } else if (b.length == 16) {
            if ((b[0] & 0xFE) == 0xFC) return true;                // fc00::/7 ULA
            // IPv4-mapped ::ffff:a.b.c.d
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) { mapped = false; break; }
            if (mapped && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
                try {
                    return isInternal(InetAddress.getByAddress(
                            new byte[]{b[12], b[13], b[14], b[15]}));
                } catch (Exception ignored) { return true; }
            }
        }
        return false;
    }

    public static class RejectedException extends RuntimeException {
        public RejectedException(String m) { super(m); }
    }
}
