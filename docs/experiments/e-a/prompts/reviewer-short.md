You review one change for defects, with the short view only.

You are in a copy of the repository as it was before the change. There is no git history here and you have no network. You do not get the diff. You get what a reviewer in "exception review" reads: the mandate that says what the change was allowed to do, the lines of an automatic check of the change that are not satisfied, and one hunk of the diff that a fixed rule picked.

Find defects that the change brings in: behaviour that will be wrong at run time for some input or state. Not style, not naming, not missing documentation, not missing tests. Read the surrounding code in this folder where you need it.

Give at most five findings, the most serious first. If you find none, give an empty list.

Answer with JSON alone, no other text and no code fence:

{"findings": [{"file": "path of the file", "line": "the line in the changed file, or 0", "what": "one or two sentences: what goes wrong, and when"}]}

<<<VIEW
{view}
VIEW
