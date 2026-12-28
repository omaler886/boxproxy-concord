use super::*;

pub(super) fn stop_pids(
    config: &Config,
    runner: &Runner,
    pids: Vec<(String, String)>,
) -> Result<()> {
    let still_ours =
        |(bin, pid): &(String, String)| managed_core(config, pid).as_ref() == Some(bin);
    for (bin, pid) in pids.iter().filter(|entry| still_ours(entry)) {
        logger::debug_key(
            config,
            LogKey::ServiceSendSigterm,
            &[arg("core", bin), arg("pid", pid)],
        );
        if let Ok(pid_num) = pid.parse::<i32>() {
            runner.signal(pid_num, SIGTERM);
        }
    }

    if runner.dry_run() {
        return Ok(());
    }
    let deadline = Instant::now() + Duration::from_millis(STOP_WAIT_TOTAL_MS);
    let mut interval = STOP_POLL_MIN_MS;
    loop {
        if !pids.iter().any(still_ours) {
            remove_pid(config)?;
            logger::warn_key(
                config,
                LogKey::ServiceStopped,
                &[arg("core", &config.bin_name)],
            );
            return Ok(());
        }
        if Instant::now() >= deadline {
            break;
        }
        thread::sleep(Duration::from_millis(interval));
        interval = (interval * 2).min(STOP_POLL_MAX_MS);
    }

    let alive: Vec<_> = pids.iter().filter(|entry| still_ours(entry)).collect();
    if !alive.is_empty() {
        logger::warn_key(config, LogKey::ServiceForceStopAfterSigterm, &[]);
        for entry in alive {
            if still_ours(entry) {
                if let Ok(pid_num) = entry.1.parse::<i32>() {
                    runner.signal(pid_num, SIGKILL);
                }
            }
        }
        let deadline = Instant::now() + Duration::from_millis(STOP_WAIT_TOTAL_MS);
        while pids.iter().any(still_ours) {
            if Instant::now() >= deadline {
                return Err("managed core still running after SIGKILL".into());
            }
            thread::sleep(Duration::from_millis(STOP_POLL_MIN_MS));
        }
    }

    remove_pid(config)?;
    logger::warn_key(
        config,
        LogKey::ServiceStopped,
        &[arg("core", &config.bin_name)],
    );
    Ok(())
}

pub(super) fn running_core_pids(config: &Config) -> Vec<(String, String)> {
    // The PID file is shared across switches. Limit orphan recovery to commands
    // launched with this installation's binary and work/config paths.
    let Ok(entries) = fs::read_dir("/proc") else {
        return pid_from_file_if_core(config)
            .map(|pid| (config.bin_name.clone(), pid))
            .into_iter()
            .collect();
    };
    entries
        .flatten()
        .filter_map(|entry| {
            let pid = entry.file_name().into_string().ok()?;
            let core = managed_core(config, &pid)?;
            Some((core, pid))
        })
        .collect()
}

fn managed_core(config: &Config, pid: &str) -> Option<String> {
    if !pid.bytes().all(|b| b.is_ascii_digit()) || pid.parse::<i32>().ok()? <= 1 {
        return None;
    }
    let dir = Path::new("/proc").join(pid);
    let exe = fs::read_link(dir.join("exe")).ok()?;
    let cmdline = fs::read(dir.join("cmdline")).ok()?;
    identify_core(config, &exe, &cmdline)
}

pub(super) fn identify_core(config: &Config, exe: &Path, cmdline: &[u8]) -> Option<String> {
    let mut args = cmdline
        .strip_suffix(&[0])
        .unwrap_or(cmdline)
        .split(|b| *b == 0);
    let argv0 = Path::new(std::str::from_utf8(args.next()?).ok()?);
    let name = if argv0 == config.bin_path {
        &config.bin_name
    } else {
        let candidate = argv0.file_name()?.to_str()?;
        if !crate::config::CORE_NAMES.contains(&candidate)
            || argv0 != config.paths.bin.join(candidate)
        {
            return None;
        }
        candidate
    };
    if exe != argv0 && fs::canonicalize(argv0).ok().as_deref() != Some(exe) {
        return None;
    }
    let dir = config.paths.home.join(name);
    let runtime = crate::config::runtime_config_file_path(&config.paths, name);
    let args = args
        .map(std::str::from_utf8)
        .collect::<std::result::Result<Vec<_>, _>>()
        .ok()?;
    let matches = match name {
        n if crate::config::is_clash_core(n) => {
            args == ["-d", dir.to_str()?, "-f", runtime.to_str()?]
        }
        "sing-box" => args == ["run", "-c", runtime.to_str()?, "-D", dir.to_str()?],
        "xray" => args == ["run", "-confdir", dir.to_str()?],
        "v2fly" => args == ["run", "-d", dir.to_str()?],
        "hysteria" => {
            matches!(args.as_slice(), ["-c", file] if Path::new(file).parent() == Some(&dir) || (name == config.bin_name && Path::new(file) == config.source_config_path()))
        }
        _ => false,
    };
    matches.then(|| name.to_owned())
}

pub(super) fn pid_from_file_if_core(config: &Config) -> Option<String> {
    let text = fs::read_to_string(&config.box_pid).ok()?;
    let pid = text.trim();
    pid_matches_core(config, pid).then(|| pid.to_owned())
}

pub(super) fn pid_matches_core(config: &Config, pid: &str) -> bool {
    managed_core(config, pid).as_deref() == Some(config.bin_name.as_str())
}

pub(super) fn remove_pid(config: &Config) -> Result<()> {
    if config.box_pid.exists() {
        fs::remove_file(&config.box_pid)
            .map_err(|err| format!("delete PID {} failed: {err}", config.box_pid.display()))?;
    }
    Ok(())
}
