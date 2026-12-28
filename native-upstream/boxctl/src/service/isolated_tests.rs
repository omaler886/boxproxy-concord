use super::*;
use crate::config::{BoxPaths, ConfigOverrides, NetworkMode, CORE_NAMES};
use crate::core_config;
use serde_norway::Value;

struct Home(BoxPaths);

impl Home {
    fn new() -> Self {
        let root = std::env::temp_dir().join(format!(
            "boxctl-{}-{}",
            std::process::id(),
            getrandom::u64().unwrap()
        ));
        fs::create_dir(&root).unwrap();
        let paths = BoxPaths::new(Some(root.to_str().unwrap().into()), None).unwrap();
        fs::create_dir(&paths.bin).unwrap();
        // The first read creates the normal schema, but no profile.
        assert!(crate::db::load_runtime_data(&paths.db).is_err());
        let db = rusqlite::Connection::open(&paths.db).unwrap();
        db.execute_batch(
            "
            INSERT INTO runtime_profile VALUES (
                1, 'concord', 'tun', 'core', 1, 0, 0, 'enable', 'profile.yaml',
                '7893', '7892', 'enable', 'disable', '1053', 1, 1, 1, 1, 'tproxy',
                0, '', 0, '', 0, '', 0, '', '', '', 0
            );
            INSERT INTO cnip_settings VALUES (1, 0, 'ipset', 0, 0, '', '', '', '');
        ",
        )
        .unwrap();
        Self(paths)
    }

    fn config(&self, core: &str) -> Config {
        Config::load(
            self.0.clone(),
            ConfigOverrides {
                bin_name: Some(core.into()),
                ..Default::default()
            },
        )
        .unwrap()
    }
}

impl Drop for Home {
    fn drop(&mut self) {
        fs::remove_dir_all(&self.0.home).unwrap();
    }
}

#[test]
fn isolated_slots_have_matching_check_and_run_arguments() {
    let home = Home::new();
    for core in ["meow", "concord", "concord-smart"] {
        let cfg = home.config(core);
        let dir = home.0.home.join(core);
        let runtime = home.0.state.join(core).join("startup-config");
        let bin = home.0.bin.join(core);
        assert_eq!(cfg.source_config_path(), dir.join("profile.yaml"));
        assert_eq!(cfg.launch_config_path(), runtime);
        assert_eq!(cfg.bin_path, bin);
        let (check, args) = core_check_command(&cfg);
        let (run, run_args) = core_run_command(&cfg);
        assert_eq!(check, bin.to_str().unwrap());
        assert_eq!(run, check);
        assert_eq!(
            args,
            [
                "-t",
                "-d",
                dir.to_str().unwrap(),
                "-f",
                runtime.to_str().unwrap()
            ]
        );
        assert_eq!(run_args, args[1..]);
        assert!(!cfg.mac_filter && !cfg.bypass_cn_ip);
        assert_eq!(cfg.manages_tun_routes(), core != "meow");
    }
    for alias in ["ConcordSmart", " CONCORD_SMART ", "concord-smart"] {
        assert_eq!(
            home.config(alias).bin_path,
            home.0.bin.join("concord-smart")
        );
    }
}

#[test]
fn concord_sync_enforces_root_tun_without_touching_sources_or_sibling() {
    let home = Home::new();
    let source = "ipv6: false
dns: {fake-ip-range6: fd01::/64}
tun: {auto-route: true, strict-route: true, auto-detect-interface: true, auto-redirect: true, enable: false, device: fromfile}
proxy-groups: [{type: smart, name: smart1}]
";
    for name in ["concord", "concord-smart"] {
        let mut cfg = home.config(name);
        fs::create_dir(cfg.core_dir()).unwrap();
        fs::write(cfg.source_config_path(), source).unwrap();
        cfg = home.config(name);
        assert_eq!(cfg.tun_device, "fromfile");
        assert_eq!(cfg.fake_ip6_range, "fd01::/64");
        cfg.tun_device = name.into();
        for sync in [false, true] {
            cfg.auto_sync_config = sync;
            core_config::sync(&cfg).unwrap();
            core_config::sync(&cfg).unwrap();
            let text = fs::read_to_string(cfg.launch_config_path()).unwrap();
            let v: Value = serde_norway::from_str(&text).unwrap();
            assert_eq!(v["ipv6"], Value::Bool(true));
            assert_eq!(v["proxy-groups"][0]["type"], "smart");
            assert_eq!(v["tun"]["device"], name);
            assert_eq!(v["tun"]["enable"], Value::Bool(true));
            for k in [
                "auto-route",
                "strict-route",
                "auto-redirect",
                "auto-detect-interface",
            ] {
                assert_eq!(v["tun"][k], Value::Bool(false));
            }
            if sync {
                assert_eq!(v["tun"]["dns-hijack"][0], "any:53");
                assert_eq!(v["tun"]["dns-hijack"][1], "tcp://any:53");
            }
            assert!(v.get("tproxy-port").is_none() && v.get("redir-port").is_none());
            assert_eq!(
                fs::read_to_string(cfg.source_config_path()).unwrap(),
                source
            );
        }
    }
    let regular = fs::read_to_string(home.config("concord").launch_config_path()).unwrap();
    let regular: Value = serde_norway::from_str(&regular).unwrap();
    assert_eq!(regular["tun"]["device"], "concord");
    assert!(!home.config("meow").launch_config_path().exists());
    assert!(!home.config("mihomo").launch_config_path().exists());
}

