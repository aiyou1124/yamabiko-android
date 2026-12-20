"""Resolve a stable Yamabiko release to an immutable commit for this build."""

import argparse
import json
import os
import re
import urllib.request


UPSTREAM = "AFK-in-RL/yamabiko"
VERSION = r"v[0-9]{1,8}(?:\.[0-9]{1,8}){1,2}"
SHA = r"[a-f0-9]{40}"


def github(repo, path):
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "yamabiko-android"}
    if token := os.getenv("GH_TOKEN"):
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(f"https://api.github.com/repos/{repo}/{path}", headers=headers)
    with urllib.request.urlopen(req, timeout=30) as response:
        return json.load(response)


def resolve(version):
    if version != "latest" and not re.fullmatch(VERSION, version):
        raise ValueError("Expected 'latest' or a stable release like 'v300.04'")
    release = github(UPSTREAM, "releases/latest" if version == "latest" else f"releases/tags/{version}")
    tag = release["tag_name"]
    if (release["draft"] or release["prerelease"] or not re.fullmatch(VERSION, tag)
            or version not in ("latest", tag)):
        raise ValueError("Expected a published stable release")

    # target_commitish may be a moving branch. Peel annotated tags as well.
    obj = github(UPSTREAM, f"git/ref/tags/{tag}")["object"]
    for _ in range(8):
        if not re.fullmatch(SHA, obj["sha"]):
            raise ValueError("Invalid Git object ID")
        if obj["type"] == "commit":
            return tag, obj["sha"]
        if obj["type"] != "tag":
            break
        obj = github(UPSTREAM, f'git/tags/{obj["sha"]}')["object"]
    raise ValueError("Release tag did not resolve to a commit")


def already_published(repo, marker, code):
    page = 1
    while True:
        releases = github(repo, f"releases?per_page=100&page={page}")
        for release in releases:
            if release["draft"]:
                continue
            if marker in (release["body"] or "").splitlines():
                return True
            match = re.fullmatch(rf"android-{VERSION}-(\d+)", release["tag_name"])
            if match and int(match[1]) >= code:
                raise ValueError("This run has an older versionCode. Start a new workflow run.")
        if len(releases) < 100:
            return False
        page += 1


def plan(tag, sha):
    app_sha = os.environ["GITHUB_SHA"]
    if not re.fullmatch(SHA, app_sha):
        raise ValueError("Invalid app commit")
    repo = os.environ["GITHUB_REPOSITORY"]
    code = 100000 + int(os.environ["GITHUB_RUN_NUMBER"])
    marker = f"<!-- yamabiko {tag} {sha} {app_sha} -->"
    artifact = f"debug-{tag}-{sha}-{app_sha}"
    scheduled = os.environ["GITHUB_EVENT_NAME"] == "schedule"
    requested = os.getenv("PUBLISH") == "true"
    can_sign = os.getenv("HAS_SIGNING_KEY") == "true"
    skip = requested and already_published(repo, marker, code)
    if scheduled and not can_sign and not skip:
        # Avoid rebuilding the same debug APK on every poll. Once a key is
        # configured the next poll will produce a release even if debug exists.
        artifacts = github(repo, f"actions/artifacts?name={artifact}")["artifacts"]
        skip = any(a["name"] == artifact and not a["expired"] for a in artifacts)
    if requested and not can_sign:
        print("::notice::Release signing is not configured. Only a debug artifact is available.")
    if skip:
        print("This combination of upstream and Android source was already built.")
    return {
        "tag": tag,
        "sha": sha,
        "code": str(code),
        "marker": marker,
        "artifact": artifact,
        "skip": str(skip).lower(),
        "publish": str(requested and can_sign and not skip).lower(),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", nargs="?", default="latest")
    parser.add_argument("--actions", action="store_true")
    args = parser.parse_args()
    tag, sha = resolve(args.version)
    print(f"{tag} {sha}")
    if args.actions:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
            for key, value in plan(tag, sha).items():
                print(f"{key}={value}", file=out)
