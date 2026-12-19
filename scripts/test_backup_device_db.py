import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from scripts import backup_device_db


class BackupDeviceDbTests(unittest.TestCase):
    def test_skips_cleanly_when_db_not_yet_created(self) -> None:
        fake_ls = subprocess.CompletedProcess(
            args=["adb"],
            returncode=1,
            stdout="",
            stderr="ls: databases/lix_sessions.db: No such file or directory",
        )
        with mock.patch.object(subprocess, "run", return_value=fake_ls):
            with mock.patch("sys.argv", ["backup_device_db.py"]):
                self.assertEqual(backup_device_db.main(), 0)

    def test_clean_emulator_without_package(self) -> None:
        missing = subprocess.CompletedProcess(args=["adb"], returncode=1, stderr="run-as: unknown package: com.lix.app")
        with mock.patch.object(subprocess, "run", return_value=missing), mock.patch("sys.argv", ["backup"]):
            self.assertEqual(0, backup_device_db.main())

    def test_fails_closed_when_pulled_db_lacks_sqlite_magic(self) -> None:
        fake_ls = subprocess.CompletedProcess(args=["adb"], returncode=0, stdout="databases/lix_sessions.db\n", stderr="")
        fake_cat = subprocess.CompletedProcess(args=["adb"], returncode=0, stdout=b"not sqlite", stderr=b"")
        with mock.patch.object(subprocess, "run", side_effect=[fake_ls, fake_cat]):
            with mock.patch("sys.argv", ["backup_device_db.py"]):
                self.assertEqual(backup_device_db.main(), 1)

    def test_writes_db_and_wal_sidecars_when_valid(self) -> None:
        sqlite_bytes = backup_device_db.SQLITE_MAGIC + b"payload"
        wal_bytes = b"wal-data"
        fake_ls = subprocess.CompletedProcess(args=["adb"], returncode=0, stdout="databases/lix_sessions.db\n", stderr="")
        fake_db = subprocess.CompletedProcess(args=["adb"], returncode=0, stdout=sqlite_bytes, stderr=b"")
        fake_wal = subprocess.CompletedProcess(args=["adb"], returncode=0, stdout=wal_bytes, stderr=b"")
        fake_shm = subprocess.CompletedProcess(args=["adb"], returncode=1, stdout=b"", stderr=b"missing")
        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.object(subprocess, "run", side_effect=[fake_ls, fake_db, fake_wal, fake_shm]):
                with mock.patch("sys.argv", ["backup_device_db.py", "--out-dir", tmp]):
                    self.assertEqual(backup_device_db.main(), 0)
            backups = list(Path(tmp).glob("lix_sessions_*"))
            self.assertEqual(len(backups), 1)
            self.assertEqual((backups[0] / "lix_sessions.db").read_bytes(), sqlite_bytes)
            self.assertEqual((backups[0] / "lix_sessions.db-wal").read_bytes(), wal_bytes)


if __name__ == "__main__":
    unittest.main()
