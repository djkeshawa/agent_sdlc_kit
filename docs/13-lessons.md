# 13. Lessons that prove themselves

An agent makes a mistake, someone corrects it, and weeks later another agent makes it again in another file.
A written rule helps only if the agent reads it and thinks of it at the right moment.

A **proven lesson** is a corrected mistake that the kit watches for. You give the kit the fix and the code of
the mistake. The kit checks that it finds this code before the fix, and not after it. From then on nobody has to
read or remember the lesson: the kit says it when a change repeats the mistake, and shows how it was corrected
the first time.

**It only informs.** It never fails a check and never stops a commit.
It works for Copilot, Claude Code and Codex, needs a JDK 17+ and git, and calls no model.

## Learn from a fix

A Kafka listener acknowledged a message and then saved the order. When saving failed, the order was
lost. The fix, commit `8b71d7f`, turned the two lines around.

```bash
java .agent/Sdlc.java lesson learn 8b71d7f --find '$ACK.acknowledge(); ... $STORE.save($X);' \
  --say "Save first, then acknowledge: Kafka does not send an acknowledged message again."
```

```text
Proven: the check finds the mistake before 8b71d7ffe44f and not after it.
  src/main/java/shop/OrderListener.java:12  ack.acknowledge(); orders.save(order);
Kept with the lesson as its proof:
  -ack.acknowledge();
   orders.save(order);
  +ack.acknowledge();
It watches **/src/main/**/*.java.
The code today has no other place like it.
So far it has found only this one place. Would it also find the mistake in another file, with other names? If not, cut more out of it.
Saved in docs/agent/proven-lessons.md. Commit it with your change: a person reviews it there.
```

Weeks later an agent writes `InvoiceListener` and acknowledges first. Right after that edit it is told:

```text
This edit repeats a mistake that this team already corrected.
src/main/java/shop/InvoiceListener.java:12  acknowledgment.acknowledge();
Lesson: Save first, then acknowledge: Kafka does not send an acknowledged message again.
It was corrected like this in 8b71d7ffe44f:
-ack.acknowledge();
 orders.save(order);
+ack.acknowledge();
Correct it now in the same way. If this place is right as it is, leave it and tell the person why.
```

When the check also finds the corrected code, or finds nothing in the old code, nothing is saved and the kit
says why. It also lists the places **still in the code today** that the fix did not reach.

Without a commit the kit takes your open edits, or the last commit when nothing is open. Without `--say` nothing
is saved, so try a few checks first.

A rule that code cannot show, such as "ask the owner before you change this table", stays a plain line in
[`docs/agent/lessons.md`](02-setup.md#the-lessons-file), which agents read before they code. Where the team has proven
lessons, an agent that adds a plain line is told once how to prove it.

## When the kit speaks

| Moment | What happens |
| --- | --- |
| An agent edits a file and repeats the mistake | It gets the line, the lesson and the old fix at once, once per session. |
| Someone commits | A warning names the line. The commit goes on. |
| `sdlc check`, on your machine or in CI | A part "Lessons of this team" names the line. The result and the exit code stay as they are. |

`check --pr-report`, `check --mandate`, `--since`, `--landed` and `--stop-hook` do not look at lessons.

**Only a place that the change adds counts.** The kit counts the places that match before and after the change, over all
its files together. When the number does not rise, it says nothing. So you can edit an old place, move it to another file
or rename its file, and hear nothing. After an edit, the change is everything that is not committed yet, and only places in the
edited file are named. When the number rises, the kit names the lines that the change wrote, and not the same old code beside them.

The lessons are read from the working files, also in CI. A change can edit or remove a lesson: `sdlc check` names each one.

`java .agent/Sdlc.java lesson list` shows every lesson and where its mistake still is. It exits with 1 when a
lesson is not proven or cannot be used.

## What counts as proof

The kept lines of the fix are the proof. A lesson speaks only while its check finds the mistake in the lines before (`-`)
and not in the lines after (`+`). `lesson list` and `sdlc check` show any other lesson as not proven.

The commit does not have to be there. A squash merge drops it, and a shallow clone does not have it. The lesson still
speaks, and `lesson list` says in one line that the commit is not in the repository. The kit does not compare
the kept lines with the commit: that is for the person who reviews the file.

A section that the kit cannot read is named in one line, with its lesson: a file pattern such as `{a,`, a missing closing
code fence, or markers that a merge left. The other lessons go on.

**No secret is shown.** The rules are those of the commit check, and a sentence such as "It was password: ..." counts
too when the value looks real. A line that looks like it holds a password or a token is named by its path and line number only, with
`(not shown: looks like a password or a token)`. A fix that takes such a line away is not saved as a lesson. A
lesson in the file that holds one, also in its sentence or its check, is not used, and the kit names only its line. Take the secret out,
or say it in other words when it is none.

## Write a check

Write the code of the mistake and cut out what may differ. Layout, comments, the kind of quotes and a
package in front of a type do not matter.

| In a check | Stands for |
| --- | --- |
| `...` | anything, also nothing. In a statement it stops at the end of the statement. After a `;` it runs over the next statements, to the end of their block |
| `$X`, `$ORDER` | one expression. The same name twice is the same code twice |
| `$NUMBER`, `$STRING`, `$NAME` | one number, one text, one name |
| `"SELECT ..."` | a text that starts like this |
| `--without '<code>'` | keep quiet where this code is there too: inside the code found when that has a `...`, else in the same file |
| `--except 'src/main/java/shop/Money.java'` | the one file where this code is right, such as the helper that the fix added |

| Mistake | Check |
| --- | --- |
| money from a double | `--find 'new BigDecimal($NUMBER)'` |
| a listener whose failures nobody handles | `--find '@KafkaListener(...)' --without 'errorHandler'` |
| a new consumer group that skips old messages | `--find 'auto-offset-reset: latest'` |
| a query put together from text | `--find 'createQuery("..." + $X)'` |

`--files 'src/main/**'` says where to look. Without it the kit takes every file of the kind that
the fix changed. When more than 20 places match today, the check is likely too wide and is not saved, unless
you add `--many` because they are all wrong and only new ones matter.

A sentence has at most 300 signs, and the kept lines at most 40 lines and 2000 signs. A fix that needs more is not saved.

## What it misses

- **A swap.** A change that mends one place and adds another keeps the number the same, so the new place is not named.
- **Code, not meaning.** The Kafka check above misses a listener that calls `repository.persist`, or that saves in a
  method of its own. Comments are not seen either: a check cannot tell a place that explains itself in a comment.
- **Large or knotty files.** A file over 1 MB is not looked at. A place that takes too many steps to compare is given up. After an edit and
  at a commit the kit searches for about one second for all lessons together, and `sdlc check` for about thirty. Then it leaves the rest out
  and says in one line how many lessons that were.
- **A wrong lesson.** The proof shows that the check separates one mistake from one fix. It does not show that the fix was right.
- **Most mistakes.** Of 35 small fixes in this kit's own history, 7 gave a check worth keeping. See [the trial](experiments/lessons.md).

## Review the file like code

`docs/agent/proven-lessons.md` is text that agents read and are asked to follow. A sentence or a line of a diff in it can tell an agent
to do something harmful, and the kit cannot judge that. So a person reviews every change of it, as with code. The line for it
in `.github/CODEOWNERS` asks a tech lead.

To stop a lesson, delete its section. For one place that is right as it is,
add its file to the section, as `` - except: `src/main/java/shop/Legacy.java` ``.
