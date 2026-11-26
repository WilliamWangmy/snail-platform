package com.snail.platform.framework.core.web;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 职责:客户端 IP 的唯一取法——只在"直连对端本身就是可信代理"时才读转发头,否则一律用 remoteAddr。
 * 为什么不用 Hutool `JakartaServletUtil.getClientIP`:它无条件信任 X-Forwarded-For 等六个头,
 * 而认证侧的失败计数、验证码限流、登录留痕全按这个值分桶(B1-03)——直连端口任何人都能
 * 每次换一个 `XFF: 1.1.1.1`,把"单 IP 连错 5 次锁定"变成永不到位的闸。
 * 口径:可信网段空 = 应用直接暴露,永远只认 remoteAddr(安全默认,不是未配置);
 * 命中可信网段才从右往左取第一个不可信跳,全链可信时取最左跳;只认 XFF 与 X-Real-IP 两个头。
 * 上游:SnailSecurityConfig 按 `snail.security.trusted-proxies` 建 Bean;
 * 下游:认证与登录风控、操作日志切面——它们不再各自取 IP。
 */
public final class ClientIpResolver {

    /** 代理链头,逗号分隔,最左是客户端 */
    private static final String X_FORWARDED_FOR = "X-Forwarded-For";

    /** 单跳头,Nginx 惯用 */
    private static final String X_REAL_IP = "X-Real-IP";

