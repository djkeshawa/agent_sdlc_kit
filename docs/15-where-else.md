# 15. Where else?

A bug report names one place. The same mistake often sits in the functions next to it, which were written
the same way. When a fix mends only the reported place, the bug comes back under another name.

`where-else` lists those places after a fix. It calls no model, needs a JDK 17+ and git, and takes some seconds at most in a
repository of a few hundred files.

## An example

Kafka can send a message twice. A customer was charged twice, so an agent mended `PaymentListener`:

```diff
-        store.charge(event);
+        if (seen.firstTime(key)) store.charge(event);
```

```bash
java .agent/Sdlc.java where-else
```

```text
Where else? This fix changes onPayment. These do a similar job and do not have what it added:
  src/main/java/shop/OrderListener.java  onOrder:9
  src/main/java/shop/StockListener.java  onStock:9
  src/main/java/shop/RefundListener.java  onRefund:9
Look at each: does it have the same mistake? Correct those too, and tell the person which you left and why.
Already with what the change added: onPoints in src/main/java/shop/PointsListener.java.
```

The last line is useful too: it shows a place that had it right all along.

Without a commit the command takes your open edits, or the last commit when nothing is open.
`where-else <commit>` looks from an older fix.

## When the kit speaks by itself

Only with the workflow on. With `workflow.enabled: false` the kit says nothing of this by itself, neither in its rules
nor at a commit; the command works when you run it.

| Moment | What happens |
| --- | --- |
| A commit whose subject has the word fix, bug, hotfix or defect | The commit-msg hook prints the same list, shorter and only with places that are clearly alike. The commit goes on. |
| An agent reads the project's rules | They say that a fix covers every place with the same mistake, not only the reported one. |

Nothing ever fails on this list. It is a hint where to look, and many places on it are right as they are.

At a commit the hook compares what is staged with the last commit. It gives up without a word after 3 seconds, so a large
repository can get no note; the command has no such limit. It also stays silent for a commit that changes more than 40
files or more than 6 functions.

## How it finds them

1. It reads the functions of the main code: Java, Kotlin, Groovy, Scala, C#, Go, Rust, JavaScript, TypeScript and Python. Tests and the kit's own
   folder `.agent/` are left out.
2. It compares the words of their code with the function as it was before the fix: what it calls, its types, its annotations. A word that few functions use counts more than one that all use.
3. A function that already uses a name that the fix added is told apart.

## What it does not find

- **The same mistake in another layer.** The command line and the server do one job with other words. After you
  mend the one, think of the other yourself.
- **Places in other repositories.**
- **A fix that changes only a text in quotes or a Python decorator**, such as a topic's name, an SQL statement or an added
  `@transactional`. Texts and decorators are left out of the comparison, so the function counts as unchanged.
- **Some shapes of function are not read,** among them:
  - an arrow function given to a call, as in `app.get("/", async (req, res) => {`, or written after `name:`
  - a body without braces: `x => x.id`, and Kotlin, C# or Scala bodies written after `=` or `=>`
  - a TypeScript function whose return type is written as `{ ... }` or as an arrow, or one that takes a function with a typed
    result, as in `f: (row: Row) => void`
  - an arrow function that returns an arrow function, and a Go function whose one result is `interface{}` or a `chan struct{}`
  - a `function` whose arguments have a default written as an arrow, as in `({ onClose = () => {} })`
- **Some files are not read:** those the guard keeps from agents, such as `secrets/`, and those with a line of more than
  5,000 characters or more than about 500,000 characters in all, such as bundles.
- **A fix that adds no new name**, such as two lines in another order: then a place that is right already is listed too.

## How well it does

On this kit's own history: for 43 fixes, a name that the fix added reached 66 other functions in a later commit. 14 of them were among
the first 20 of the list made at the fix, where a list drawn by chance would hold 1. The other 52 were not, so a short
list is no proof that nothing is left. Not each of the 66 was a missed place: a new name also spreads for other reasons.
