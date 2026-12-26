# 13. Lessons that prove themselves

An agent makes a mistake, someone corrects it, and weeks later another agent makes it again in another file.
A written rule helps only if the agent reads it and thinks of it at the right moment.

A **proven lesson** is a corrected mistake that the kit watches for. You give the kit the fix. The kit
checks that the lesson finds the mistake in the code before the fix, and not in the code after it. From
then on nobody has to read or remember it: the kit says the lesson when a change repeats the mistake,
and shows how it was corrected the first time.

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
In the last 1000 commits: written in 1 commit before the fix, never again after it.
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

Three things to look at when you learn a lesson:

- **Proven** or not. When the check also finds the corrected code, or finds nothing in the old code,
  nothing is saved and the kit says why.
- **Still in the code today.** Other places with the same mistake that the fix did not reach.
- **Again after it.** Commits that made the mistake again. That is what the lesson would have caught.

Without a commit the kit takes your open edits, or the last commit when nothing is open. Without `--find`
it suggests checks that it can read off a small fix. Without `--say` nothing is saved, so try a few checks first.
An agent can do all of this: when it adds a line to `docs/agent/lessons.md`, the kit tells it how.

### When code cannot show the mistake

Most mistakes in logic have no code to look for. Then the test of the fix is the proof:

```bash
java .agent/Sdlc.java lesson learn 6e4b0a4 --test src/test/java/shop/PaymentListenerTest.java \
  --say "Kafka can send a message twice: charge an order once."
```

```text
Running src/test/java/shop/PaymentListenerTest.java on the code before 6e4b0a4072aa and after it...
Proven: 1 test of it fails before the fix and passes after it: aMessageThatComesTwiceIsChargedOnce
When a change touches src/main/java/shop/PaymentListener.java, the agent is told the lesson and this test.
```

The test must be added or edited by the fix, and run with Maven, Gradle, Jest or Vitest as in
[`sdlc check`](09-check.md#which-tests-it-can-run).

A rule that neither can show, such as "ask the owner before you change this table", stays a plain line in
[`docs/agent/lessons.md`](02-setup.md#the-lessons-file), which agents read before they code.

## When the kit speaks

| Moment | What happens |
| --- | --- |
| An agent edits a file and repeats the mistake | It gets the line, the lesson and the old fix at once, once per session. It corrects the line in the same turn. |
| An agent edits code that a lesson with a test is about | It gets the lesson and the test to run, once per session. |
| Someone commits | A warning names the line. The commit goes on. |
| `sdlc check`, on your machine or in CI | A repeated mistake is a `PROBLEM` and the exit code is 1. In CI the lessons of the base branch count, so a change cannot remove the lesson it breaks. |

Only what a change adds counts. Old places with the same mistake are not held against it, and
a file that only moved repeats nothing.

`java .agent/Sdlc.java lesson list` shows every lesson and where its mistake still is. It exits with 1 when a
lesson lost its proof, for example because someone edited its check. Such a lesson says nothing until it is repaired.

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
| a caught error that disappears | `--find 'catch ($TYPE $E) { }'` |
| a new consumer group that skips old messages | `--find 'auto-offset-reset: latest'` |
| a query put together from text | `--find 'createQuery("..." + $X)'` |

`--files 'src/main/**'` says where to look. Without it the kit takes every file of the kind that
the fix changed. When more than 20 places match today, the check is likely too wide and is not saved, unless
you add `--many` because they are all wrong and only new ones matter.

## What a proof does not say

- **The check separates one mistake from one fix. It does not show that the lesson is right.** The fix itself
  can be wrong, and a check can be proven and still too wide or too narrow. A person reviews a new lesson in the
  pull request. The line for `docs/agent/proven-lessons.md` in `.github/CODEOWNERS` asks a tech lead.
- **A check sees code, not meaning.** The Kafka check above misses a listener that calls
  `repository.persist`, or that saves in a method of its own.
- **Not every mistake fits.** Of 35 small fixes in this kit's own history, 7 gave a check worth keeping, 10 a check so narrow
  that it helps little, 14 needed a test and 4 fitted neither. See [the trial](experiments/lessons.md).
- **An agent may still disagree.** The note after an edit asks it to correct the line or to tell the person
  why it is right. Only `sdlc check` fails.

To stop a lesson, delete its section in `docs/agent/proven-lessons.md`. For one place that is right as it is,
add its file to the section, as `` - except: `src/main/java/shop/Legacy.java` ``.
