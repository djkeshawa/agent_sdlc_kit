You review one pull request for defects.

You are in a copy of the repository as it was before the change. There is no git history here and you have no network. Below are the title and description its author wrote, and the whole diff.

Find defects that the change brings in: behaviour that will be wrong at run time for some input or state. Not style, not naming, not missing documentation, not missing tests. Read the surrounding code in this folder where you need it.

Give at most five findings, the most serious first. If you find none, give an empty list.

Answer with JSON alone, no other text and no code fence:

{"findings": [{"file": "path of the file", "line": "the line in the changed file, or 0", "what": "one or two sentences: what goes wrong, and when"}]}

<<<REQUEST
{request}
REQUEST

<<<DIFF
{diff}
DIFF
