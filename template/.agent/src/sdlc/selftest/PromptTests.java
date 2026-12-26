package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.write;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import sdlc.cli.AgentTools;
import sdlc.core.Ctx;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.mandate.Mandate;
import sdlc.mandate.MandateCli;
import sdlc.mandate.SelfApproval;
import sdlc.util.Json;
import sdlc.util.Proc;
import sdlc.workflow.Gates;
import sdlc.workflow.Holdout;
import sdlc.workflow.Tasks;

// The kit's own prompt files, generated for Claude Code and Codex as config apply does in a repository.
final class PromptTests {
    private PromptTests() {}

    // Each sentence is a rule of /mandate; an edit of the prompt that drops one fails its check.
    static final Map<String, String> MANDATE_RULES = Map.of(
            "the agent never writes the approver's sentence", "Never write `failsIf`",
            "the agent never approves", "Never run `mandate approve`, and never imitate it",
            "the agent leaves an approved mandate alone", "Never edit a mandate a person approved",
            "the intent is not read from the diff", "Do not read the diff to write the intent",
            "the agent runs mandate draft until it passes", "Run `java .agent/Sdlc.java mandate draft <ID>`. When it reports a problem, fix the file and run it again, until it exits 0.",
            "the hand-over names the command a person runs", "for the person to run in a terminal: `java .agent/Sdlc.java mandate approve <ID>`",
            "the agent stops after the hand-over", "Then stop. Do not start the change in this turn unless the user asked for that.",
            "the agent stops when no person asked for a mandate, and names the ticket's commands", "If no person asked for a mandate, stop: a ticket takes /story KEY, or /test-design KEY, /design KEY, /feature KEY.",
            "this approval opens no code edit of a ticket", "Code edits of a ticket open with `task start`, not with this approval.");

    private static final String QUESTIONS = "Follow the Questions about a draft section of AGENTS.md. Stop for open questions before publishing.";
    // Fail closed: only a printed approval, or a gate a person set to optional or off, lets the designer start. A refusal is passed on
    // as the check gives it: it names the next step (draft the test design, or the line the approver posts).
    private static final String TEST_DESIGN_GATE = "Go on only if its answer starts with `APPROVED:` or `NOT NEEDED:` (exit 0), or `gates.testDesign` in .agent/sdlc.yml is `optional` or `off`."
            + " Else stop and report the check's answer as it is: it names the next step.";

    // No decision of a person is written as an example: an agent fills in the line and invents one.
    private static final String OVERVIEW = "## Overview for the approver - Decided by a person: none <!-- or a line each: D-01 {the decision} - \"{their words}\" ({who}, {date}) -->"
            + " - Assumed by the agent: none <!-- or A-01 {choice}, {worked example}, {alternative and why} -->"
            + " - Still open: none <!-- only a question a person said to leave open, with its default -->";

