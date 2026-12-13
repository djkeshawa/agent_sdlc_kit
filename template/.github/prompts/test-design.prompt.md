---
name: test-design
description: 'QE: test scenarios and mind map for a Jira key, published to Confluence.'
agent: qe-designer
argument-hint: 'KEY'
---

Do your instructions for the key the user typed after the command (KEY). If a needed key is missing, ask for it.

For ordered decision rules, use `java .agent/Sdlc.java cases rank FIELD:ORDER ...` to generate
cases that isolate each priority. For expiry and reversals, `cases quota N` suggests interleavings.
Check every proposed outcome against the approved contract. Use `review help` to plan external
fault or timing controls for a separate local reviewer check.
