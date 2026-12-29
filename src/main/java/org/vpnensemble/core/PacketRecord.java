package org.vpnensemble.core;

/** Header-only view of one IPv4 TCP/UDP packet. No payload bytes are kept. */
public final class PacketRecord {
    public static final int FIN = 0x01, SYN = 0x02, RST = 0x04, PSH = 0x08, ACK = 0x10;

    /** Seconds, any epoch; only differences are used. */
    public final double time;
    public final int srcIp, dstIp, srcPort, dstPort, protocol;
    /** IPv4 total length, from the header, so truncated captures give the same value. */
    public final int ipLength;
    /** Transport payload length, derived from header fields. */
    public final int payloadLength;
    public final int tcpFlags;

    public PacketRecord(double time, int srcIp, int dstIp, int srcPort, int dstPort,
                        int protocol, int ipLength, int payloadLength, int tcpFlags) {
        this.time = time;
        this.srcIp = srcIp;
        this.dstIp = dstIp;
        this.srcPort = srcPort;
        this.dstPort = dstPort;
        this.protocol = protocol;
        this.ipLength = ipLength;
        this.payloadLength = payloadLength;
        this.tcpFlags = tcpFlags;
    }

    /**
     * Parses an IPv4 packet starting at {@code off}. Returns null for anything that is not a
     * first-fragment IPv4 TCP or UDP packet with a complete transport header.
     */
    public static PacketRecord parseIpv4(byte[] b, int off, int end, double time) {
        if (end - off < 20 || (b[off] >> 4 & 0xf) != 4) return null;
        int ihl = (b[off] & 0xf) * 4;
        int total = u16(b, off + 2);
        int proto = b[off + 9] & 0xff;
        boolean laterFragment = (u16(b, off + 6) & 0x1fff) != 0;
        if (ihl < 20 || laterFragment || (proto != 6 && proto != 17)) return null;
        int t = off + ihl;
        int headerLen;
        int flags = 0;
        if (proto == 6) {
            if (end - t < 14) return null;
            headerLen = (b[t + 12] >> 4 & 0xf) * 4;
            flags = b[t + 13] & 0x3f;
        } else {
            if (end - t < 8) return null;
            headerLen = 8;
        }
        if (total == 0) total = end - off; // segmentation offload leaves the field empty
        int payload = Math.max(0, total - ihl - headerLen);
        return new PacketRecord(time, i32(b, off + 12), i32(b, off + 16),
                u16(b, t), u16(b, t + 2), proto, total, payload, flags);
    }

    static int u16(byte[] b, int i) {
        return (b[i] & 0xff) << 8 | (b[i + 1] & 0xff);
    }

    static int i32(byte[] b, int i) {
        return u16(b, i) << 16 | u16(b, i + 2);
    }
}
