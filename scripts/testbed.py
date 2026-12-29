#!/usr/bin/env python3
"""Replay captures through one Open vSwitch controlled by Floodlight (needs root, Mininet).

usage: sudo testbed.py [--speed 1.0] CAPTURE.pcap [...]

Port 1: replay source. Port 2: default sink. Ports 3-16: one sink per joint class, in the order of
org.vpnensemble.core.Labels.JOINT. Start Floodlight first.
"""
import argparse
import tempfile
import time

from mininet.net import Mininet
from mininet.node import OVSSwitch, RemoteController

MTU = 9000


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--speed", type=float, default=1.0, help="1.0 keeps the captured timing")
    ap.add_argument("--controller", default="127.0.0.1")
    ap.add_argument("--userspace", action="store_true",
                    help="OVS userspace datapath, for hosts without the kernel module (slower)")
    ap.add_argument("--settle", type=float, default=1, help="seconds to wait after the last packet")
    ap.add_argument("captures", nargs="+")
    a = ap.parse_args()
    net = Mininet(controller=None, switch=OVSSwitch)
    net.addController("c0", controller=RemoteController, ip=a.controller, port=6653)
    s1 = net.addSwitch("s1", protocols="OpenFlow13",
                       datapath="user" if a.userspace else "kernel")
    src = net.addHost("src")
    net.addLink(src, s1, port2=1)
    for port in range(2, 17):
        net.addLink(net.addHost(f"sink{port}"), s1, port2=port)
    net.start()
    try:
        for node in net.hosts + [s1]:
            for itf in node.intfList():
                if itf.name != "lo":
                    node.cmd(f"ip link set {itf.name} mtu {MTU}")
        if not s1.connected() and not net.waitConnected(timeout=30):
            raise SystemExit("switch did not reach the controller")
        with tempfile.TemporaryDirectory() as tmp:
            for i, capture in enumerate(a.captures):
                # Some captures have no Ethernet header; the rewrite adds one.
                pcap = f"{tmp}/{i}.pcap"
                print(src.cmd("tcprewrite", "--dlt=enet", "--enet-smac=02:00:00:00:00:01",
                              "--enet-dmac=02:00:00:00:00:02", "--fixcsum",
                              f"--infile='{capture}'", f"--outfile={pcap}"))
                print(src.cmd("tcpreplay", f"--multiplier={a.speed}",
                              f"--intf1={src.defaultIntf().name}", pcap), flush=True)
            time.sleep(a.settle)
    finally:
        net.stop()


if __name__ == "__main__":
    main()