    /** IPv4 点分十进制,逐段再判 0~255 */
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3}\\.){3}\\d{1,3}");

    /** IPv6 字面量(含内嵌 IPv4 形态);只允许十六进制与冒号/点,杜绝把主机名喂给解析器 */
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]+:{1}[0-9A-Fa-f:.]*");

    /** 可信代理网段,构造期解析完,运行期只做位比较 */
    private final List<Network> trusted;

    public ClientIpResolver(Collection<String> trustedProxyCidrs) {
        List<Network> parsed = new ArrayList<>();
        for (String cidr : trustedProxyCidrs == null ? List.<String>of() : trustedProxyCidrs) {
            if (cidr != null && !cidr.isBlank()) {
                parsed.add(Network.parse(cidr.trim()));
            }
        }
        this.trusted = List.copyOf(parsed);
    }

    /** 无可信代理的常量形态:日志切面在安全构件缺席时退化到"只认 remoteAddr",不抛不空值 */
    public static ClientIpResolver remoteAddrOnly() {
        return new ClientIpResolver(List.of());
    }

    /**
     * 取本次请求的客户端 IP。
     * 直连对端不在可信网段时,转发头一个字都不读——读了就等于把风控键交给攻击者。
     */
    public String resolve(HttpServletRequest request) {
        String peer = normalize(request.getRemoteAddr());
        if (trusted.isEmpty() || peer == null || !isTrusted(peer)) {
            return peer;
        }
        List<String> hops = forwardedHops(request);
        for (int i = hops.size() - 1; i >= 0; i--) {
            String hop = hops.get(i);
            if (!isTrusted(hop)) {
                return hop;
            }
        }
        // 整条链都是可信代理(应用在内网多层代理之后):退到最左跳,至少是代理侧看到的对外地址
        return hops.isEmpty() ? peer : hops.get(0);
    }

    /** 按出现顺序展开两个头里的所有跳,非法值丢弃而不是让整次取 IP 失败 */
    private static List<String> forwardedHops(HttpServletRequest request) {
        List<String> hops = new ArrayList<>();
        for (String header : new String[] {X_FORWARDED_FOR, X_REAL_IP}) {
            Enumeration<String> values = request.getHeaders(header);
            while (values.hasMoreElements()) {
                for (String token : values.nextElement().split(",")) {
                    String hop = normalize(token);
                    if (hop != null) {
                        hops.add(hop);
                    }
                }
            }
        }
        return hops;
    }

    private boolean isTrusted(String ip) {
        return matches(ip);
    }

    /**
     * 该 IP 是否落在本解析器登记的网段内。
     * 抓取闸门(B10-01)用它判"来源是否允许拉指标"——CIDR 解析只此一份,不再在别处重写前缀比较。
     */
    public boolean matches(String ip) {
        byte[] address = bytes(ip);
        if (address == null) {
            return false;
        }
        for (Network network : trusted) {
            if (network.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /** 剥空白、IPv6 方括号与 zone id;非字面量 IP 一律当取不到,不猜 */
    private static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || "unknown".equalsIgnoreCase(value)) {
            return null;
        }
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        int zone = value.indexOf('%');
        if (zone >= 0) {
            value = value.substring(0, zone);
        }
        return isLiteral(value) ? value : null;
    }

    private static boolean isLiteral(String ip) {
        return bytes(ip) != null;
    }

    /** 字面量 → 可比对的字节形态:IPv4 4 字节,内嵌 IPv4 的 IPv6 折叠回 4 字节 */
    private static byte[] bytes(String ip) {
        if (ip == null) {
            return null;
        }
        if (IPV4.matcher(ip).matches()) {
            for (String octet : ip.split("\\.")) {
                if (Integer.parseInt(octet) > 255) {
                    return null;
                }
            }
        } else if (!IPV6.matcher(ip).matches()) {
            return null;
        }
        try {
            InetAddress address = InetAddress.getByName(ip);
            if (address instanceof Inet4Address v4) {
                return v4.getAddress();
            }
            if (address instanceof Inet6Address v6) {
                byte[] raw = v6.getAddress();
                byte[] embedded = embeddedIpv4(raw);
                return embedded != null ? embedded : raw;
            }
            return null;
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /**
     * IPv4-mapped 形态 `::ffff:a.b.c.d` 折叠回 4 字节,其余 v6 字面量原样 16 字节比对。
     * 只认 mapped:`::a.b.c.d`(compatible)已废弃(RFC 4291),而 `::` 全零正好落进同一判据,
     * 折叠它等于把「本机」读成 0.0.0.0。不用 `Inet6Address.getEmbeddedIpv4Address()`——那是 Java 21 API,
     * 本模块按 release 17 编译(运行 JDK 21)。
     */
    private static byte[] embeddedIpv4(byte[] v6) {
        if (v6 == null || v6.length != 16) {
            return null;
        }
        for (int i = 0; i < 10; i++) {
            if (v6[i] != 0) {
                return null;
            }
        }
        if (v6[10] != (byte) 0xFF || v6[11] != (byte) 0xFF) {
            return null;
        }
        return new byte[] {v6[12], v6[13], v6[14], v6[15]};
    }

    /** 一个 CIDR 或单个 IP(等价 /满位) */
    private record Network(byte[] address, int prefixBits) {

        static Network parse(String cidr) {
            int slash = cidr.indexOf('/');
            String ip = slash < 0 ? cidr : cidr.substring(0, slash);
            byte[] bytes = bytes(ip);
            if (bytes == null) {
                throw new IllegalArgumentException("可信代理网段不是 IP 字面量: " + cidr);
            }
            int bits = bytes.length * 8;
            if (slash >= 0) {
                try {
                    int stated = Integer.parseInt(cidr.substring(slash + 1).trim());
                    if (stated < 0 || stated > bits) {
                        throw new IllegalArgumentException("可信代理网段前缀越界: " + cidr);
                    }
                    bits = stated;
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("可信代理网段前缀不是数字: " + cidr, e);
                }
            }
            return new Network(bytes, bits);
        }

        boolean contains(byte[] other) {
            if (other.length != address.length) {
                return false;
            }
            int fullBytes = prefixBits / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (address[i] != other[i]) {
                    return false;
                }
            }
            int rest = prefixBits % 8;
            if (rest == 0) {
                return true;
            }
            int mask = (0xFF << (8 - rest)) & 0xFF;
            return (address[fullBytes] & mask) == (other[fullBytes] & mask);
        }
    }
}