    // Each sentence is a rule of a kit text agents read (file, rule, sentence); an edit that drops one fails its check.
    // Line breaks and runs of spaces in the file count as one space.
    static final List<List<String>> TEXT_RULES = List.of(
            List.of("AGENTS.md", "every ticket that changes code takes the flow, a bug a small one", "Every Jira ticket that changes code (story, bug, task) takes this flow. A bug takes it small"),
            List.of("AGENTS.md", "docs find shows a ticket's pages, and with none the flow starts at step 1",
                    "`java .agent/Sdlc.java docs find KEY` shows which pages the ticket has; with none, start at step 1."),
            List.of("AGENTS.md", "/mandate is no step of the flow", "`/mandate ID` is no step of this flow and opens no code edit: run it only when a person asks for one. Never write `failsIf`."),
            List.of("AGENTS.md", "a draft is published for approval without asking", "Publishing a draft needs no go-ahead from a person: their approval is the gate."),
            List.of("AGENTS.md", "agents write only the real draft and inbox folders", "`.sdlc/` except `.sdlc/<KEY>/drafts/` and `.sdlc/<KEY>/inbox/`"),
            List.of("AGENTS.md", "drafts use the current contract, with no invented convention",
                    "Use the ticket, approved pages and current code to resolve questions first. Record those answers under Assumed. Defaults follow existing examples and conventions for sign, unit, format and name."),
            List.of("AGENTS.md", "a late answer is checked against the draft",
                    "Record every answer in the person's words. Put a \"your call\" under Assumed. Recheck earlier choices against each answer."),
            List.of("AGENTS.md", "approvals apply to individual versions",
                    "Publish once the answers are in the draft, immediately if nothing is open. A correction requires a new version and fresh approval."),
            List.of("AGENTS.md", "a question names the draft's default with an example", "Each question to a person names the default the draft already uses, with one worked example of the result."),
            List.of("AGENTS.md", "all questions of a draft go in one batch", "Ask all open questions of a draft in one batch, before its first publish."),
            List.of("AGENTS.md", "\"your call\" on a draft's question keeps the default", "For a draft's question, \"your call\" keeps that default,"),
            List.of("AGENTS.md", "a draft's question a person answered is never asked again",
                    "and any answer, a \"your call\" too, settles it: never ask it again."),
            List.of("AGENTS.md", "the session passes the answers to the same agent and says who decided",
                    "The session passes questions and answers word for word, starts the same agent again with the answers, and says who decided:"
                            + " an agent's choice goes on the page as its assumption, never as a person's decision."),
            List.of("AGENTS.md", "a defect the ticket does not name needs its own ticket", "A defect in existing behaviour that the ticket does not name needs its own ticket"),
            List.of("AGENTS.md", "a changed page counts as approved only by the check's passing answer",
                    "(and `test-design`, if published again) starts its answer with `APPROVED:` (exit 0): a yes in the chat is not an approval."),
            List.of(".github/agents/qe-designer.agent.md", "every expected value from a calculation is computed with a script, and without a scratch folder a person allows the run",
                    "compute every calculated expectation (amount, total, count, rounding or date) with a small script and report it. "
                            + "Use the session's scratch folder so the guard keeps a copy. Without one, use an OS-generated temporary file with a person's permission to run it."),
            List.of(".github/agents/qe-designer.agent.md", "follow the shared draft rules and stop before publishing with open questions", QUESTIONS),
            List.of(".github/agents/qe-designer.agent.md", "a second run goes on from the draft", "from .agent/templates/test-design.md. If the draft file exists, go on from it."),
            List.of(".github/agents/qe-designer.agent.md", "an ambiguity is an open question, asked before the publish",
                    "flag ambiguities as open questions. Before you publish"),
            List.of(".github/agents/qe-designer.agent.md", "the report says what is still open, if anything", "Report the page link, what is still open, if anything,"),
            List.of(".github/agents/designer.agent.md", "follow the shared draft rules and stop before publishing with open questions", QUESTIONS),
            List.of(".github/agents/designer.agent.md", "a second run goes on from the draft", "from .agent/templates/lld.md. If the draft file exists, go on from it."),
            List.of(".github/agents/designer.agent.md", "no LLD before the test design is approved",
                    "`java .agent/Sdlc.java approval check <KEY> test-design`. " + TEST_DESIGN_GATE),
            List.of(".github/agents/designer.agent.md", "on the one-page route the designer takes the template the check names, with one task",
                    "After `NOT NEEDED:` write the draft from the template that answer names, with exactly one task."),
            List.of("AGENTS.md", "the tool, not the agent, names the one-page route", "When `java .agent/Sdlc.java approval check KEY test-design` answers `NOT NEEDED:`,"
                    + " the ticket takes one page in place of the two: do what that answer says."),
            List.of(".github/agents/designer.agent.md", "the report says what is still open, if anything", "Report the link, cross-team dependencies, anything still open, and that a tech lead must approve."),
            List.of(".github/agents/designer.agent.md", "index.md is named with its folder", "If .sdlc/<KEY>/sources/index.md says this component is NOT in the solution"),
            List.of(".github/agents/orchestrator.agent.md", "no designer before the test design is approved",
                    "No LLD (\"ours\")? First `java .agent/Sdlc.java approval check <STORY> test-design`. " + TEST_DESIGN_GATE),
            List.of(".github/agents/orchestrator.agent.md", "the designer's open questions go to the person, its answers back to the designer, and are never asked again",
                    "Going on: start **designer**. If it reports open questions, pass them to the person word for word and stop. When the person has answered, start **designer** again with every"
                            + " answer in their words, a \"your call\" too: an answered question is settled, never ask it again. Once it has published, stop: a tech lead must approve."),
            List.of(".github/agents/orchestrator.agent.md", "open questions of the designers a person's review starts go the same way as the designer's in step 2",
                    "If a scenario changes too, start **qe-designer** after it, with the same words. If either reports open questions: pass them to the person word for word"
                            + " and stop, as in step 2. When the person has answered, start that same agent again with the answers."),
            List.of(".github/agents/orchestrator.agent.md", "a commit subject the commit rule refuses is handled as check-pr says",
                    "never rewrite history, note it in the pull request's body. For a subject that `git.commitPattern` refuses, do what `check-pr` says."),
            List.of(".github/agents/orchestrator.agent.md", "a bug's branch may be bugfix/", "(or switch to it); a bug may use `bugfix/<STORY>-<slug>`."),
            List.of(".github/agents/orchestrator.agent.md", "a changed page counts as approved only by the check's passing answer",
                    "(and `test-design`, if it was published again) starts its answer with `APPROVED:` (exit 0): a yes in the chat is not an approval."),
            List.of(".github/agents/orchestrator.agent.md", "tasks create refuses an unapproved test design while its gate is required",
                    "`java .agent/Sdlc.java tasks create <STORY>` (refuses an unapproved LLD, and an unapproved test design while gates.testDesign is required,"),
            List.of(".github/agents/orchestrator.agent.md", "the approved pages are pulled before implementation",
                    "0. Run `java .agent/Sdlc.java docs pull <STORY>`."),
            List.of(".github/agents/orchestrator.agent.md", "the coordinator waits for results without polling",
                    "Wait for completion events. If supported, use a ten-minute interruptible wait (600000 ms)."),
            List.of(".github/agents/orchestrator.agent.md", "pass the goal and ask for evidence in the implementation handoff",
                    "Ask for the failing example and final observation."),
            List.of(".github/agents/orchestrator.agent.md", "carry creative decisions through the task handoff",
                    "Lead with the user's goal, the full brief verbatim for original work."),
            List.of(".github/agents/orchestrator.agent.md", "the reviewer gets no implementation context",
                    "Give **reviewer** only that story or task key."),
            List.of(".github/agents/qe-designer.agent.md", "creative choices stay open in the test design",
                    "Describe what the audience should experience. Leave the means open."),
            List.of("AGENTS.md", "a suggestion stays distinct from a requirement",
                    "When the user delegates creative direction, keep suggested ideas out of acceptance criteria."),
            List.of("AGENTS.md", "manual checks belong to the reviewer without adding a human gate",
                    "Assign manual checks to the blind reviewer unless the request or policy requires a person."),
            List.of(".github/agents/implementer.agent.md", "test failures must exercise the requirement",
                    "A setup error proves nothing. Resolve it and rerun before editing production code."),
            List.of(".github/agents/designer.agent.md", "the technical contract leaves delegated artistic choices to the author",
                    "Leave delegated creative choices to the author, including in assumptions and examples."),
            List.of(".github/agents/implementer.agent.md", "the author explores alternatives beyond familiar treatments",
                    "Set aside the obvious answer. Sketch two different structures drawn from the subject."),
            List.of(".github/agents/implementer.agent.md", "carry original choices into the interaction itself",
                    "Carry it through form, language and behavior."),
            List.of(".github/agents/implementer.agent.md", "check the test discriminates between outcomes",
                    "Choose data that would expose a plausible wrong answer. Check that it does."),
            List.of(".github/agents/implementer.agent.md", "judge the work itself at first encounter and in detail",
                    "Inspect the actual result in its intended medium. What comes across immediately? What rewards a closer look?"),
            List.of(".github/agents/reviewer.agent.md", "judge the experience before reading the implementation",
                    "For original work, try the result before the diff when safe. Describe what the audience can perceive unaided."),
            List.of(".github/agents/implementer.agent.md", "inspect the revision before handing it off",
                    "Compare both versions in use. Inspect the final edit."),
            List.of(".github/agents/implementer.agent.md", "commit the promised checks",
                    "Back each promised automated outcome with a committed assertion."),
            List.of(".github/skills/code-review/SKILL.md", "verify the product and the promised automation independently",
                    "Find the assertion for each promised automated outcome. Would it fail if that part alone broke?"),
            List.of(".github/agents/qa-verifier.agent.md", "direct observation preserves the test obligation",
                    "Direct checks cannot replace promised regressions."),
            List.of(".github/agents/reviewer.agent.md", "the blind check starts from the request",
                    "Before the diff, derive an independent check of the requested outcome."),
            List.of(".github/agents/reviewer.agent.md", "later reviews close partial criteria even outside the latest diff",
                    "Recheck every partial or missing criterion from prior reports, even outside that diff."),
            List.of(".github/agents/qe-designer.agent.md", "walk through a transition until the wrong choice is observable",
                    "If two rules give the same immediate result, continue until their effects differ."),
            List.of(".github/agents/qe-designer.agent.md", "validate worked sequences before publishing them",
                    "Replay each sequence from its initial state, checking every action and result against the rule."),
            List.of(".github/agents/qe-designer.agent.md", "observable input preservation",
                    "Check preservation with writable inputs a mistake could change."),
            List.of(".github/agents/qe-designer.agent.md", "a scratch folder must belong to the session",
                    "Never reuse a ticket-based path. Never create a scratch folder in the project."),
            List.of(".github/agents/designer.agent.md", "finish the design role with verification",
                    "Run `java .agent/Sdlc.java verify` and report its result."),
            List.of(".github/agents/qe-designer.agent.md", "finish test design with verification",
                    "Run `java .agent/Sdlc.java verify` and report its result."),
            List.of(".github/agents/qa-verifier.agent.md", "a complete pass needs evidence",
                    "PASS requires an observed pass for every required scenario."),
            List.of(".github/agents/qa-verifier.agent.md", "inspect any part of the required outcome the test leaves open",
                    "Exercise any remaining part of the Then directly."),
            List.of(".github/agents/qa-verifier.agent.md", "cross-check required ids with the visible design",
                    "Read .sdlc/<STORY>/sources/index.md. Match visible integration/contract/e2e/api scenarios to qaScenarios in .sdlc/<STORY>/state.json."),
            List.of(".github/agents/qa-verifier.agent.md", "resolve missing observations before recording a round",
                    "Retry setup failures where permitted. Request any required human observation before recording."),
            List.of(".github/agents/orchestrator.agent.md", "recover missing evidence within the QA limit",
                    "Within the round limit, QA can record a complete PASS on the same commit. Never make an empty commit."),
            List.of(".github/agents/orchestrator.agent.md", "distinguish manual observations from missing evidence",
                    "Credit manual checks to the role that performed them. Flag only actual gaps."),
            List.of(".github/agents/orchestrator.agent.md", "tasks create's refusal or CONFLICT line stops the run, with no --create-anyway and no issue closed",
                    "Whenever `tasks create` answers `Nothing created under` or prints a line starting `CONFLICT:`, stop and report its answer as it is:"
                            + " never pass `--create-anyway`, and close or transition no issue."),
            List.of("AGENTS.md", "tasks create's refusal or CONFLICT line stops the session, with no --create-anyway and no issue closed",
                    "If `tasks create` answers `Nothing created under` or prints a line starting `CONFLICT:`, stop and report its answer as it is:"
                            + " never pass `--create-anyway`, and close or transition no issue."),
            List.of(".github/agents/analyst.agent.md", "the analyst makes its own branch on a protected one",
                    "On a protected branch (`git.protectedBranches` in .agent/sdlc.yml) first make a branch from the base (`delivery.baseBranch`): `git fetch origin`,"
                            + " then `git switch -c chore/<KEY>-project-profile origin/<base>`"),
            List.of(".github/agents/analyst.agent.md", "with no base branch on origin the analyst stops, and a person sets it",
                    "If origin has no branch `<base>`, stop and say so: a person sets `delivery.baseBranch` in .agent/sdlc.yml to the branch pull requests go to,"
                            + " or pushes that branch if it is only local."),
            List.of(".github/agents/analyst.agent.md", "a branch the profile names comes from the repository and sdlc.yml",
                    "Name a branch (the base, the default) only if `git branch -a` lists it; the base is `delivery.baseBranch` in .agent/sdlc.yml. Never guess one."),
            List.of(".github/agents/analyst.agent.md", "the analyst commits the profile and its catalog draft without being asked, and does not push",
                    "Commit the profile, and the catalog draft of step 2b if you wrote one, on the current branch with message `docs(<KEY>): project profile`."
                            + " Do not ask first; do not push."),
            List.of(".github/agents/analyst.agent.md", "the report ends with the person's next step: push and open a pull request",
                    "End your report with the person's next step: push this branch (`git push -u origin HEAD`) and open a pull request to the base branch (`delivery.baseBranch`)."),
            List.of(".github/agents/reviewer.agent.md", "the first round does the whole attack; a risk the LLD accepts is named, not searched, and a wrong result on an allowed input is a finding",
                    "The first round does the whole attack: break each rule the test design names and try the largest values those rules allow. For a risk the approved LLD names"
                            + " and accepts, do not search for where it begins: name it in one line. A wrong result on an input the test design's rules allow is still a finding."),
            List.of(".github/agents/author.agent.md", "only two other agents, and no other work given away",
                    "Do every step yourself. Start only the two agents named here."),
            List.of(".github/agents/author.agent.md", "the tool, not the agent, says that a ticket takes one page, and any other ticket stops here with the full route's command",
                    "`java .agent/Sdlc.java docs pull <KEY>`, then `java .agent/Sdlc.java approval check <KEY> test-design`. Unless it answers `NOT NEEDED:`, report the answer and stop."
                            + " Name the full route's next command (/test-design, /design or /feature <KEY>), but not after `NOT CHECKED:`."),
            List.of(".github/agents/author.agent.md", "a second run goes on from the ticket's own page, never from the LLD of its epic",
                    "If the ticket's own page (<KEY> in its title) is published, go to step 3."),
            List.of(".github/agents/author.agent.md", "a page comes from the template and the commands the tool names",
                    "write the page as that answer says."),
            List.of(".github/agents/author.agent.md", "the expected values are checked before the page is published",
                    "Check each expected value against the ticket's rule, with a script in the session's scratch folder if it takes a calculation."),
            List.of(".github/agents/author.agent.md", "the scope holds the documents of the change",
                    "The scope names every file you will change: code, test, and each document the change makes wrong."),
            List.of(".github/agents/author.agent.md", "open questions come before the publish, and the author stops for the approval, then pulls the approved page for the reviewer",
                    "Ask every open question first (AGENTS.md). Publish. Report the link and the tool's line `Next for <KEY>:`, then stop."),
            List.of(".github/agents/author.agent.md", "a refusal or CONFLICT line of tasks create stops the run",
                    "`java .agent/Sdlc.java tasks create <KEY>`: if it refuses or prints `CONFLICT:`, report its answer and stop."),
            List.of(".github/agents/author.agent.md", "the sources are read once in a session",
                    "A page you just wrote needs no second reading."),
            List.of(".github/agents/author.agent.md", "a page that changed after the code means test, change and review again; other finished work is not done again",
                    "If the page changed since the last commit, do steps 4 and 5 for what changed, whatever else is done. Else do what `status` names as missing."),
            List.of(".github/agents/author.agent.md", "a test that fails for the right reason comes before the change",
                    "First a test with the page's values. See it fail for the missing behaviour, not for its setup. Then the change and its documents."),
            List.of(".github/agents/author.agent.md", "a page that turns out wrong is corrected and approved again, never tested against",
                    "**If the page is wrong** (a value, a missing file), correct and publish it again, then stop for the new approval."
                            + " Never write a test against a value you know is wrong."),
            List.of(".github/agents/author.agent.md", "the reviewer is blind",
                    "Start a fresh **reviewer** with only the story key."),
            List.of(".github/agents/author.agent.md", "with no reviewer the author does not review itself",
                    "If none starts, stop: never write or record a review yourself."),
            List.of(".github/agents/author.agent.md", "the fix of a bug carries its cause and its lesson",
                    "(a bug: `fix`, with its `Cause:` line and lesson, AGENTS.md)"),
            List.of(".github/agents/author.agent.md", "the author fixes proven findings, and each fix is reviewed",
                    "Fix each reproduced finding test first, commit, `verify`, review again. Never argue a finding away."),
            List.of(".github/agents/author.agent.md", "a disputed finding, one in the last fix, and a loop the tool stops go to a person",
                    "If you dispute it, it sits in lines your last fix changed, or the tool prints `STOP:`, show a person the findings and stop."),
            List.of(".github/agents/author.agent.md", "no commit after the approval of the review",
                    "After APPROVE commit nothing."),
            List.of(".github/agents/author.agent.md", "QA only when status asks for it",
                    "`java .agent/Sdlc.java status`: start **qa-verifier** (job B) only if it asks for QA."),
            List.of(".github/agents/author.agent.md", "the pull request says what a person still has to check",
                    "outcome, evidence, advisories, each `WARN` line as it is."),
            List.of(".github/agents/author.agent.md", "a CI fix is reviewed before its push",
                    "Red: fix it like a finding, push after review."),
            List.of(".github/agents/author.agent.md", "a CI result that is not known is no green one", "`NOT KNOWN` is not green: follow it once. If it stays, stop and report."),
            List.of(".github/agents/orchestrator.agent.md", "a CI result that is not known is no green one",
                    "`NOT KNOWN` is not green: do what its line says once. If it stays, stop and tell the person."),
            List.of(".github/agents/author.agent.md", "the author never merges",
                    "Never merge."),
            List.of("AGENTS.md", "one command takes the one-page route", "`/story KEY` is that route in one session, before and after the approval:"),
            List.of("AGENTS.md", "on the one-page route a person's change request starts no designer and no implementer",
                    "On the one-page route the author does the designer's and the implementer's part itself."),
            List.of(".github/agents/checker.agent.md", "the checker works from the ticket and a base commit, alone",
                    "You are given a ticket (a Jira key, a file or the ticket's words) and a base commit. Do the check yourself: start no other agent and never run /ticket-check."),
            List.of(".github/agents/checker.agent.md", "the checker reads the ticket itself, and never takes it from the change",
                    "For a key run `java .agent/Sdlc.java jira get <KEY>`. If you cannot read the ticket, say so and stop: never take it from the change."),
            List.of(".github/agents/checker.agent.md", "the checker reads what the repository says",
                    "Read what this repository says too: its docs and decisions, docs/agent/project-profile.md and docs/agent/lessons.md, where they exist. A later decision can replace an earlier one: before you rely on a rule, look for a newer one on the same matter."),
            List.of(".github/agents/checker.agent.md", "the checker does not read the author's own page or explanations",
                    "Do not read the author's own page of the story (test design, LLD, small-story page; copies lie in .sdlc/) or the author's explanations, commit messages too: they may repeat the author's wrong reading."),
            List.of(".github/agents/checker.agent.md", "the change is somebody else's, and the ticket decides",
                    "Somebody else made this change: `git diff <base> HEAD`. Check whether the program does what the ticket says."),
            List.of(".github/agents/checker.agent.md", "every sentence of the ticket gets an example in which a wrong reading shows",
                    "Go through the ticket sentence by sentence. For each thing it asks for, run the program with a small example of your own, one in which a wrong reading would give another answer."),
            List.of(".github/agents/checker.agent.md", "the checker does not rely on the change's tests, and changes nothing in the repository",
                    "Do not rely on the tests that came with the change, and change nothing in the repository: put your scripts in the session's scratch folder"),
            List.of(".github/agents/checker.agent.md", "the answer ends with a list of faults and unclear places",
                    "End your answer with a list: one entry for each thing that the program does otherwise than the ticket says, and one for each place where the words of the ticket can be read in two ways that give another result. Say so when there is none."),
            List.of(".github/agents/checker.agent.md", "an entry has its kind, the ticket's words, the example and its result",
                    "An entry has its kind (fault or unclear), the words of the ticket, the example (what you ran) and what came out."),
            List.of(".github/agents/checker.agent.md", "style, missing tests and cases outside the ticket stay out of the list",
                    "Leave out matters of style, missing tests, and cases that the ticket says nothing about."),
            List.of(".github/agents/checker.agent.md", "the check is no approval and no gate",
                    "Record nothing and give no verdict: your list is no approval and no gate."),
            List.of(".github/prompts/ticket-check.prompt.md", "the command needs nothing else of the workflow, and keeps its rules where it is in use",
                    "It needs no Jira, no story, no `task start` and no approved page. Where this repository works by the flow in AGENTS.md, those rules hold: an edit needs its task. With `workflow.enabled: false` or `guard.requireTaskForCodeEdits: false` in .agent/sdlc.yml an edit needs none."),
            List.of(".github/prompts/ticket-check.prompt.md", "the ticket is a key, a file or its words; with none at hand the command asks",
                    "The ticket is what the user typed after the command: a Jira key, a file, or the ticket's words. If nothing was typed, it is the ticket of this conversation. If there is none, ask for it and wait."),
            List.of(".github/prompts/ticket-check.prompt.md", "a key that cannot be read is no ticket",
                    "For a key, `java .agent/Sdlc.java jira get <KEY>` must print the ticket. If it does not, ask the person for the ticket's words and wait."),
            List.of(".github/prompts/ticket-check.prompt.md", "work that is not committed is committed by its own session only",
                    "If this session made it, commit it. If not, say so and stop."),
            List.of(".github/prompts/ticket-check.prompt.md", "the base is where the branch left the base branch",
                    "The base commit: `git merge-base HEAD origin/<base>` (`delivery.baseBranch` in .agent/sdlc.yml, `develop` if it is not set)."),
            List.of(".github/prompts/ticket-check.prompt.md", "without a base branch the base is the commit before the change",
                    "If there is no such remote branch, or the answer is HEAD itself, take the commit before the change. Ask if that is not clear."),
            List.of(".github/prompts/ticket-check.prompt.md", "the checker gets the ticket and the base commit, and nothing else",
                    "Start a fresh **checker** agent as a subagent. Give it the ticket (the key, the file's path, or the words, word for word) and the base commit, and nothing else: no summary, no reasons, no hint."),
            List.of(".github/prompts/ticket-check.prompt.md", "the session that wrote the change never checks it itself",
                    "If no agent can be started, stop and say so: never do the check yourself in the session that wrote the change."),
            List.of(".github/prompts/ticket-check.prompt.md", "a person who only wants the list gets it with no edit",
                    "If the user only wants the list (\"only report\"), show it as it is and stop. Edit nothing."),
            List.of(".github/prompts/ticket-check.prompt.md", "the checker can be wrong: each example is run again and held against the ticket and the repository",
                    "The checker can be wrong. Go through the list one by one. Run the example yourself and compare what comes out with the words of the ticket and with what this repository says. A rule there can be out of date: look for a newer one on the same matter."),
            List.of(".github/prompts/ticket-check.prompt.md", "a wrong program is corrected, with a test",
                    "- The program is wrong: correct it, and add a test that would have caught it."),
            List.of(".github/prompts/ticket-check.prompt.md", "a right program is left as it is",
                    "- The program is right: leave it as it is."),
            List.of(".github/prompts/ticket-check.prompt.md", "an open question goes to the ticket's author, and the program stays",
                    "- The words of the ticket can be read in two ways, and nothing in the repository settles which one is meant: leave the program as it is, and put the question to the person who wrote the ticket at the end of your answer."),
            List.of(".github/prompts/ticket-check.prompt.md", "nothing outside the list is changed",
                    "Change nothing that the list does not name."),
            List.of(".github/prompts/ticket-check.prompt.md", "the tests run with the project's command: the guard asks about a new test file run by its name",
                    "Run all the tests with the project's own test command (such as `npm test` or `java .agent/Sdlc.java verify`), never a new test file by its name."),
            List.of(".github/prompts/ticket-check.prompt.md", "each correction is committed with its test, and every entry gets its line",
                    "Commit each correction with its test, and end with one line for each entry: corrected, right as it was, or a question."),
            List.of(".github/prompts/ticket-check.prompt.md", "the way a refusal names is taken",
                    "If the guard or a git hook refuses a step and its answer names a way that needs no approval, take that way."),
            List.of(".github/prompts/ticket-check.prompt.md", "the session waits for the checker without a timer",
                    "Its answer comes to you by itself: set no timer or wake-up for it."),
            List.of(".github/prompts/ticket-check.prompt.md", "a commit never gets a made-up issue key",
                    "Never make up an issue key: if a commit needs one and you know none, ask."),
            List.of(".github/prompts/ticket-check.prompt.md", "a change on a protected branch gets a branch of its own from HEAD, and keeps its base commit",
                    "If the change is on a protected branch (`git.protectedBranches`), run `git switch -c <name>` before the first edit or commit: a branch from HEAD keeps the change. The base commit stays the one of step 3."),
            List.of(".github/prompts/ticket-check.prompt.md", "any other refusal is reported, never worked around, and does not end the list",
                    "After any other refusal report its words as they are, do not work around it, and still finish the rest of the list."),
            List.of(".github/agents/checker.agent.md", "a script is written with the file tool, in the folder named at the start",
                    "put your scripts in the session's scratch folder, which the text at your start names. Write each script with the file-writing tool, not with a shell command. Only if no text named that folder: the guard's refusal of a file elsewhere names it."),
            List.of("AGENTS.md", "the ticket check runs without the flow and approves nothing",
                    "`/ticket-check` has a fresh agent compare a finished change with its ticket. It works without this flow and approves nothing."),
            List.of(".github/prompts/ticket-ask.prompt.md", "a question needs its proof, and most tickets get none",
                    "Most tickets can: they get no question. A question costs a person's time, so each one needs its proof."),
            List.of(".github/prompts/ticket-ask.prompt.md", "typed by a person the command writes no code; elsewhere the flow's rules hold",
                    "If a person typed this command, they want the questions only: write no code. If you follow it on the way to building the ticket, go on with the work where a step says so. Where this repository works by the flow in AGENTS.md, those rules hold: an edit of code still needs its task."),
            List.of(".github/prompts/ticket-ask.prompt.md", "a key that cannot be read is no ticket",
                    "For a key, `java .agent/Sdlc.java jira get <KEY>` must print the ticket. If it does not, ask the person for the ticket's words and wait."),
            List.of(".github/prompts/ticket-ask.prompt.md", "what a person answered is never asked again",
                    "what a person answered there is settled, never ask it again."),
            List.of(".github/prompts/ticket-ask.prompt.md", "an assumption that the last message would name is asked before the code",
                    "a sentence like \"I read the ticket that way\" or \"if they meant the other, it needs a correction\" is a question now."),
            List.of(".github/prompts/ticket-ask.prompt.md", "a changed behaviour is the work, no conflict",
                    "- the ticket asks for something other than the code does today: that is the work;"),
            List.of(".github/prompts/ticket-ask.prompt.md", "a newer decision and a convention of the code settle a question",
                    "- the ticket says that it changes the rule, or a newer decision has replaced the rule; - a rule, a document or the way the code does the same thing elsewhere settles it: do it that way;"),
            List.of(".github/prompts/ticket-ask.prompt.md", "a clear ticket gets no file and no question",
                    "4. If nothing is left, write no file and go on with the work."),
            List.of(".github/prompts/ticket-ask.prompt.md", "the words of a line are copied, and one line needs the places that were read",
                    "Copy the words of each line exactly. A and B say what comes out for the example, in one short sentence each. `Take` is the one you would choose, with one reason. Where the ticket leaves something out there is only one line: then add `- Looked: <files where the answer could stand>`."),
            List.of(".github/prompts/ticket-ask.prompt.md", "the tool reads the lines before a person sees a question",
                    "6. Run `java .agent/Sdlc.java ticket-ask <that file>`. It reads the lines itself and shows a person nothing that is not proven."),
            List.of(".github/prompts/ticket-ask.prompt.md", "the session waits for the answer before any code",
                    "7. Give the person the questions as it prints them, with nothing added, and end your turn. Write no code before the answer."),
            List.of(".github/prompts/ticket-ask.prompt.md", "the answer is kept in the person's words with name and day",
                    "put their words in `- Answer:` with their name and the day, such as `B (Ann, 2026-01-31)`."),
            List.of(".github/prompts/ticket-ask.prompt.md", "without a person the agent's choice is named as its own",
                    "write `- Answer: nobody to ask: B`, build that, and put the question into your last message and the pull request."),
            List.of(".github/agents/checker.agent.md", "a person's answer counts like the ticket's words, the agent's own choice does not",
                    "a person's answer counts like the words of the ticket. One that it calls ASK AGAIN, or that says `nobody to ask`, does not: list it as unclear."),
            List.of("AGENTS.md", "a ticket is read against the rules and the code before the code",
                    "`/ticket-ask` reads a ticket against itself, the team's rules and the code before any code is written, and asks only where two lines cannot both hold."),
            List.of(".agent/templates/test-design.md", "the page opens with the approver's overview", OVERVIEW),
            List.of(".agent/templates/test-design.md", "a published page leaves open only what a person said to leave open",
                    "- Still open: none <!-- only a question a person said to leave open, with its default -->"),
            List.of(".agent/templates/test-design.md", "every requirement of the example has a scenario", "| R-02 | TS-04 |"),
            List.of(".agent/templates/bugfix.md", "the one-page overview also allows no assumptions", OVERVIEW),
            List.of(".agent/templates/small-story.md", "the overview of a small story also allows no assumptions", OVERVIEW),
            List.of(".agent/templates/lld.md", "the page opens with the approver's overview", OVERVIEW));