#[test]
fn invalid_profiles_paths_and_modes_are_rejected() {
    let home = Home::new();
    let mut cfg = home.config("concord");
    assert!(core_config::sync(&cfg).is_err());
    fs::create_dir(cfg.core_dir()).unwrap();
    for text in ["", "[]", "{}", "tun: [", "tun: false"] {
        fs::write(cfg.source_config_path(), text).unwrap();
        assert!(core_config::sync(&cfg).is_err());
        assert!(!cfg.launch_config_path().exists());
    }
    for overrides in [
        ConfigOverrides {
            bin_name: Some("not-a-core".into()),
            ..Default::default()
        },
        ConfigOverrides {
            bin_name: Some("".into()),
            ..Default::default()
        },
        ConfigOverrides {
            bin_path: Some(home.0.bin.join("mihomo")),
            ..Default::default()
        },
        ConfigOverrides {
            config_path: Some(cfg.core_dir().join("../meow/profile.yaml")),
            ..Default::default()
        },
        ConfigOverrides {
            config_path: Some(home.0.home.join("concord-smart/profile.yaml")),
            ..Default::default()
        },
    ] {
        assert!(Config::load(home.0.clone(), overrides).is_err());
    }
    for name in ["concord", "concord-smart"] {
        cfg = home.config(name);
        for mode in [
            NetworkMode::Mixed,
            NetworkMode::Enhance,
            NetworkMode::Redirect,
            NetworkMode::Tproxy,
            NetworkMode::Ebpf,
        ] {
            cfg.network_mode = mode;
            assert_eq!(
                core_config::ensure_network_mode_supported(&cfg).is_err(),
                mode == NetworkMode::Ebpf
            );
        }
    }
    let mut meow = home.config("meow");
    meow.network_mode = NetworkMode::Redirect;
    assert!(core_config::ensure_network_mode_supported(&meow).is_ok());
}

#[test]
fn process_matching_requires_binary_and_exact_runtime_arguments() {
    let home = Home::new();
    let selected = home.config("concord-smart");
    for &name in CORE_NAMES {
        let cfg = home.config(name);
        let (run, args) = core_run_command(&cfg);
        let cmdline = format!("{run}\0{}\0", args.join("\0"));
        assert_eq!(
            process::identify_core(&selected, &cfg.bin_path, cmdline.as_bytes()).as_deref(),
            Some(name)
        );
        let other = home.0.home.join("another-app/bin").join(name);
        assert_eq!(
            process::identify_core(&selected, &other, cmdline.as_bytes()),
            None
        );
        let (check, args) = core_check_command(&cfg);
        let check_args = format!("{check}\0{}\0", args.join("\0"));
        assert_eq!(
            process::identify_core(&selected, &cfg.bin_path, check_args.as_bytes()),
            None
        );
        let unrelated = format!("{run}\0-d\0/other\0-f\0/other/profile.yaml\0");
        assert_eq!(
            process::identify_core(&selected, &cfg.bin_path, unrelated.as_bytes()),
            None
        );
    }
}

#[test]
fn missing_binary_and_rejected_mode_do_not_disturb_running_state() {
    let home = Home::new();
    let mut cfg = home.config("concord");
    fs::create_dir(cfg.core_dir()).unwrap();
    fs::create_dir_all(&cfg.paths.state).unwrap();
    fs::write(cfg.source_config_path(), "mode: rule").unwrap();
    fs::write(&cfg.box_pid, "stale").unwrap();
    let runner = Runner::new(true, false);
    assert!(start(&cfg, &runner)
        .unwrap_err()
        .contains("core not detected"));
    assert_eq!(fs::read_to_string(&cfg.box_pid).unwrap(), "stale");
    cfg.network_mode = NetworkMode::Redirect;
    assert!(start(&cfg, &runner)
        .unwrap_err()
        .contains("core not detected"));
    cfg.network_mode = NetworkMode::Ebpf;
    assert!(start(&cfg, &runner).unwrap_err().contains("eBPF"));
    assert_eq!(fs::read_to_string(&cfg.box_pid).unwrap(), "stale");
    stop(&cfg, &runner).unwrap();
    assert_eq!(fs::read_to_string(&cfg.box_pid).unwrap(), "stale");
}

#[test]
fn concord_dry_run_builds_routes_without_writing_live_state() {
    let home = Home::new();
    let runner = Runner::new(true, false);
    for name in ["concord", "concord-smart"] {
        let mut cfg = home.config(name);
        assert!(cfg.ipv6);
        for mode in [
            NetworkMode::Tun,
            NetworkMode::Mixed,
            NetworkMode::Redirect,
            NetworkMode::Enhance,
            NetworkMode::Tproxy,
        ] {
            cfg.network_mode = mode;
            assert_eq!(cfg.manages_tun_routes(), mode.uses_tun());
            crate::rules::apply(&cfg, &runner).unwrap();
            println!("NO_NAT6 {name} {mode}");
            let simulated = crate::rules::test_no_nat6(&cfg, &runner);
            if mode == NetworkMode::Redirect {
                assert!(simulated.unwrap_err().contains("IPv6 NAT"));
            } else {
                simulated.unwrap();
            }
            println!("END_NO_NAT6");
        }
        assert!(!cfg.paths.state.join("runtime.iptables.json").exists());
    }
}
