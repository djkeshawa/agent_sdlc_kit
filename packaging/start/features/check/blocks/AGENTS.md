## Prove a bug fix
When you fix a bug, add a test that fails without the fix. Then run `sh .agent/bin/sdlc check`
(Windows: `.agent\bin\sdlc.cmd check`) before you say it is done.
- It runs your tests on the code before and after your change. A test that passes on both does not test
  the fix: correct the test. Never delete or switch off a test to get past this.
- Report what it printed. "Could not be judged" is not a pass: say so.
