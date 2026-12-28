#!/usr/bin/env python3
"""Unprivileged config-only smoke test. No device or production database is used."""
import argparse
import os
from pathlib import Path
import sqlite3
import subprocess
import tempfile


def check(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def seed_database(db, name):
    # In production these rows are written by the Android settings repository.
    profile = {
        "id": 1, "core_name": name, "config_name": "input.yaml", "mode": "tun",
        "proxy_mode": "core", "auto_sync_config": 1, "ipv6_mode": "enable",
        "proxy_udp": 1, "proxy_tcp": 1, "quic": "enable", "dns_hijack_mode": "tproxy",
        "dns_hijack_tcp": 1, "dns_hijack_udp": 1, "tun_device": "ccsmoke",
        "mihomo_dns_port": "1053", "mihomo_dns_forward": "disable",
        "tproxy_port": "9898", "redir_port": "9797", "fake_ip_range": "198.18.0.1/16",
        "fake_ip6_range": "fc00:925::1/64", "memcg_limit": "100M",
        "allow_cpu": "0", "weight": "100", "cnip_mode": "ipset",
        "list_mode": "blacklist", "mac_mode": "blacklist",
    }
    with sqlite3.connect(db) as conn:
        for table in ("runtime_profile", "cnip_settings", "wifi_match_settings",
                      "hotspot_settings", "hotspot_interface_settings", "intranet_bypass_settings"):
            columns = conn.execute(f"PRAGMA table_info({table})").fetchall()
            if not columns:
                continue
            values = {}
            for _, column, kind, required, default, _ in columns:
                if column in profile:
                    values[column] = profile[column]
                elif required and default is None:
                    values[column] = 0 if "INT" in kind.upper() else ""
            if values:
                args = ",".join("?" for _ in values)
                conn.execute(f"INSERT OR IGNORE INTO {table} ({','.join(values)}) VALUES ({args})",
                             list(values.values()))
        conn.execute("UPDATE runtime_profile SET core_name = ? WHERE id = 1", (name,))
    conn.close()


def run(binary, prefix):
    with tempfile.TemporaryDirectory(prefix="concord-smoke-") as tmp:
        home = Path(tmp).resolve()
        env = {"PATH": os.defpath, "HOME": str(home), "TMPDIR": str(home)}
        base = [*prefix, str(binary), "--dry-run", "--home", str(home), "--db", str(home / "test.db")]
        generated = {}
        for name in ("concord", "concord-smart"):
            d = home / name
            d.mkdir()
            profile = d / "input.yaml"
            text = "\n".join([
                "mode: rule", "ipv6: true", "allow-lan: false",
                "tun:", "  enable: true", "  device: ccsmoke",
                "  auto-route: false", "  auto-redirect: false",
                "  auto-detect-interface: false", "  strict-route: false",
                "  dns-hijack: [any:53, tcp://any:53]",
                "dns:", "  enable: true", "  enhanced-mode: fake-ip",
                "  ipv6: true", "  fake-ip-range: 198.18.0.1/16",
                "  fake-ip-range6: fc00:925::1/64",
                "  nameserver: [https://1.1.1.1/dns-query]",
                "rules:", "  - MATCH,REJECT", "",
            ])
            profile.write_text(text, encoding="utf-8")
            cmd = base + ["--core", name, "--mode", "tun", "--config", str(profile),
                          "--ipv6-mode", "enable", "--tcp", "--udp", "--no-bypass-cn"]
            def invoke(args):
                return subprocess.run(cmd + args, cwd=home, env=env, text=True,
                                      stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=25)
            if not generated:
                # The first call creates the upstream schema in an empty temporary directory.
                init = invoke(["config", "sync"])
                check(init.returncode == 0 or "Query returned no rows" in init.stdout, init.stdout[-800:])
            seed_database(home / "test.db", name)
            res = invoke(["config", "sync"])
            check(res.returncode == 0, res.stdout[-800:])
            output = home / "run/state" / name / "startup-config"
            check(output.is_file(), f"{name}: missing independent runtime config")
            generated[output] = output.read_bytes()
            body = generated[output].decode()
            check("MATCH,REJECT" in body, f"{name}: lost routing rule")
            check("auto-route: false" in body and "auto-route: true" not in body,
                  f"{name}: conflicting route owner")
            check("tcp://any:53" in body and "fake-ip" in body, f"{name}: lost DNS config")
            check("- any:53" in body and "fake-ip-range6:" in body, f"{name}: lost UDP or IPv6 DNS")
            with sqlite3.connect(home / "test.db") as conn:
                conn.execute("UPDATE runtime_profile SET dns_hijack_mode = ?", ("disable",))
            conn.close()
            disabled = invoke(["config", "sync"])
            check(disabled.returncode == 0, disabled.stdout[-800:])
            check("dns-hijack: []" in output.read_text(encoding="utf-8"),
                  f"{name}: unexpected DNS capture with disabled policy")
            with sqlite3.connect(home / "test.db") as conn:
                conn.execute("UPDATE runtime_profile SET dns_hijack_mode = ?", ("tproxy",))
            conn.close()
            enabled = invoke(["config", "sync"])
            check(enabled.returncode == 0, enabled.stdout[-800:])
            check(profile.read_text(encoding="utf-8") == text, f"{name}: source file changed")
            check(all(p.read_bytes() == blob for p, blob in generated.items()),
                  "previously generated configuration changed")
            print(name, "config sync and isolation OK")
        check(not (home / "mihomo").exists() and not (home / "meow").exists(),
              "unrelated core directory created")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("controller", type=Path)
    parser.add_argument("--qemu-sysroot", type=Path)
    opts = parser.parse_args()
    if hasattr(os, "geteuid") and os.geteuid() == 0:
        raise SystemExit("Run this test unprivileged, not as root")
    runner = ["qemu-aarch64", "-L", str(opts.qemu_sysroot.resolve())] if opts.qemu_sysroot else []
    run(opts.controller.resolve(strict=True), runner)
