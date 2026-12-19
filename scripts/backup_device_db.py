#!/usr/bin/env python3
"""Back up com.lix.app's lix_sessions.db (plus WAL/SHM sidecars) from a connected device."""

from __future__ import annotations

import argparse
from datetime import datetime
from pathlib import Path
import subprocess
import sys

PACKAGE_NAME = "com.lix.app"
DB_NAME = "lix_sessions.db"
SQLITE_MAGIC = b"SQLite format 3\x00"


def adb_cmd(serial: str | None, *args: str) -> list[str]:
    cmd = ["adb"]
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend(args)
    return cmd


def pull_db_file(serial: str | None, remote_name: str) -> bytes | None:
    proc = subprocess.run(
        adb_cmd(serial, "exec-out", "run-as", PACKAGE_NAME, "cat", f"databases/{remote_name}"),
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0 or not proc.stdout:
        return None
    return proc.stdout


def main() -> int:
    parser = argparse.ArgumentParser(description="Back up Lix SQLite DB from an adb-connected device.")
    parser.add_argument("--serial", help="Optional adb device serial")
    parser.add_argument("--out-dir", default=".backups", help="Destination root directory (default: .backups)")
    args = parser.parse_args()

    check = subprocess.run(
        adb_cmd(args.serial, "shell", "run-as", PACKAGE_NAME, "ls", f"databases/{DB_NAME}"),
        capture_output=True,
        text=True,
        check=False,
    )
    if check.returncode != 0:
        stderr = (check.stderr or check.stdout or "").strip()
        if "No such file or directory" in stderr or "is unknown" in stderr or stderr == f"run-as: unknown package: {PACKAGE_NAME}":
            print("No lix_sessions.db on device yet; skipping backup.")
            return 0
        print(f"Cannot inspect device DB via adb: {stderr}", file=sys.stderr)
        return 1

    db_bytes = pull_db_file(args.serial, DB_NAME)
    if not db_bytes or not db_bytes.startswith(SQLITE_MAGIC):
        print("Backup failed: pulled lix_sessions.db is empty or not a valid SQLite file.", file=sys.stderr)
        return 1

    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    target_dir = Path(args.out_dir) / f"lix_sessions_{stamp}"
    target_dir.mkdir(parents=True, exist_ok=True)
    (target_dir / DB_NAME).write_bytes(db_bytes)

    sidecars = []
    for suffix in ("-wal", "-shm"):
        data = pull_db_file(args.serial, f"{DB_NAME}{suffix}")
        if data:
            (target_dir / f"{DB_NAME}{suffix}").write_bytes(data)
            sidecars.append(suffix)

    extra = f" (with {', '.join(sidecars)})" if sidecars else ""
    print(f"Backed up {DB_NAME} ({len(db_bytes)} bytes{extra}) -> {target_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
