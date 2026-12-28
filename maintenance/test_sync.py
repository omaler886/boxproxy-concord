"""Offline tree-only integration tests: no credentials, remotes, branches or commits."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import sync


def file(data):
    return "100644", data


class UpstreamTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory(prefix="concord-trees-")
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.app = self.init("app", "sha256")
        self.controller = self.init("controller", "sha1")
        self.fork = self.init("fork", "sha256")

    def init(self, name, fmt):
        sync.git(self.root, "init", "-q", "--bare", "--object-format=" + fmt, name)
        return self.root / name

    def tree(self, repo, files):
        empty = sync.git(repo, "mktree", data=b"").decode().strip()
        with TemporaryDirectory(dir=self.root) as temp:
            return sync.candidate(repo, empty, files, Path(temp))

    def test_both_formats_keep_custom_changes(self):
        path = "app/file with spaces"
        old = self.tree(self.app, {path: file(b"a\nb\nc\nd\n"), "remove": file(b"old")})
        new = self.tree(self.app, {path: file(b"a\nb\nc\nnew\n")})
        rust = "boxctl/src/main.rs"
        first = self.tree(self.controller, {rust: file(b"base")})
        last = self.tree(self.controller, {rust: file(b"new"), "asset": ("100755", b"\0BIN")})
        local = {path: file(b"ours\nb\nc\nd\n"), "remove": file(b"old"),
                 "native-upstream/" + rust: file(b"base"), "private-change": file(b"local")}
        parent = self.tree(self.fork, local)
        self.assertEqual((len(old), len(first), len(parent)), (64, 40, 64))
        refs = sync.snapshot(self.fork, parent)
        updates = dict(sync.changes(self.fork, refs, self.app, old, new, "", self.root))
        updates.update(sync.changes(self.fork, refs, self.controller, first, last,
                                    "native-upstream/", self.root))
        tree = sync.candidate(self.fork, parent, updates, self.root)
        with TemporaryDirectory(dir=self.root) as temp:
            self.assertEqual(sync.candidate(self.fork, parent, updates, Path(temp)), tree)
        result = sync.snapshot(self.fork, tree)
        self.assertEqual(result["private-change"], refs["private-change"])
        self.assertNotIn("remove", result)
        self.assertEqual(sync.read_file(self.fork, result[path], path), file(b"ours\nb\nc\nnew\n"))
        self.assertEqual(sync.read_file(self.fork, result["native-upstream/" + rust], rust), file(b"new"))
        self.assertEqual(sync.read_file(self.fork, result["native-upstream/asset"], "asset"),
                         ("100755", b"\0BIN"))
        self.assertEqual(dict(sync.changes(self.fork, result, self.app, new, new, "", self.root)), {})
        self.assertFalse((self.fork / "index").exists())
        self.assertEqual(sync.snapshot(self.fork, parent), refs)

    def test_conflicts(self):
        for old, ours, new in [(b"base", b"ours", b"new"), (None, b"a", b"b"),
                               (b"a", None, b"b"), (b"a", b"b", None)]:
            with self.subTest(old=old), self.assertRaises(sync.Conflict):
                sync.merge("file", *(file(v) if v is not None else None for v in (old, ours, new)),
                           self.root)

    def test_reserved_and_unsafe_paths(self):
        for path in ("maintenance/sync.py", ".github/workflows/build.yml", "native-upstream/file",
                     "a/../b", "app/app.apk", "app/keystore.properties", "x/.git/config", "a\nb"):
            with self.subTest(path=path), self.assertRaises(sync.Conflict):
                sync.check_path(path, "")
        with self.assertRaises(sync.Conflict):
            sync.read_file(self.app, ("120000", "unused"), "link")

    def test_invalid_baseline_before_fetch(self):
        parent = self.tree(self.fork, {})
        for bad in ("", "abcd", "g" * 64, "1" * 40):
            with self.subTest(bad=bad), self.assertRaises(sync.Conflict):
                sync.plan(self.fork, parent, self.root, {"app": bad})

    def test_failure_does_not_touch_index(self):
        parent = self.tree(self.fork, {})
        with patch.object(sync, "git", side_effect=PermissionError), self.assertRaises(PermissionError):
            sync.plan(self.fork, parent, self.root, {})
        self.assertFalse((self.fork / "index").exists())


if __name__ == "__main__":
    unittest.main()
