#!/usr/bin/env python3
"""Which jobs already passed on exactly this code, so a release publishes those tested files instead of building and
testing everything again. Prints <job>=<run id>, or <job>= when the job has to run. Files of one platform don't count for
the other. Anything unclear (GitHub doesn't answer, a commit is gone, older than 3 days: the player might have a newer
version) means the job runs."""
import datetime, json, os, re, subprocess, sys

import yaml

REPO, FLOW = os.environ["GITHUB_REPOSITORY"], ".github/workflows/jellyrec-pc.yml"
J, S = "jellyreco/", "jellyreco/src-tauri/"
LINUX_ONLY = [J + "tools/prepare_deps_linux.sh", J + "tools/linux_*", J + "tools/appimage_*", J + "tools/dbus_tests.sh", S + "linux", S + "tauri.linux.conf.json", S + "src/mpv/gl.rs", S + "src/mpv/wl.rs"]
WINDOWS_ONLY = [J + "tools/*.ps1"]
# Only the player-check job uses these; no build does.
CHECKS = [J + "tools/player_check.ts", J + "tools/player_check.sh", J + "tools/click_check.py"]
# Not in the app, and used by no build: the texts of the release, and this check.
NEVER = [J + "WHATSNEW.txt", J + "tools/already_passed.py", J + "tools/latest_check.py"]
JOBS = {
    "windows": (["windows (arm64)", "windows (x64)"], LINUX_ONLY + CHECKS),
    "linux": (["linux"], WINDOWS_ONLY + CHECKS),
    "player-check": (["player-check"], LINUX_ONLY + WINDOWS_ONLY + [S + "src"]),
}


def git(*a):
    return subprocess.run(["git", *a], capture_output=True, text=True)


def api(path):
    return json.loads(subprocess.run(["gh", "api", f"repos/{REPO}/{path}"], capture_output=True, text=True, check=True).stdout)


def steps(sha, job):
    """What the workflow does in this job (its other jobs may have changed)."""
    flow = yaml.safe_load(git("show", f"{sha}:{FLOW}").stdout)
    return {k: v for k, v in flow["jobs"][job].items() if k not in ("if", "needs")}, flow.get("env")


def same(sha, job):
    if git("cat-file", "-e", sha + "^{commit}").returncode and git("fetch", "-q", "--depth", "1", "origin", sha).returncode:
        return False
    out = [f":(exclude,top,glob){p}" if "*" in p else f":(exclude,top){p}" for p in JOBS[job][1] + NEVER]
    return git("diff", "--quiet", sha, "HEAD", "--", ":(top)jellyreco", *out).returncode == 0 and steps(sha, job) == steps("HEAD", job)


def main():
    found = dict.fromkeys(JOBS, "")
    try:
        since = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=3)
        for run in api("actions/workflows/jellyrec-pc.yml/runs?per_page=15")["workflow_runs"]:
            if run["head_branch"] not in ("pc-test", "jellyreco") or str(run["id"]) == os.environ.get("GITHUB_RUN_ID"):
                continue
            if datetime.datetime.fromisoformat(run["created_at"].replace("Z", "+00:00")) < since:
                break
            jobs = {j["name"]: j["conclusion"] for j in api(f"actions/runs/{run['id']}/jobs?per_page=50")["jobs"]}
            for job, (names, _) in JOBS.items():
                if not found[job] and all(jobs.get(n) == "success" for n in names) and same(run["head_sha"], job):
                    found[job] = str(run["id"])
                    print(f"{job}: passed on this code in run {run['id']} ({run['head_sha'][:7]})", file=sys.stderr)
    except Exception as e:
        print(f"::warning::Everything runs again: {e}", file=sys.stderr)
        found = dict.fromkeys(JOBS, "")
    for job, run in found.items():
        print(f"{job}={run}")


if __name__ == "__main__":
    main()