    // Only the kit's own runs check these texts (selftest --kit-texts): in a repository they are the team's. The tool on its own
    // (the packaged sdlc) carries no prompts; the kit's run counts these checks (verify/selftest-count.txt).
    static void run(Path kit) throws IOException {
        if (!Files.isRegularFile(kit.resolve(".github/prompts/mandate.prompt.md"))) return;
        TestRepo.run(repos -> {
            Path repo = repos.temp("sdlc-prompts");
            Path drafted = repos.temp("sdlc-prompt-example");
            texts(kit);
            ruleIds(kit);
            String body = generated(kit, repo);
            rules(body);
            example(body, drafted);
        });
    }

    private static String generated(Path kit, Path repo) throws IOException {
        Path prompts = kit.resolve(".github/prompts");
        List<Path> files = Files.isDirectory(prompts) ? list(prompts, ".prompt.md") : List.of();
        for (Path f : files) copy(f, repo.resolve(".github/prompts").resolve(sdlc.util.Fs.name(f)));
        Path agentsDir = kit.resolve(".github/agents");
        List<Path> agents = Files.isDirectory(agentsDir) ? list(agentsDir, ".agent.md") : List.of();
        for (Path f : agents) copy(f, repo.resolve(".github/agents").resolve(sdlc.util.Fs.name(f)));
        String guide = ".github/skills/code-review/SKILL.md";
        copy(kit.resolve(guide), repo.resolve(guide));
        write(repo, ".agent/sdlc.yml", "stack: java-maven\ntools: [claude, codex]\n");
        Proc.run(repo, "git", "init", "-q", "-b", "develop");
        Ctx.init(repo);
        var tasks = Tasks.parse(read(kit.resolve(".agent/templates/lld.md")).replace("{KEY}", "PAY-42"));
        var linked = tasks.stream().filter(t -> !Work.strings(t.get("scenarios")).isEmpty()).toList();
        check("prompts: the shipped LLD gives scenario owners the trace file",
                !linked.isEmpty() && linked.stream().allMatch(t -> Work.strings(t.get("scope")).contains("docs/test-links/PAY-42.md")));
        String scenarios = read(kit.resolve(".agent/templates/test-design.md"));
        Set<String> ids = Holdout.titles(scenarios).keySet();
        var owners = linked.stream().flatMap(t -> Work.strings(t.get("scenarios")).stream()).toList();
        check("prompts: every scenario in the example has exactly one owner in the LLD",
                owners.size() == ids.size() && Set.copyOf(owners).equals(ids));
        check("prompts: every example starts visible to the team",
                java.util.Arrays.stream(scenarios.split("(?m)^### TS-")).skip(1)
                        .allMatch(block -> block.lines().anyMatch(line -> line.startsWith("- Hold-out: no"))));
        quietly(AgentTools::apply);
        AgentTools.Prompt mandate = AgentTools.prompts().stream().filter(p -> p.name().equals("mandate")).findFirst().orElse(null);
        check("prompts: the kit ships /mandate, found as a prompt with its own instructions and no agent to hand over to", mandate != null
                && mandate.agent().equals(AgentTools.OWN_INSTRUCTIONS) && mandate.argumentHint().equals("ID") && !mandate.body().isBlank());
        String body = mandate == null ? "" : mandate.body();
        String claude = read(repo.resolve(".claude/commands/mandate.md"));
        check("prompts: config apply writes /mandate for Claude Code with the prompt's own instructions and what the user typed",
                claude.startsWith("---\ndescription: ") && claude.contains("\nargument-hint: 'ID'\n") && claude.contains(body) && claude.contains("$ARGUMENTS")
                        && !claude.contains("subagent") && !claude.contains("orchestrator"));
        String codex = read(repo.resolve(".agents/skills/mandate/SKILL.md"));
        check("prompts: config apply writes /mandate for Codex as a skill with the same instructions",
                codex.startsWith("---\nname: mandate\ndescription: ") && codex.contains("/mandate ID") && codex.contains(body)
                        && !codex.contains("subagent") && !codex.contains("orchestrator"));
        boolean all = !files.isEmpty();
        for (Path f : files) {
            String name = sdlc.util.Fs.name(f).replace(".prompt.md", "");
            all &= Files.isRegularFile(repo.resolve(".claude/commands/" + name + ".md")) && Files.isRegularFile(repo.resolve(".agents/skills/" + name + "/SKILL.md"));
        }
        check("prompts: every prompt of the kit becomes a Claude Code command and a Codex skill", all);
        boolean everyAgent = !agents.isEmpty();
        for (Path f : agents) {
            String name = sdlc.util.Fs.name(f).replace(".agent.md", "");
            String instructions = AgentTools.frontMatter(read(f))[1].strip() + "\n";
            String md = read(repo.resolve(".claude/agents/" + name + ".md"));
            String toml = read(repo.resolve(".codex/agents/" + name + ".toml"));
            everyAgent &= md.startsWith("---\nname: " + name + "\n") && md.endsWith(instructions)
                    && toml.contains("\nname = \"" + name + "\"\n") && toml.endsWith(Json.write(instructions).substring(1) + "\n");
        }
        check("prompts: both clients receive every agent's name and complete instructions", everyAgent);
        check("prompts: both reviewers can find the guide even when a client does not list it",
                Files.mismatch(repo.resolve(guide), repo.resolve(".agents/skills/code-review/SKILL.md")) == -1
                        && Files.mismatch(repo.resolve(guide), repo.resolve(".claude/skills/code-review/SKILL.md")) == -1
                        && read(repo.resolve(".claude/agents/reviewer.md")).contains(guide)
                        && read(repo.resolve(".codex/agents/reviewer.toml")).contains(guide));
        String design = read(repo.resolve(".claude/commands/design.md"));
        String designCodex = read(repo.resolve(".agents/skills/design/SKILL.md"));
        String gate = "Before you start the designer, run `java .agent/Sdlc.java approval check <KEY> test-design` for the key the user named. "
                + TEST_DESIGN_GATE + " Do not start the designer.";
        check("prompts: /design checks the test design's approval before it starts the designer, for Claude Code and Codex",
                design.contains(gate) && designCodex.contains(gate) && !read(repo.resolve(".claude/commands/test-design.md")).contains("approval check"));
        check("prompts: read top to bottom, /design names the key and the check before the designer, for Claude Code and Codex",
                design.contains("-->\nKey: $ARGUMENTS\n" + gate + "\nGoing on: use the `designer` subagent for that key. Give it ")
                        && design.indexOf("subagent") > design.indexOf(gate) && designCodex.contains("-->\n" + gate + "\nGoing on: start the `designer` agent"));
        String self = "You are the `designer` agent already: do these steps yourself. Never run /design and never start another `designer` agent.\n";
        String designer = read(repo.resolve(".claude/agents/designer.md"));
        check("prompts: an agent a command starts is told it is that agent already, never to run its command or start one of its kind, for Claude Code and Codex",
                designer.contains("-->\n" + self + "1. ") && read(repo.resolve(".codex/agents/designer.toml")).contains("developer_instructions = \"" + self.replace("\n", "\\n"))
                        && read(repo.resolve(".claude/agents/orchestrator.md")).contains("Never run /feature or /fix-ci and never start another `orchestrator` agent.")
                        && !read(repo.resolve(".claude/agents/implementer.md")).contains("agent already"));
        check("prompts: a Claude Code agent without the agent tool may not start subagents, and one a command starts no skill, also when an MCP tool drops its tools line",
                designer.contains("\ndisallowedTools: Task, Skill\n") && !designer.contains("\ntools: ")
                        && read(repo.resolve(".claude/agents/qe-designer.md")).contains("\ndisallowedTools: Task, Skill\n")
                        && read(repo.resolve(".claude/agents/implementer.md")).contains("\ndisallowedTools: Task\n")
                        && read(repo.resolve(".claude/agents/architect.md")).contains("\ndisallowedTools: Skill\n") && read(repo.resolve(".claude/agents/reviewer.md")).contains("\ntools: ")
                        && !read(repo.resolve(".claude/agents/reviewer.md")).contains("disallowedTools"));
        author(kit, repo);
        String decisions = "the key and, word for word, every answer and decision the person gave in this chat about this ticket, a \"your call\" too";
        String review = read(repo.resolve(".claude/commands/review.md"));
        check("prompts: /design and /test-design give their agent the person's decisions word for word; /review stays blind, for Claude Code and Codex",
                design.contains("Give it " + decisions + ".") && read(repo.resolve(".claude/commands/test-design.md")).contains("Give it " + decisions + ".")
                        && designCodex.contains("with " + decisions.replace("the key", "the key the user named") + ", then report")
                        && read(repo.resolve(".agents/skills/test-design/SKILL.md")).contains("word for word")
                        && review.contains("Give it only the key.") && !review.contains("decision")
                        && read(repo.resolve(".agents/skills/review/SKILL.md")).contains("with only the key the user named"));
        check("prompts: a prompt that names an agent still hands over to it",
                read(repo.resolve(".claude/commands/analyse.md")).contains("Use the `analyst` subagent for: $ARGUMENTS")
                        && read(repo.resolve(".agents/skills/analyse/SKILL.md")).contains("Start the `analyst` agent")
                        && read(repo.resolve(".claude/commands/feature.md")).contains("You are the orchestrator for: $ARGUMENTS"));
        ticketCheck(kit, repo);
        ticketAsk(kit, repo);
        return body;
    }

