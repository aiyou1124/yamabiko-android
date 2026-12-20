"""Compile Yamabiko's mobile API, without changing the upstream checkout."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

from check_upstream import ROOT, TSUBASA, check_notices, tsubasa_module
from resolve_upstream import VERSION

MOBILE = "golang.org/x/mobile"
BINDINGS = "v0.0.0-20261210021432-8278c22f72ca"
OUT = ROOT / "app" / "libs"


def run(*cmd, cwd=None, capture=False):
    result = subprocess.run(cmd, cwd=cwd, check=True, text=True,
                            stdout=subprocess.PIPE if capture else None)
    return result.stdout.strip() if capture else None


def licenses(source, out):
    out.mkdir()
    goroot = Path(run("go", "env", "GOROOT", cwd=source, capture=True))
    shutil.copyfile(goroot / "LICENSE", out / "Go.txt")
    modules = run("go", "list", "-m", "-f", "{{if .Version}}{{.Path}}{{end}}", "all",
                  cwd=source, capture=True)
    for module in modules.splitlines():
        if not module or module == TSUBASA:
            continue
        info = json.loads(run("go", "list", "-m", "-json", module, cwd=source, capture=True))
        if not info.get("Dir"):
            continue
        for name in ("LICENSE", "LICENSE.txt", "NOTICE"):
            path = Path(info["Dir"]) / name
            if path.is_file() and not path.is_symlink():
                shutil.copyfile(path, out / f"{module.replace('/', '_')}-{name}")


def build(source, tag, emulator):
    os.environ["GOWORK"] = "off"
    check_notices(source, ROOT)
    tsubasa = tsubasa_module(source)
    check_notices(tsubasa, ROOT / "third_party" / "tsubasa")
    OUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="yamabiko-") as temp:
        work = Path(temp)
        # gomobile needs its own binding dependencies. Keep the release tree clean.
        src = work / "source"
        shutil.copytree(source, src, ignore=shutil.ignore_patterns(".git"), symlinks=True)
        tools = work / "bin"
        tools.mkdir()
        os.environ["GOBIN"] = str(tools)
        os.environ["PATH"] = str(tools) + os.pathsep + os.environ["PATH"]
        run("go", "install", f"{MOBILE}/cmd/gomobile@{BINDINGS}",
            f"{MOBILE}/cmd/gobind@{BINDINGS}", cwd=src)
        run("gomobile", "init", cwd=src)
        run("go", "get", f"{MOBILE}/bind@{BINDINGS}", cwd=src)
        run("go", "mod", "download", cwd=src)
        run("go", "mod", "verify", cwd=src)
        if tsubasa_module(src) != tsubasa:
            raise ValueError("Bindings changed the tsubasa dependency")
        # Also test the exact dependency graph used for the Android library.
        run("go", "test", "-count=1", "-mod=mod", "./mobile", cwd=src)
        run("go", "mod", "verify", cwd=src)
        target = "android/arm64,android/amd64" if emulator else "android/arm64"
        aar = work / "yamabiko.aar"
        run("gomobile", "bind", f"-target={target}", "-androidapi=26", "-trimpath",
            f"-ldflags=-s -w -X {TSUBASA}/version.Version={tag[1:]}",
            "-o", str(aar), "./mobile", cwd=src)
        with zipfile.ZipFile(aar) as archive:
            actual = {n for n in archive.namelist() if n.endswith(".so")}
            expected = {"jni/arm64-v8a/libgojni.so"}
            if emulator:
                expected.add("jni/x86_64/libgojni.so")
            if actual != expected or "classes.jar" not in archive.namelist():
                raise ValueError(f"Unexpected gomobile output: {actual}")
        licenses(src, work / "licenses")
        shutil.copyfile(aar, OUT / aar.name)
        flag = OUT / "emulator-enabled"
        if emulator:
            flag.touch()
        else:
            flag.unlink(missing_ok=True)
        shutil.copytree(work / "licenses", OUT / "licenses", dirs_exist_ok=True)
        (OUT / "core-version.txt").write_text(tag + "\n", encoding="utf-8")
        print(f"Built {tag} for {target}: {OUT / aar.name}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("tag")
    parser.add_argument("--emulator", action="store_true", help="Include x86_64 for debug builds")
    args = parser.parse_args()
    if not re.fullmatch(VERSION, args.tag):
        parser.error("Expected a stable tag such as v300.04")
    build(args.source.resolve(strict=True), args.tag, args.emulator)
