"""Exercise the study's file boundaries without running code from an archive."""
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import integrity
from grade import FILES
from prepare import plan, sha
from profile import child_env, destination
from tabulate import write_csv


class Safeguards(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        here = patch.object(Path, "cwd", return_value=self.base)
        here.start()
        self.addCleanup(here.stop)

    def test_arguments(self):
        cases = [
            ("profile.py", "../java"),
            ("profile.py", ".", "outside", "js"),
            ("replay.py", "--archive", "../archive"),
            ("replay.py", "--archive", "archive", "--ids", "../d01"),
            ("replay.py", "--archive", "archive", "--ids", "d01", "d01"),
            ("invariants.py", "--archive", "archive", "--output", "../paired.csv"),
        ]
        for script, *args in cases:
            with self.subTest(script=script, args=args):
                process = subprocess.run([sys.executable, "-B", integrity.HERE / script, *args],
                                         cwd=self.base, capture_output=True, timeout=10)
                self.assertEqual(process.returncode, 2, process.stderr)
        self.assertEqual(list(self.base.iterdir()), [])

    def test_clean_environment(self):
        with patch.dict(os.environ, dict(PATH="ok", Jira_SITE="test", git_dir="test", http_proxy="test"), clear=True):
            self.assertEqual(set(child_env()) & set(os.environ), {"PATH"})

    def test_fixture(self):
        path = self.base / "arena"
        path.symlink_to(self.base)
        with self.assertRaises(ValueError):
            destination("java")
        path.unlink()
        path.mkdir()
        (path / "fixtures").symlink_to(self.base)
        with self.assertRaises(ValueError):
            destination("js")
        (path / "fixtures").unlink()
        for lang in ("java", "js"):
            self.assertEqual(destination(lang), path / "fixtures" / lang)
            with self.assertRaises(FileExistsError):
                destination(lang)

    def test_exclusive_csv(self):
        path = self.base / "paired.csv"
        target = self.base / "existing"
        target.write_text("preserve")
        path.symlink_to(target)
        with self.assertRaises(FileExistsError):
            write_csv(path, [{"run": "d01"}], exclusive=True)
        self.assertEqual(target.read_text(), "preserve")

    def test_archive(self):
        for item in plan()[:6]:
            uid = item["run"]
            row = dict(item, api_sha256=sha(b"source"), test_sha256=sha(b"tests"))
            folder = self.base / "archive" / uid
            folder.mkdir(parents=True)
            impl, driver, _ = FILES[item["task"], item["language"]]
            (folder / impl).write_bytes(b"source")
            (folder / driver).write_bytes(b"tests")
            (folder / "other").write_bytes(b"extra")
            with integrity.submission(row) as copy:
                self.assertEqual({p.name for p in copy.iterdir()}, {impl, driver})
                (folder / driver).write_bytes(b"changed")
                self.assertEqual((copy / driver).read_bytes(), b"tests")
            self.assertFalse(copy.exists())
            with self.assertRaisesRegex(ValueError, "digest mismatch"), integrity.submission(row):
                self.fail("Accepted changed tests")
            (folder / driver).write_bytes(b"tests")
            for path in (folder / driver, folder / impl, folder, folder.parent):
                with self.subTest(uid=uid, linked=path.name):
                    moved = path.rename(path.with_suffix(".moved"))
                    path.symlink_to(moved)
                    with self.assertRaises(ValueError), integrity.submission(row):
                        self.fail("Accepted a symbolic link")
                    path.unlink()
                    moved.rename(path)


if __name__ == "__main__":
    unittest.main()
