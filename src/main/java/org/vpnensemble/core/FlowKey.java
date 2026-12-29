package org.vpnensemble.core;

/** Bidirectional 5-tuple: both directions of a conversation map to an equal key. */
public final class FlowKey {
    public final int ipA, ipB, portA, portB, protocol;

    private FlowKey(int ipA, int portA, int ipB, int portB, int protocol) {
        this.ipA = ipA;
        this.portA = portA;
        this.ipB = ipB;
        this.portB = portB;
        this.protocol = protocol;
    }

    public static FlowKey of(PacketRecord p) {
        int c = Integer.compareUnsigned(p.srcIp, p.dstIp);
        boolean keep = c < 0 || (c == 0 && p.srcPort <= p.dstPort);
        return keep ? new FlowKey(p.srcIp, p.srcPort, p.dstIp, p.dstPort, p.protocol)
                    : new FlowKey(p.dstIp, p.dstPort, p.srcIp, p.srcPort, p.protocol);
    }

    @Override public boolean equals(Object o) {
        if (!(o instanceof FlowKey)) return false;
        FlowKey k = (FlowKey) o;
        return ipA == k.ipA && ipB == k.ipB && portA == k.portA && portB == k.portB
                && protocol == k.protocol;
    }

    @Override public int hashCode() {
        int h = ipA;
        h = 31 * h + ipB;
        h = 31 * h + portA;
        h = 31 * h + portB;
        return 31 * h + protocol;
    }

    private static String ip(int v) {
        return (v >>> 24) + "." + (v >>> 16 & 255) + "." + (v >>> 8 & 255) + "." + (v & 255);
    }

    @Override public String toString() {
        return ip(ipA) + ":" + portA + "-" + ip(ipB) + ":" + portB + "/" + protocol;
    }
}
