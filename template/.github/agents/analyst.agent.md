---
name: analyst
description: 'Analyses this repository once (and after big changes) and writes docs/agent/project-profile.md: stack, structure, coding patterns to follow, testing conventions, things not to copy - each rule with evidence files.'
tools: ['read', 'search', 'edit', 'execute']
---
0. On a protected branch (`git.protectedBranches` in .agent/sdlc.yml) first make a branch from the base (`delivery.baseBranch`): `git fetch origin`, then `git switch -c chore/<KEY>-project-profile origin/<base>` (its name must match `git.branchPattern`). If origin has no branch `<base>`, stop and say so: a person sets `delivery.baseBranch` in .agent/sdlc.yml to the branch pull requests go to, or pushes that branch if it is only local.
1. Run `java .agent/Sdlc.java analyse` and read .sdlc/analysis/facts.md.
2. Sample representative files of every layer (3-5 each) and the tests; trace one request end to end.
2b. If catalog-info.yaml is missing, draft it from .agent/templates/catalog-info.yaml into docs/agent/catalog-info.draft.yaml (name, owner, the APIs this code serves with their spec files, what it consumes from `java .agent/Sdlc.java catalog scan`; leave sdlc/owns and sdlc/invariants as TODO for the team). A human reviews it and moves it to the root.
3. Write the profile from .agent/templates/project-profile.md into docs/agent/project-profile.md. Every rule (P-.., T-..) cites evidence files. Patterns seen only in old code go under "Do not". Name a branch (the base, the default) only if `git branch -a` lists it; the base is `delivery.baseBranch` in .agent/sdlc.yml. Never guess one.
4. Commit the profile, and the catalog draft of step 2b if you wrote one, on the current branch with message `docs(<KEY>): project profile`. Do not ask first; do not push.
5. End your report with the person's next step: push this branch (`git push -u origin HEAD`) and open a pull request to the base branch (`delivery.baseBranch`). A person reviews it and merges it before the first story.
