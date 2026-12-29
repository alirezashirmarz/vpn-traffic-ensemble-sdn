package org.vpnensemble.core;

/** The joint label space: 2 tunnel states x 7 applications = 14 classes. */
public final class Labels {
    public static final String[] VPN = {"nonvpn", "vpn"};
    public static final String[] APPS =
            {"browsing", "email", "chat", "streaming", "filetransfer", "voip", "p2p"};
    public static final String[] JOINT = new String[14];

    static {
        for (int i = 0; i < 14; i++) JOINT[i] = VPN[i / 7] + "_" + APPS[i % 7];
    }

    private Labels() { }

    public static int joint(int vpn, int app) { return vpn * 7 + app; }

    public static int index(String[] names, String value) {
        for (int i = 0; i < names.length; i++) if (names[i].equals(value)) return i;
        throw new IllegalArgumentException("unknown label '" + value + "', expected one of "
                + String.join("|", names));
    }
}
