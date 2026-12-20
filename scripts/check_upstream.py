"""Check both upstream distributions before running any upstream tests."""

import argparse
import json
from pathlib import Path
import subprocess


ROOT = Path(__file__).resolve().parents[1]
TSUBASA = "github.com/AFK-in-RL/tsubasa"


def check_notices(source, reference):
    for name in ("LICENSE", "NOTICE"):
        actual = source / name
        if (actual.is_symlink() or not actual.is_file()
                or actual.read_text(encoding="utf-8") != (reference / name).read_text(encoding="utf-8")):
            raise ValueError(f"{actual} changed or missing. Review the terms before updating.")


def tsubasa_module(source):
    def go(*args):
        return json.loads(subprocess.check_output(["go", *args], cwd=source))

    module = go("list", "-mod=readonly", "-m", "-json", TSUBASA)
    if module["Path"] != TSUBASA or module.get("Replace"):
        raise ValueError("Expected the upstream tsubasa module without replacements")
    version = module["Version"]
    sums = (source / "go.sum").read_text(encoding="utf-8").splitlines()
    downloaded = go("mod", "download", "-json", f"{TSUBASA}@{version}")
    if f'{TSUBASA} {version} {downloaded["Sum"]}' not in sums:
        raise ValueError("tsubasa checksum does not match upstream go.sum")
    print(f"Using {TSUBASA} {version}")
    return Path(downloaded["Dir"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    args = parser.parse_args()
    check_notices(args.source, ROOT)
    check_notices(tsubasa_module(args.source), ROOT / "third_party" / "tsubasa")
