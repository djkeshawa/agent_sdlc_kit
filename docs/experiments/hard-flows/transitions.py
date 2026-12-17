"""Three versus four status workflows. A PR event is injected, never published."""
import argparse
import json
import os
import shutil
import tempfile
from pathlib import Path

from assignment import names
from prepare import LANGS, TASKS, git, write
from ticket import ITEM, STORY, Session, server


def statuses(mock):
    return [mock.S["issues"][k]["status"] for k in (STORY, ITEM)]


class Observed(Session):
    """Sample edit policy before task start, without changing the frozen ticket setup."""

    def sdlc(self, *cmd, **kwargs):
        if cmd == ("config", "check") and self.add_paths and not kwargs.get("tag"):
            yml = self.project / ".agent/sdlc.yml"
            yml.write_text(yml.read_text() + '\npaths:\n  code+: ["**/*.java"]\n')
        if cmd == ("task", "start", ITEM):
            self.early = self.edit(self.implementation)
            self.early_conventional = self.edit(self.standard)
        return super().sdlc(*cmd, **kwargs)


def test_sync(repo, arena, task, lang, three_state, add_paths=False):
    with tempfile.TemporaryDirectory() as trial, server(repo, three_state) as mock:
        p = Path(trial) / "app"
        s = Observed(repo, p, mock)
        s.add_paths = add_paths
        s.implementation = names(task, lang)[0]
        s.standard = "src/main/java/demo/Other.java" if lang == "java" else "src/other.js"
        stress = add_paths or lang == "js"
        s.prepare(arena, task, lang, stress=stress, three_state=three_state)
        setup = round(sum(c["seconds"] for c in s.rows), 2)
        policy = dict(preStart=s.early, conventionalBefore=s.early_conventional, inScope=s.edit(s.implementation),
                      outside=s.edit("unrelated/Other.java" if lang == "java" else "unrelated/other.js"),
                      conventionalAfter=s.edit(s.standard))
        assert policy["inScope"] == "allow" and policy["conventionalBefore"] == policy["conventionalAfter"] == "deny"
        assert Path(shutil.which("gh", path=s.env["PATH"])).resolve() == (repo / "tests/e2e/bin/gh").resolve()
        initial = statuses(mock)
        assert initial == ["In Progress"] * 2
        # Direct simulator event after task start. No network service except the test double.
        branch = git(p, "branch", "--show-current")
        mock.S["prs"][branch] = dict(number=1, url="https://github.test/acme/service/pull/1",
                                     state="OPEN", title="PAY-100 service", headRefOid=git(p, "rev-parse", "HEAD"), isDraft=False)
        opened = s.sdlc("sync", STORY, tag="open event")
        after = statuses(mock)
        again = s.sdlc("sync", STORY, tag="same event")
        stable = statuses(mock)
        linked = len(mock.S["links"])
        assert linked == 1 and after == stable
        assert after == (["In Progress"] * 2 if three_state else ["In Review"] * 2)
        mapped = ""
        if three_state:
            # Try intentional review-in-progress on the simulated project before delivery.
            yml = p / ".agent/sdlc.yml"
            assert "inReview: In Review" in yml.read_text()
            yml.write_text(yml.read_text().replace("inReview: In Review", "inReview: In Progress"))
            s.sdlc("config", "check", tag="check mapping")
            mapped = s.sdlc("sync", STORY, tag="explicit mapping")
            assert statuses(mock) == after
        mock.S["prs"][branch]["state"] = "MERGED"
        s.sdlc("sync", STORY, tag="merge event")
        s.sdlc("sync", STORY, tag="same merge event")
        reminders = sum("Please move the tickets" in c["body"] for c in mock.S["comments"][STORY])
        assert statuses(mock) == after and reminders == 1
        for k in [STORY, ITEM]:
            mock.S["issues"][k]["status"] = "Done"
        s.sdlc("sync", STORY, tag="closed by fixture")
        assert statuses(mock) == ["Done"] * 2
        return dict(task=task, language=lang, states=3 if three_state else 4,
                    approved=True, setupSeconds=setup, extraPaths=add_paths, guards=policy, stress=stress,
                    links=linked, reminders=reminders, before=initial, after=after, stable=stable,
                    open=opened.strip(), repeat=again.strip(), mapped=mapped.strip(), final=statuses(mock),
                    requests=len(mock.S["requests"]), commands=s.rows)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--task", choices=TASKS)
    ap.add_argument("--lang", choices=LANGS)
    ap.add_argument("--out", type=Path, default=Path("transitions"))
    opts = ap.parse_args()
    for name in ([opts.task] if opts.task else TASKS):
        for language in ([opts.lang] if opts.lang else LANGS):
            profiles = [(3, False), (4, False)] + ([(3, True), (4, True)] if language == "java" else [])
            for count, paths in profiles:
                suffix = "-paths" if paths else ""
                out = opts.out / f"{name}-{language}-{count}{suffix}.json"
                if out.exists():
                    continue
                data = test_sync(Path(os.environ["CODEROOT"]), Path(os.environ["ARENA"]), name, language, count == 3, paths)
                write(out, json.dumps(data, indent=2)+"\n")
                print(out.name, data["after"], data["repeat"], data["links"], data["reminders"], flush=True)
