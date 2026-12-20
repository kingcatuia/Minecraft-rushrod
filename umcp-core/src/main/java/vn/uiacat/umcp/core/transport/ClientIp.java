package vn.uiacat.umcp.core.transport;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Works out which client address a request really came from. {@code X-Forwarded-For} is only believed when the
 * TCP peer is one of the configured trusted proxies, and then only the part the trusted proxies appended is
 * skipped (the right-most address that is not a trusted proxy wins), so a client cannot forge its own address.
 */
public final class ClientIp {
    private final List<Cidr> trusted;

    /** @throws IllegalArgumentException if an entry is not an IP address or network */
    public ClientIp(List<String> trustedProxies) {
        List<Cidr> list = new ArrayList<>();
        for (String s : trustedProxies) {
            if (s != null && !s.isBlank()) {
                list.add(Cidr.parse(s));
            }
        }
        this.trusted = List.copyOf(list);
    }

    public boolean isTrusted(InetAddress address) {
        for (Cidr c : trusted) {
            if (c.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param peer         address of the TCP connection
     * @param forwardedFor all values of the {@code X-Forwarded-For} header (may be null)
     */
    public String resolve(InetAddress peer, List<String> forwardedFor) {
        String direct = normalize(peer);
        if (trusted.isEmpty() || forwardedFor == null || forwardedFor.isEmpty() || !isTrusted(peer)) {
            return direct;
        }
        List<String> chain = new ArrayList<>();
        for (String line : forwardedFor) {
            if (line == null) {
                continue;
            }
            for (String piece : line.split(",")) {
                chain.add(piece.trim());
            }
        }
        for (int i = chain.size() - 1; i >= 0; i--) {
            InetAddress a = Cidr.parseLiteral(chain.get(i));
            if (a == null) {
                return direct; // garbage in the chain: do not guess
            }
            if (!isTrusted(a)) {
                return normalize(a);
            }
        }
        return direct;
    }

    public static String normalize(InetAddress a) {
        if (a == null) {
            return "unknown";
        }
        String s = a.getHostAddress();
        int zone = s.indexOf('%');
        return zone >= 0 ? s.substring(0, zone) : s;
    }

    /** The key used for rate limits and lockouts: the address itself, or the /64 network for IPv6. */
    public static String bucketKey(String ip) {
        if (ip == null || ip.indexOf(':') < 0) {
            return ip;
        }
        String[] groups = ip.split(":");
        if (groups.length < 4) {
            return ip;
        }
        return groups[0] + ":" + groups[1] + ":" + groups[2] + ":" + groups[3] + "::/64";
    }
}
