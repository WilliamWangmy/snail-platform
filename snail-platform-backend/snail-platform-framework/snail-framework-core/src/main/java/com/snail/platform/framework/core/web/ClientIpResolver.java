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
 * 客户端 IP 的唯一取法:只在直连对端是可信代理时才读转发头,否则一律用 remoteAddr。
 * 无条件信任 X-Forwarded-For 会让风控分桶(失败计数、验证码限流、登录留痕)被伪造头绕过。
 * 解析规则:对端不可信直接返回 remoteAddr;可信则从右往左取第一个不可信跳,全链可信取最左跳。
 * Bean 由 SnailSecurityConfig 按 snail.security.trusted-proxies 构建。
 */
public final class ClientIpResolver {

    /** 代理链头,逗号分隔,最左是客户端 */
    private static final String X_FORWARDED_FOR = "X-Forwarded-For";

    /** 单跳头,Nginx 惯用 */
    private static final String X_REAL_IP = "X-Real-IP";

    /** IPv4 点分十进制形状 */
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3}\\.){3}\\d{1,3}");

    /** IPv6 字面量形状,只允许十六进制与冒号/点,杜绝主机名 */
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]+:{1}[0-9A-Fa-f:.]*");

    /** 可信代理网段,构造期解析完,运行期只做位比较 */
    private final List<Network> trusted;

    /**
     * 构造解析器并解析可信网段;非法 CIDR 抛 IllegalArgumentException,启动期 fail-fast
     *
     * @param trustedProxyCidrs 可信代理网段列表(CIDR 或单 IP),可为 null/空
     */
    public ClientIpResolver(Collection<String> trustedProxyCidrs) {
        List<Network> parsed = new ArrayList<>();
        for (String cidr : trustedProxyCidrs == null ? List.<String>of() : trustedProxyCidrs) {
            if (cidr != null && !cidr.isBlank()) {
                parsed.add(Network.parse(cidr.trim()));
            }
        }
        this.trusted = List.copyOf(parsed);
    }

    /**
     * 无可信代理的常量形态:安全构件缺席时降级到"只认 remoteAddr",不抛不空值
     *
     * @return 只认 remoteAddr 的解析器
     */
    public static ClientIpResolver remoteAddrOnly() {
        return new ClientIpResolver(List.of());
    }

    /**
     * 取本次请求的客户端 IP
     *
     * @param request 当前请求
     * @return 客户端 IP;解析不出时为 null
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
        return hops.isEmpty() ? peer : hops.get(0);
    }

    /**
     * 展开两个转发头里的所有跳,非法值丢弃
     *
     * @param request 当前请求
     * @return 按出现顺序排列的跳列表
     */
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

    /**
     * 判断 IP 是否落在可信网段内
     *
     * @param ip 已归一化的 IP 字面量
     * @return 是否可信
     */
    private boolean isTrusted(String ip) {
        return matches(ip);
    }

    /**
     * 判断 IP 是否落在本解析器登记的网段内(抓取闸门用它判"来源是否允许拉指标")
     *
     * @param ip 待判定的 IP 字面量
     * @return 是否命中任一网段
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

    /**
     * 归一化:剥空白、IPv6 方括号与 zone id;非字面量 IP 一律返回 null,不猜
     *
     * @param raw 原始字符串
     * @return IP 字面量,取不到时为 null
     */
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

    /**
     * 判断是否为合法 IP 字面量
     *
     * @param ip 待判定字符串
     * @return 是否字面量
     */
    private static boolean isLiteral(String ip) {
        return bytes(ip) != null;
    }

    /**
     * IP 字面量转可比对的字节形态:IPv4 为 4 字节,IPv4-mapped 的 IPv6 折叠回 4 字节
     *
     * @param ip IP 字面量
     * @return 字节形态,解析失败为 null
     */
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
     * IPv4-mapped 形态 ::ffff:a.b.c.d 折叠回 4 字节;只认 mapped,:: 全零不折叠(会把本机读成 0.0.0.0)
     *
     * @param v6 16 字节 IPv6 地址
     * @return 折叠出的 IPv4 4 字节,非 mapped 形态为 null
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

    /**
     * 一个 CIDR 或单个 IP(等价 /满位)
     */
    private record Network(byte[] address, int prefixBits) {

        /**
         * 解析 CIDR 串;无斜杠的单 IP 等价满位前缀
         *
         * @param cidr CIDR 或单 IP
         * @return 网络
         */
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

        /**
         * 判断地址是否落在本网段内:先比地址族与整字节,再比余位掩码
         *
         * @param other 待判定地址的字节形态
         * @return 是否包含
         */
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
