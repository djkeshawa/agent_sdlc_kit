# Who may open a folder

Add `src/access.js` with `export function mayOpen({ rules, groups }, person, path, day)`. It returns `true` or `false`.

A rule is `{ path, who, allow }`, for example `{ path: '/music', who: '@choir', allow: true }`. `who` is a person, a group or
`'everyone'`. `allow` is `true` or `false`. A rule can also have `until` and `final`.

- A rule holds for its folder and for everything below it.
- Only rules that concern the person count: rules for them, for a group they are in (also through another group), or for everyone.
- Of these, the rules of the nearest folder decide, going up from `path`.
- When several rules stand on that folder, a rule for the person comes before rules for groups, and those before a rule for everyone.
  When two groups disagree, the answer is no.
- `until` is the last day on which the rule holds. After that day it is as if the rule were not there.
- A rule with `final: true` cannot be changed by rules further down. If there are several such rules above each other, the highest one decides.
  On its own folder it is a rule like the others there: if another rule comes before it, it decides nothing. Then it does not bind the folders below either.
- Without any rule the answer is no.
- What is passed in stays as it is.
