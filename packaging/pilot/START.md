# Try the SDLC check on one change

Does a new test catch the bug you fixed? Use this local trial to find out before review.
Keep the extracted folder **outside your repository**. You need Java 21 or newer and Git 2.30+.
No agent, account, tokens, hooks or project setup are required.

## 1. Run the offline example

Open a terminal in this folder and run

```sh
java -version
git --version
java -jar sdlc-pilot.jar demo
```

The example disables a test in a temporary Git repository, finds the problem, restores the
test and scans again. Expect **REVIEW**, then **No blocking integrity findings**.
The demo exercises the text scan only. It removes its temporary repository afterwards.

## 2. Pick one small bug fix

Choose a **trusted** checkout with a passing build, a local change and a test for the fix.
Both commands below include committed changes since the merge base, staged edits, unstaged
edits and untracked files that Git sees. Run them from your project. Supply the actual
path to the extracted JAR and your normal target branch. Use `HEAD` for uncommitted edits alone.

```sh
java -jar "/path/to/sdlc-pilot.jar" scan origin/main
java -jar "/path/to/sdlc-pilot.jar" check origin/main
```

In PowerShell, use a path like `"C:\Tools\pilot\sdlc-pilot.jar"`.
If the base is missing, check `git branch -a` for the right name and fetch it through your usual process.

- **scan** inspects the diff for changes such as a deleted test or a disabled check.
  It skips the build. Git can still run filters configured on your machine.
- **check** adds test runs on temporary copies of both versions. Have the project's build
  tools and dependencies ready. It supports Maven Surefire, Gradle's standard Java test task
  and Vitest. Builds can run project code, access your environment, download dependencies
  and update caches. Use the same precautions as a local build. Allow several minutes.
- This JAR has no reporting service. Keep terminal output local. Filenames, test names and
  error details can identify work. Share only the anonymous counts in the feedback sheet.

## 3. Read the last line

| Result | Exit | What to do |
| --- | --- | --- |
| SCAN ONLY | 0 or 1 | No tests ran. Exit 1 means review an integrity finding. |
| EVIDENCE | 0 | At least one test failed before and passed after. Read the assertions and any notes. |
| REVIEW | 1 | Investigate the named file. Keep meaningful tests even if they pass on both versions. |
| INCOMPLETE or NO CHANGE | 2 | Check the base and the runner. An unsupported test, unstable result or exception may need manual review. |
| Cannot complete or usage | 3 | Check the command, Git history and project configuration. |

For example, a shipping fix changes `total > 50` to `total >= 50`. A new test at 50 catches
the fix. A separate test at 49 protects an existing rule. The pilot reports the latter as
a **NOTE** when an assertion in that file catches the change. In a file with no such evidence
it asks for **REVIEW**. A test that only throws before the fix needs investigation.
The full kit keeps its stricter rule. This pilot does not measure coverage or approve a merge.

Run your normal full suite and request review. Fill one row of `feedback.csv` for the change,
including an incomplete or failed attempt. Record active human minutes separately from tool
wait time. Use whole minutes, 0 for none and a blank for unknown. Use yes or no for the
last three fields. A false alarm means you investigated a finding and kept the code unchanged.
Remove the extracted folder when finished. There is no uninstall step in the repository.
