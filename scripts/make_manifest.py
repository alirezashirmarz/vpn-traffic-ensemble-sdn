#!/usr/bin/env python3
"""Build manifest.csv for ISCXVPN2016 or VNAT captures from their file names.

usage: make_manifest.py PCAP_DIR manifest.csv

A file is VPN if its name starts with "vpn_". Files whose application cannot be read from the name
are listed and left out, never guessed. So are the SSH and RDP captures of VNAT, a class that
ISCXVPN2016 does not have. Review the result before using it.
"""
import csv
import os
import pathlib
import re
import sys

RULES = [  # first match wins
    ("email", r"email"),
    ("chat", r"chat"),
    ("p2p", r"torrent"),
    ("filetransfer", r"ftps|sftp|scp|rsync|skype_?files?"),
    ("voip", r"audio|voip"),
    ("streaming", r"netflix|spotify|vimeo|youtube"),
]


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    root, out = pathlib.Path(sys.argv[1]).resolve(), pathlib.Path(sys.argv[2])
    counts, skipped = {}, []
    files = sorted(p for p in root.rglob("*") if p.suffix.lower() in (".pcap", ".pcapng"))
    with out.open("w", newline="") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["path", "vpn", "app"])
        for p in files:
            name = p.name.lower()
            app = next((a for a, r in RULES if re.search(r, name)), None)
            if app is None or "," in str(p):
                skipped.append(p.name)
                continue
            vpn = "vpn" if name.startswith("vpn_") else "nonvpn"
            w.writerow([os.path.relpath(p, out.resolve().parent), vpn, app])
            counts[vpn, app] = counts.get((vpn, app), 0) + 1
    for (vpn, app), n in sorted(counts.items()):
        print(f"{vpn:7} {app:13} {n} captures")
    for vpn in ("nonvpn", "vpn"):
        for app in ("browsing", "email", "chat", "streaming", "filetransfer", "voip", "p2p"):
            if (vpn, app) not in counts:
                print(f"NO CAPTURES for {vpn}_{app}: add rows by hand or report fewer classes")
    if skipped:
        print("Left out (label not clear from the name):", *skipped, sep="\n  ")


if __name__ == "__main__":
    main()