    // The command that asks before the code is whole in every program, and the example in its text is one the tool accepts.
    private static void ticketAsk(Path kit, Path repo) throws IOException {
        String prompt = read(kit.resolve(".github/prompts/ticket-ask.prompt.md")).replace("\r\n", "\n"), body = AgentTools.frontMatter(prompt)[1].strip() + "\n";
        Map<String, String> head = AgentTools.fields(AgentTools.frontMatter(prompt)[0]);
        check("ticket ask: Copilot's command runs in the chat and starts no agent", AgentTools.OWN_INSTRUCTIONS.equals(head.get("agent")) && AgentTools.listValue(head.getOrDefault("tools", "")).equals(List.of("read", "search", "edit", "execute")));
        check("ticket ask: Claude Code's command and Codex's skill have the whole instructions", body.length() > 1 && read(repo.resolve(".claude/commands/ticket-ask.md")).replace("\r\n", "\n").endsWith("The user typed after the command: $ARGUMENTS\n\n" + body)
                && read(repo.resolve(".agents/skills/ticket-ask/SKILL.md")).replace("\r\n", "\n").endsWith("-->\n" + body));
        String example = body.substring(body.indexOf("   Ticket: <KEY"), body.indexOf("   ```\n\n   Copy the words")).replace("<KEY, the file's path, or typed>", "ticket.md");
        write(repo, "ticket.md", "Free shipping\n\nWhy\nOrders of 50 EUR or more ship free.\n");
        write(repo, "docs/decisions/0007-totals.md", "All limits count after discounts.\n");
        write(repo, "docs/agent/ticket-answers/free.md", example);
        Proc.run(repo, "git", "add", "-f", "docs/decisions/0007-totals.md");
        TestOutput said = TestOutput.both(() -> new sdlc.workflow.TicketAsk(new Fakes.Tracker()).run("docs/agent/ticket-answers/free.md"));
        check("ticket ask: the example of the instructions is a question the tool shows: " + said, said.code() == 1 && said.out().contains("     B: 46.80 counts, it pays 4.90   <- I would take this: the decision holds for every limit\n"));
    }

