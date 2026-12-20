package vn.uiacat.umcp.core.transport;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/** An IPv4/IPv6 network such as {@code 10.0.0.0/8} or {@code ::1}. Parsing never performs a DNS lookup. */
public final class Cidr {
    private final byte[] network;
    private final int prefix;

    private Cidr(byte[] network, int prefix) {
        this.network = network;
        this.prefix = prefix;
    }

    /** @throws IllegalArgumentException if the text is not an IP address or network */
    public static Cidr parse(String text) {
        String s = text == null ? "" : text.trim();
        int slash = s.indexOf('/');
        String address = slash < 0 ? s : s.substring(0, slash);
        InetAddress a = parseLiteral(address);
        if (a == null) {
            throw new IllegalArgumentException("not an IP address or network: " + text);
        }
        int max = a.getAddress().length * 8;
        int prefix = max;
        if (slash >= 0) {
            try {
                prefix = Integer.parseInt(s.substring(slash + 1).trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bad network prefix: " + text);
            }
            if (prefix < 0 || prefix > max) {
                throw new IllegalArgumentException("network prefix out of range: " + text);
            }
        }
        return new Cidr(a.getAddress(), prefix);
    }

    public boolean contains(InetAddress candidate) {
        byte[] b = candidate.getAddress();
        if (b.length != network.length) {
            return false;
        }
        int full = prefix / 8;
        int rest = prefix % 8;
        for (int i = 0; i < full; i++) {
            if (b[i] != network[i]) {
                return false;
            }
        }
        if (rest > 0) {
            int mask = (0xFF << (8 - rest)) & 0xFF;
            return (b[full] & mask) == (network[full] & mask);
        }
        return true;
    }

    /**
     * Parses an IPv4 or IPv6 literal (optionally in brackets, optionally with a zone id) without ever touching
     * the resolver. Returns {@code null} for anything else, including host names.
     */
    public static InetAddress parseLiteral(String text) {
        if (text == null) {
            return null;
        }
        String s = text.trim();
        if (s.startsWith("[") && s.endsWith("]")) {
            s = s.substring(1, s.length() - 1);
        }
        int zone = s.indexOf('%');
        if (zone >= 0) {
            s = s.substring(0, zone);
        }
        if (s.isEmpty() || s.length() > 45) {
            return null;
        }
        byte[] bytes = s.indexOf(':') >= 0 ? parseV6(s) : parseV4(s);
        if (bytes == null) {
            return null;
        }
        try {
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private static byte[] parseV4(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] out = new byte[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) {
                return null;
            }
            int v = 0;
            for (int k = 0; k < p.length(); k++) {
                char c = p.charAt(k);
                if (c < '0' || c > '9') {
                    return null;
                }
                v = v * 10 + (c - '0');
            }
            if (v > 255) {
                return null;
            }
            out[i] = (byte) v;
        }
        return out;
    }

    private static byte[] parseV6(String s) {
        int dc = s.indexOf("::");
        if (dc >= 0 && s.indexOf("::", dc + 1) >= 0) {
            return null;
        }
        String head = dc >= 0 ? s.substring(0, dc) : s;
        String tail = dc >= 0 ? s.substring(dc + 2) : "";
        List<Integer> h = groups(head, dc < 0);
        List<Integer> t = groups(tail, true);
        if (h == null || t == null) {
            return null;
        }
        int total = h.size() + t.size();
        if (dc < 0 ? total != 8 : total > 7) {
            return null;
        }
        int[] all = new int[8];
        for (int i = 0; i < h.size(); i++) {
            all[i] = h.get(i);
        }
        for (int i = 0; i < t.size(); i++) {
            all[8 - t.size() + i] = t.get(i);
        }
        byte[] out = new byte[16];
        for (int i = 0; i < 8; i++) {
            out[2 * i] = (byte) (all[i] >> 8);
            out[2 * i + 1] = (byte) all[i];
        }
        return out;
    }

    /** Parses colon-separated hex groups; the last token may be a dotted IPv4 address when {@code v4Tail}. */
    private static List<Integer> groups(String part, boolean v4Tail) {
        List<Integer> out = new ArrayList<>();
        if (part.isEmpty()) {
            return out;
        }
        String[] tokens = part.split(":", -1);
        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i];
            if (tok.isEmpty()) {
                return null;
            }
            if (tok.indexOf('.') >= 0) {
                if (!v4Tail || i != tokens.length - 1) {
                    return null;
                }
                byte[] v4 = parseV4(tok);
                if (v4 == null) {
                    return null;
                }
                out.add(((v4[0] & 0xFF) << 8) | (v4[1] & 0xFF));
                out.add(((v4[2] & 0xFF) << 8) | (v4[3] & 0xFF));
                continue;
            }
            if (tok.length() > 4) {
                return null;
            }
            int v = 0;
            for (int k = 0; k < tok.length(); k++) {
                int d = Character.digit(tok.charAt(k), 16);
                if (d < 0) {
                    return null;
                }
                v = v * 16 + d;
            }
            out.add(v);
        }
        return out;
    }
}
