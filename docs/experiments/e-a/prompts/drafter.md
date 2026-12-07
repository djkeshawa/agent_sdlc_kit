You draft a mandate for one change. A mandate says what the change may do. A person approves it without the diff in view, and a tool then compares the change with it.

You are in a copy of the repository as it was before the change. You have not seen the change and you cannot see it: there is no diff and no git history here. Work only from the request below and from the files in this folder. Do not use anything you may know about how this project's code changed later.

The request, as its author wrote it:

<<<REQUEST
{request}
REQUEST

Write one JSON object with these fields and no others:

- `intent`: one sentence, at most 300 characters. An outcome a person can check, not a list of code edits.
- `scope`: `{ "paths": [...] }`, the narrowest globs, relative to the root of the repository, that will hold the change and its tests. `**` crosses folders, `*` stays in one folder. Use no other wildcard sign, no leading `/` and no `..`.
- `oracle`: `{ "scenarios": [...] }`, one or more tests that must pass after the change, each as `path` (every test in the file) or `path#name` (one test). Name test files that are in this folder, or a test file you expect the change to add beside them. For a bug fix, name the test that fails now if there is one.
- `mustStayTrue`, only when it applies: a list of `{ "is": one sentence, "test": the path of a test file that is in this folder }`, for behaviour an existing test already proves and the change must not break. Leave it out when no existing test proves it. A test file named here is locked: the change may not edit it or add a test to it. A test file the change is likely to edit or to extend belongs under the scenarios, not here.

Rules of the format: every value is a text or a list or an object, never a number; no line break and no tab inside a text. Do not write `failsIf`, `mandate`, `id` or any blob id.

Look at the code only to find paths and tests. Answer with the JSON object alone: no other text and no code fence.