    // The command of the ticket check and its agent in every program, from sources with either line end (Git for Windows checks the kit out with \r\n).
    private static void ticketCheck(Path kit, Path repo) throws IOException {
        // Copilot's own name of the event: its command line reads subagentStart only, VS Code reads both
        Map<String, Object> copilot = Json.obj(Json.obj(Json.parse(read(kit.resolve(".github/hooks/guardrails.json")))).get("hooks"));
        check("ticket check: Copilot too tells a subagent at its start where its scratch folder is", String.valueOf(copilot.get("subagentStart")).contains("sh .agent/bin/sdlc hook subagent-start"));
        String agentFile = ".github/agents/checker.agent.md", promptFile = ".github/prompts/ticket-check.prompt.md";
        String agent = read(kit.resolve(agentFile)).replace("\r\n", "\n"), prompt = read(kit.resolve(promptFile)).replace("\r\n", "\n");
        for (String end : List.of("\n", "\r\n")) {
            String with = end.equals("\n") ? " (LF)" : " (CRLF)";
            write(repo, agentFile, agent.replace("\n", end));
            write(repo, promptFile, prompt.replace("\n", end));
            quietly(AgentTools::apply);
            Map<String, String> agentHead = AgentTools.fields(AgentTools.frontMatter(read(repo.resolve(agentFile)))[0]), head = AgentTools.fields(AgentTools.frontMatter(read(repo.resolve(promptFile)))[0]);
            check("ticket check: Copilot's command runs in the chat and may start an agent, edit and run commands; its agent may start none" + with,
                    AgentTools.OWN_INSTRUCTIONS.equals(head.get("agent")) && AgentTools.listValue(head.getOrDefault("tools", "")).equals(List.of("agent", "read", "search", "edit", "execute"))
                            && "checker".equals(agentHead.get("name")) && AgentTools.listValue(agentHead.getOrDefault("tools", "")).equals(List.of("read", "search", "edit", "execute")));
            String instructions = AgentTools.frontMatter(agent)[1].strip() + "\n", body = AgentTools.frontMatter(prompt)[1].strip() + "\n";
            String claude = read(repo.resolve(".claude/commands/ticket-check.md")).replace("\r\n", "\n"), codex = read(repo.resolve(".agents/skills/ticket-check/SKILL.md")).replace("\r\n", "\n");
            check("ticket check: Claude Code's command has the whole instructions, what the user typed, and starts no agent in its own place" + with,
                    body.length() > 1 && claude.startsWith("---\ndescription: '") && claude.contains("\nargument-hint: 'KEY | file | the ticket''s words'\n---\n")
                            && claude.endsWith("The user typed after the command: $ARGUMENTS\n\n" + body));
            check("ticket check: Codex's command is a skill with the whole instructions" + with,
                    body.length() > 1 && codex.startsWith("---\nname: ticket-check\ndescription: '") && codex.contains("/ticket-check KEY | file | the ticket''s words") && codex.endsWith("-->\n" + body));
            String md = read(repo.resolve(".claude/agents/checker.md")).replace("\r\n", "\n"), toml = read(repo.resolve(".codex/agents/checker.toml"));
            check("ticket check: Claude Code's agent has the whole instructions and may run and write scripts, but start no agent and no skill" + with,
                    instructions.length() > 1 && md.startsWith("---\nname: checker\n") && md.contains("\neffort: low\ntools: Read, Grep, Glob, Edit, Write, MultiEdit, Bash\n---\n") && md.endsWith("-->\n" + instructions));
            check("ticket check: Codex's agent has the whole instructions and no read-only sandbox, which would stop its scripts" + with,
                    toml.contains("\nname = \"checker\"\n") && toml.replace("\\r\\n", "\\n").endsWith("\ndeveloper_instructions = " + Json.write(instructions) + "\n") && !toml.contains("sandbox_mode"));
        }
        List<String> withEffort = new java.util.ArrayList<>();
        for (Path f : list(repo.resolve(".claude/agents"), ".md")) if (AgentTools.fields(AgentTools.frontMatter(read(f))[0]).containsKey("effort")) withEffort.add(sdlc.util.Fs.name(f));
        for (Path f : list(repo.resolve(".codex/agents"), ".toml")) if (read(f).contains("\nmodel_reasoning_effort = \"low\"\n")) withEffort.add(sdlc.util.Fs.name(f));
        check("ticket check: only the checker has an effort of its own, low, in Claude Code and in Codex " + withEffort, withEffort.equals(List.of("checker.md", "checker.toml")));
        check("ticket check: the shipped sdlc.yml shows the checker's effort", read(kit.resolve(".agent/sdlc.yml")).lines().anyMatch(l -> l.startsWith("  checker: {model: \"\", effort: low}")));
        alone(repo);
    }

