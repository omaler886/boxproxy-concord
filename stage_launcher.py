"""Make a clean build tree from the checked-out BoxProxy fork. No edits to tracked binaries."""
import hashlib, subprocess, sys, shutil
from pathlib import Path
repo=Path(__file__).resolve().parent
controller=Path(sys.argv[1]).resolve(strict=True)
if len(sys.argv)!=3: raise SystemExit("Usage: stage_launcher.py ARM64_BOXCTL NEW_BUILD_DIR")
build=Path(sys.argv[2]).resolve()
build.mkdir(exist_ok=False)
files=subprocess.check_output(["git","ls-files","-z","--cached","--others","--exclude-standard"],cwd=repo).decode().split("\0")
asset=Path("app/src/main/assets")
ctl=asset/"boxctl/arm64-v8a/boxctl"
for rel in filter(None,files):
    p=Path(rel)
    if asset/"concord" in p.parents: raise SystemExit("External cores only")
    if p==ctl: continue
    if p.is_absolute() or ".." in p.parts or (repo/p).is_symlink(): raise SystemExit("Unexpected path")
    (build/p).parent.mkdir(exist_ok=True,parents=True)
    shutil.copy2(repo/p,build/p)
elf=controller.read_bytes()
if b"box-concord-dns" not in elf: raise SystemExit("Requires five-mode boxctl, not TUN-only")
if elf[:6]!=bytes.fromhex("7f454c460201") or elf[18:20]!=bytes([183,0]) or b"concord-smart" not in elf:
    raise SystemExit("Requires a Concord-capable Android arm64 boxctl from the same native tree")
(build/ctl).parent.mkdir(exist_ok=True,parents=True)
shutil.copyfile(controller,build/ctl)
print("Prepared",build.name,"controller",hashlib.sha256(elf).hexdigest())
