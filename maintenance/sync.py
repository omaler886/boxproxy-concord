#!/usr/bin/env python3
"""Construct a candidate tree; never check out upstream files or change a branch."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory

APP = "https://github.com/boxproxy/com.box.app.git"
CONTROLLER = "https://github.com/boxproxy/boxproxy.git"
SOURCES = {"app": (APP, "sha256", ""), "controller": (CONTROLLER, "sha1", "native-upstream/")}
LOCK = "maintenance/upstreams.json"


class Conflict(Exception):
    pass


def git(repo, *args, data=None, index=None):
    env = dict(os.environ, GIT_TERMINAL_PROMPT="0", GIT_NO_REPLACE_OBJECTS="1")
    if index is not None:
        env["GIT_INDEX_FILE"] = str(index)
    return subprocess.run(["git", "-C", repo, *args], env=env, input=data,
                          stdout=subprocess.PIPE, check=True, timeout=300).stdout


def snapshot(repo, rev):
    files = {}
    for row in git(repo, "ls-tree", "-rz", rev).split(b"\0"):
        if row:
            meta, path = row.split(b"\t", 1)
            mode, _, oid = meta.decode("ascii").split()
            files[path.decode("utf-8")] = (mode, oid)
    return files


def read_file(repo, entry, path):
    if entry is None:
        return None
    mode, oid = entry
    if mode not in ("100644", "100755"):
        raise Conflict(f"unsupported file type: {path!r}")
    return mode, git(repo, "cat-file", "blob", oid)


def merge(path, old, ours, new, scratch):
    if ours == old or ours == new:
        return new
    if old == new:
        return ours
    if None in (old, ours, new):
        raise Conflict(f"add/add or delete/modify: {path!r}")
    mode = new[0] if ours[0] == old[0] else ours[0]
    if ours[1] == old[1] or ours[1] == new[1]:
        return mode, new[1]
    if new[1] == old[1]:
        return mode, ours[1]
    for name, value in (("ours", ours), ("base", old), ("new", new)):
        (scratch / name).write_bytes(value[1])
    try:
        return mode, git(scratch, "merge-file", "-p", "ours", "base", "new")
    except subprocess.CalledProcessError as exc:
        raise Conflict(f"content conflict: {path!r}") from exc


def check_path(path, prefix):
    parts = path.lower().split("/")
    if (not prefix and parts[0] in {".github", "maintenance", "native-upstream",
                                   "check_concord.py", "smoke_concord.py", "concord.md"}):
        raise Conflict(f"reserved fork path: {path!r}")
    if (any(p in {"", ".", "..", ".git", ".gitmodules", ".gitattributes", "keystore.properties",
                  "local.properties", ".env"} for p in parts)
            or parts[-1].endswith((".apk", ".aab", ".jks", ".keystore", ".p12", ".pfx", ".log"))
            or "\\" in path or ":" in path or not path.isprintable()):
        raise Conflict(f"unsafe path: {path!r}")


def changes(repo, local, source, before, after, prefix, scratch):
    old, new = snapshot(source, before), snapshot(source, after)
    for path in sorted(old.keys() | new.keys()):
        if old.get(path) == new.get(path):
            continue
        check_path(path, prefix)
        dest = prefix + path
        base = read_file(source, old.get(path), dest)
        ours = read_file(repo, local.get(dest), dest)
        other = read_file(source, new.get(path), dest)
        result = merge(dest, base, ours, other, scratch)
        if result != ours:
            yield dest, result


def candidate(repo, parent, updates, scratch):
    # No working-tree materialization, filters, or merging via upstream-defined drivers.
    index = scratch / "candidate.index"
    git(repo, "read-tree", parent, index=index)
    expected = snapshot(repo, parent)
    zeros = "0" * len(parent)
    records = []
    for path, value in sorted(updates.items(), key=lambda pair: pair[1] is not None):
        if value is None:
            expected.pop(path, None)
            mode, oid = "0", zeros
        else:
            mode, blob = value
            oid = git(repo, "hash-object", "-w", "--stdin", data=blob).decode().strip()
            expected[path] = (mode, oid)
        records.append(f"{mode} {oid}\t{path}\0".encode())
    git(repo, "update-index", "-z", "--index-info", data=b"".join(records), index=index)
    tree = git(repo, "write-tree", index=index).decode().strip()
    if snapshot(repo, tree) != expected:
        raise Conflict("file/directory collision: refusing implicit removal of local files")
    return tree


def plan(repo, parent, scratch, baseline):
    local = snapshot(repo, parent)
    updates, heads = {}, {}
    for key, (url, fmt, prefix) in SOURCES.items():
        before = baseline[key]
        if not re.fullmatch(r"[0-9a-f]+", before) or len(before) != {"sha1": 40, "sha256": 64}[fmt]:
            raise Conflict(f"invalid {key} baseline")
        source = scratch / key
        git(scratch, "init", "-q", "--bare", "--object-format=" + fmt, key)
        git(source, "fetch", "--no-tags", "--no-recurse-submodules", url, "refs/heads/main")
        after = git(source, "rev-parse", "FETCH_HEAD^{commit}").decode().strip()
        heads[key] = after
        if after == before:
            continue
        try:
            git(source, "merge-base", "--is-ancestor", before, after)
        except subprocess.CalledProcessError as exc:
            raise Conflict(f"{key}: missing baseline or rewritten main; manual review required") from exc
        updates.update(changes(repo, local, source, before, after, prefix, scratch))
    if heads == baseline:
        return None
    updates[LOCK] = ("100644", (json.dumps(heads, indent=2) + "\n").encode())
    return candidate(repo, parent, updates, scratch)


def main():
    repo = Path.cwd()
    parent = git(repo, "rev-parse", "HEAD").decode().strip()
    baseline = json.loads(git(repo, "show", f"{parent}:{LOCK}"))
    if set(baseline) != set(SOURCES):
        raise Conflict("invalid upstream lock keys")
    with TemporaryDirectory(prefix="concord-sync-") as temp:
        tree = plan(repo, parent, Path(temp), baseline)
    if tree:
        print(tree)


if __name__ == "__main__":
    try:
        main()
    except (Conflict, OSError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(f"Sync aborted; no branch updated: {error}")