    // The steps of /ticket-check in a project that uses nothing else of the workflow: no Jira, no story, no task.
    private static void alone(Path repo) throws IOException {
        write(repo, "src/ship.js", "exports.ship = t => t > 50 ? 0 : 4.9;\n");
        write(repo, "ticket.md", "Orders of 50 EUR or more ship free.\n");
        commit(repo, "base");
        write(repo, ".agent/sdlc.yml", "stack: node\nguard:\n  requireTaskForCodeEdits: false\n");
        Ctx.init(repo);
        String head = Proc.run(repo, "git", "rev-parse", "HEAD").out(), leave = "git switch -c free-shipping", save = "git commit -am \"fix(PAY-7): ship free from 50 EUR\"";
        boolean refused = Gates.guard(null).files.checkEdit(List.of("src/ship.js")).denied(), allowed = Gates.guard(null).shell.check(leave).kind() == Decision.Kind.ALLOW;
        Proc.run(repo, "git", "switch", "-q", "-c", "free-shipping");
        check("ticket check: a change on a protected branch: the guard refuses the correction there, lets git switch -c take the change along, and then the edit and the commit",
                refused && allowed && Proc.run(repo, "git", "rev-parse", "HEAD").out().equals(head) && Gates.guard(null).files.checkEdit(List.of("src/ship.js")).kind() == Decision.Kind.ALLOW
                        && Gates.guard(null).shell.check(save).kind() == Decision.Kind.ALLOW);
        for (boolean needed : List.of(true, false)) {
            write(repo, ".agent/sdlc.yml", "stack: node\n" + (needed ? "" : "guard:\n  requireTaskForCodeEdits: false\n"));
            Ctx.init(repo);
            var files = Gates.guard(null).files;
            check("ticket check: a correction and its test " + (needed ? "need a task where the workflow is in use" : "need no task with guard.requireTaskForCodeEdits: false"),
                    files.checkEdit(List.of("src/ship.js")).denied() == needed && files.checkEdit(List.of("test/ship.test.js")).denied() == needed);
        }
        List<String> stopped = Stream.of("git status --porcelain", "git merge-base HEAD origin/develop", "git rev-parse HEAD~1", "git diff 1a2b3c4 HEAD", "java .agent/Sdlc.java jira get PAY-42",
                "npm test", "git add src/ship.js test/ship.test.js && git commit -m \"fix(PAY-42): ship free from 50 EUR\"")
                .filter(c -> Gates.guard(null).shell.check(c).kind() != Decision.Kind.ALLOW).toList();
        check("ticket check: the guard lets the commands of the check run with no story and no task " + stopped, stopped.isEmpty());
    }

