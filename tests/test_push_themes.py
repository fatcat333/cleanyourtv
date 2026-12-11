"""tools/push_themes.py: the pool it prints is the pool the launcher rotates.

The tool repeats the launcher's pool rule (ThemeRotation.pool) and decides which files reach a
TV, so a drift here promises themes the TV never picks, or sends screenshots and build scripts
to it. These tests pin the rule against temporary theme folders and never open a TV: dry runs
and refused command lines only.
"""
import contextlib
import datetime
import importlib.util
import io
import json
from pathlib import Path
import shutil
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
TODAY = datetime.date(2026, 12, 11)

spec = importlib.util.spec_from_file_location("push_themes", ROOT / "tools" / "push_themes.py")
push_themes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(push_themes)


class PushThemesTest(unittest.TestCase):
    def setUp(self):
        self.base = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.base, ignore_errors=True)
        self.themes = self.base / "themes"
        self.themes.mkdir()

    def theme(self, name, config=None, text=None):
        folder = self.themes / name
        folder.mkdir(parents=True, exist_ok=True)
        if text is not None:
            (folder / "config.json").write_text(text)
        elif config is not None:
            (folder / "config.json").write_text(json.dumps(config))
        return folder

    def main(self, *args):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = push_themes.main(["--themes-dir", str(self.themes),
                                     "--today", TODAY.isoformat(), *args])
        return code, out.getvalue(), err.getvalue()

    def test_a_plain_theme_is_eligible(self):
        self.assertEqual((True, ""), push_themes.eligible(self.theme("aurora", {}), TODAY))

    def test_a_festival_theme_stays_in_on_its_last_day(self):
        folder = self.theme("christmas", {"festival_until": "2026-12-11"})
        self.assertTrue(push_themes.eligible(folder, TODAY)[0])

    def test_skipped_themes_say_why(self):
        cases = [
            (self.theme("default", {}), "default"),
            (self.theme("broken", text="{not json"), "not JSON"),
            (self.theme("missing"), "not JSON"),
            (self.theme("alist", text="[]"), "not a JSON object"),
            (self.theme("halloween", {"festival_until": "2026-11-01"}), "has passed"),
            (self.theme("baddate", {"festival_until": "soon"}), "cannot be read"),
            (self.theme("-leading", {}), "unsafe"),
            (self.theme("has..dots", {}), "unsafe"),
        ]
        for folder, why in cases:
            ok, reason = push_themes.eligible(folder, TODAY)
            self.assertFalse(ok, folder.name)
            self.assertIn(why, reason, folder.name)

    def test_a_config_over_the_launchers_64_kb_limit_is_skipped(self):
        # The launcher ignores such a config, so the printed pool must not promise it.
        folder = self.theme("huge", {"padding": "x" * (64 * 1024)})
        ok, reason = push_themes.eligible(folder, TODAY)
        self.assertFalse(ok)
        self.assertIn("64 KB", reason)

    def test_files_sent_are_the_theme_not_its_screenshots_or_scripts(self):
        folder = self.theme("aurora", {})
        for name in ("wallpaper.jpg", "CREDITS.md", "screenshot.jpg", "build.py", "README.md"):
            (folder / name).write_text("x")
        collection = folder / "wallpapers"
        collection.mkdir()
        for name in ("one.jpg", "two.PNG", "captions.txt", "notes.txt", "make.sh"):
            (collection / name).write_text("x")
        (collection / "nested").mkdir()
        self.assertEqual(
            [Path("config.json"), Path("wallpaper.jpg"), Path("CREDITS.md"),
             Path("wallpapers/captions.txt"), Path("wallpapers/one.jpg"),
             Path("wallpapers/two.PNG")],
            push_themes.files_of(folder))

    def test_a_theme_without_extras_sends_only_its_config(self):
        self.assertEqual([Path("config.json")], push_themes.files_of(self.theme("plain", {})))

    def test_dry_run_prints_the_pool_and_sends_nothing(self):
        self.theme("aurora", {})
        self.theme("default", {})
        self.theme("halloween", {"festival_until": "2026-11-01"})
        code, out, err = self.main("--dry-run")
        self.assertEqual(0, code, err)
        self.assertIn("pool (1): aurora", out)
        self.assertIn("default", out)
        self.assertIn("halloween", out)

    def test_an_unknown_theme_is_refused_with_nothing_sent(self):
        self.theme("aurora", {})
        code, out, err = self.main("--dry-run", "no-such-theme")
        self.assertEqual(2, code)
        self.assertIn("Nothing was sent", err)

    def test_a_traversal_theme_name_is_refused(self):
        outside = self.base / "outside"
        outside.mkdir()
        (outside / "config.json").write_text("{}")
        code, out, err = self.main("--dry-run", "../outside")
        self.assertEqual(2, code)
        self.assertIn("Nothing was sent", err)

    def test_no_serial_is_refused_before_any_push(self):
        self.theme("aurora", {})
        code, out, err = self.main()
        self.assertEqual(2, code)
        self.assertIn("--serial", err)

    def test_no_eligible_theme_is_refused(self):
        self.theme("default", {})
        code, out, err = self.main("--serial", "unused")
        self.assertEqual(2, code)
        self.assertIn("no eligible theme", err)

    def test_a_bad_today_is_refused(self):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = push_themes.main(["--themes-dir", str(self.themes), "--today", "soon"])
        self.assertEqual(2, code)
        self.assertIn("Nothing was sent", err.getvalue())


if __name__ == "__main__":
    unittest.main()