    private interface Step {
        void run() throws IOException;
    }

    private static void quietly(Step step) throws IOException {
        PrintStream out = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        try {
            step.run();
        } finally {
            System.setOut(out);
        }
    }

    // /story runs in the session the user typed it in, as /feature does: a subagent could not start the reviewer.
    private static void author(Path kit, Path repo) throws IOException {
        String claude = read(repo.resolve(".claude/commands/story.md")), codex = read(repo.resolve(".agents/skills/story/SKILL.md"));
        check("prompts: /story runs in the session itself, with the author's file, for Claude Code and Codex",
                claude.contains("You are the author for: $ARGUMENTS\nFollow `.claude/agents/author.md` exactly: read that file yourself now, do not start an author subagent.")
                        && codex.contains("You are the author. Follow the developer_instructions in `.codex/agents/author.toml` exactly") && codex.contains("do not start an author subagent."));
        check("prompts: /story lets the author edit code, /feature does not let the orchestrator",
                !(claude + codex).contains("never edit code") && read(repo.resolve(".claude/commands/feature.md")).contains("; never edit code yourself.")
                        && read(repo.resolve(".agents/skills/feature/SKILL.md")).contains("; never edit code yourself."));
        String starts = "Start the other agents it names (";
        boolean same = true;
        for (String name : List.of("author", "orchestrator")) {
            List<String> agents = AgentTools.listValue(AgentTools.fields(AgentTools.frontMatter(read(kit.resolve(".github/agents/" + name + ".agent.md")))[0]).get("agents"));
            same &= read(repo.resolve(".agents/skills/" + (name.equals("author") ? "story" : "feature") + "/SKILL.md")).contains(starts + String.join(", ", agents) + ") as subagents by name");
        }
        check("prompts: the Codex command names the agents the agent's own file lets it start", same);
        check("prompts: the author is told never to run /story and never to start another author",
                read(repo.resolve(".claude/agents/author.md")).contains("Never run /story and never start another `author` agent."));
        int words = read(kit.resolve(".github/agents/author.agent.md")).strip().split("\\s+").length;
        check("prompts: the author's file has at most 450 words (" + words + ")", words > 1 && words <= 450);
        // Git for Windows checks the kit out with \r\n.
        List<String> defaults = read(kit.resolve(".agent/src/sdlc/core/Defaults.java")).lines().map(String::strip).toList(), shipped = read(kit.resolve(".agent/sdlc.yml")).lines().toList();
        var settings = sdlc.core.Config.parse(String.join("\n", shipped));
        check("prompts: the shipped sdlc.yml names no Jenkins and no SonarQube until a team writes its own in", settings.str("ci.jenkins.url").isEmpty() && settings.str("ci.sonar.url").isEmpty());
        for (Path f : list(kit.resolve(".github/agents"), ".agent.md")) {
            String name = sdlc.util.Fs.name(f).replace(".agent.md", "");
            check("prompts: " + name + " has a model setting in the defaults and in the shipped sdlc.yml",
                    defaults.stream().anyMatch(l -> l.startsWith(name + ": {model: \"\"")) && shipped.stream().anyMatch(l -> l.startsWith("  " + name + ": {model: \"\"")));
        }
    }

    private static void texts(Path kit) throws IOException {
        for (List<String> r : TEXT_RULES) {
            Path f = kit.resolve(r.get(0));
            String text = Files.isRegularFile(f) ? Files.readString(f).replaceAll("\\s+", " ") : "";
            check(r.get(0) + ": " + r.get(1), text.contains(r.get(2)));
        }
    }

    // review record knows a rule by its id. A skill with ids of a new kind must be added there, or a finding that cites only its rule blocks.
    private static void ruleIds(Path kit) throws IOException {
        java.util.Set<String> kinds = new java.util.TreeSet<>();
        try (var files = Files.walk(kit.resolve(".github/skills"))) {
            for (Path f : files.filter(f -> f.toString().endsWith(".md")).toList())
                java.util.regex.Pattern.compile("(?m)^- \\*\\*([A-Z]+)-[0-9]+").matcher(Files.readString(f)).results().forEach(m -> kinds.add(m.group(1)));
        }
        List<String> unknown = kinds.stream().map(kind -> "F1 src/A.java:1 - a - cites " + kind + "-01").filter(finding ->
                sdlc.workflow.Findings.citation(finding) != sdlc.workflow.Findings.Citation.NONE || sdlc.workflow.Findings.keys(finding).isEmpty()).toList();
        check("skills: review record knows the ids of every skill's rules as rules " + unknown, kinds.containsAll(List.of("JV", "JS", "JST", "JT", "RV", "SQ")) && unknown.isEmpty());
    }

    private static void rules(String body) {
        for (Map.Entry<String, String> r : MANDATE_RULES.entrySet()) check("/mandate: " + r.getKey(), body.contains(r.getValue()));
        // the blind first line works only when the person writes it alone
        String lower = body.toLowerCase(java.util.Locale.ROOT);
        check("/mandate: the prompt suggests nothing of the approver's sentence", !body.isBlank() && !lower.contains("fails if") && !lower.contains("failsif\""));
    }

    // The example in the prompt, written with its test files, is a draft mandate draft accepts as it is.
    private static void example(String body, Path repo) throws IOException {
        body = body.replace("\r\n", "\n"); // a Windows checkout may give the prompt CRLF line ends
        int start = body.indexOf("```json\n");
        int end = start < 0 ? -1 : body.indexOf("```", start + 8);
        String json = end < 0 ? "" : body.substring(start + 8, end).lines().map(String::strip).reduce("", (a, b) -> a + b + "\n");
        Map<String, Object> shape;
        try {
            shape = Json.obj(Json.parseStrict(json));
        } catch (RuntimeException e) {
            shape = Map.of();
        }
        check("/mandate: the example holds only the fields the agent writes", !shape.isEmpty() && Set.of("intent", "scope", "oracle", "mustStayTrue").containsAll(shape.keySet())
                && shape.keySet().containsAll(Set.of("intent", "scope", "oracle", "mustStayTrue")));
        Proc.run(repo, "git", "init", "-q", "-b", "develop");
        write(repo, "docs/mandates/example.json", json);
        for (String test : tests(shape)) write(repo, test, "class Example {}\n");
        Ctx.init(repo);
        PrintStream out = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        int code;
        try {
            code = shape.isEmpty() ? -1 : MandateCli.run(new String[] {"mandate", "draft", "example"}, Map.of());
        } finally {
            System.setOut(out);
        }
        Mandate m = null;
        try {
            m = Mandate.load(repo, "example");
        } catch (RuntimeException e) {
            // reported by the check below
        }
        check("/mandate: mandate draft accepts the prompt's example as it is, and does not approve it", code == 0
                && sink.toString(StandardCharsets.UTF_8).contains("This is a draft. It is not approved.") && m != null && m.failsIf() == null
                && m.locked().size() == m.mustStayTrue().size() && SelfApproval.of(repo, "example") == null);
    }

    private static List<String> tests(Map<String, Object> shape) {
        List<String> out = new java.util.ArrayList<>();
        if (shape.get("oracle") instanceof Map<?, ?> o && o.get("scenarios") instanceof List<?> s)
            for (Object x : s) if (x instanceof String t) out.add(t.contains("#") ? t.substring(0, t.indexOf('#')) : t);
        if (shape.get("mustStayTrue") instanceof List<?> l)
            for (Object x : l) if (x instanceof Map<?, ?> t && t.get("test") instanceof String p) out.add(p);
        return out.stream().filter(t -> !t.isBlank() && !t.contains("*") && !t.contains("..") && !t.startsWith("/")).toList();
    }

    private static List<Path> list(Path dir, String suffix) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> sdlc.util.Fs.name(p).endsWith(suffix)).sorted().toList();
        }
    }

    private static void copy(Path from, Path to) throws IOException {
        sdlc.util.Fs.makeParent(to);
        Files.copy(from, to);
    }

    private static String read(Path f) throws IOException {
        return Files.isRegularFile(f) ? Files.readString(f) : "";
    }
}
