# Set up the team workflow

Extract the whole ZIP **outside your project**. You need a full JDK 17+ and Git 2.30+.
Use a trusted checkout. The team workflow also uses GitHub CLI and a supported coding agent.
Check [prerequisites](docs/01-prerequisites.md) if any are missing.

## Start from your project's root

Choose one command and replace the path with the folder you extracted.

| Terminal | Command |
| --- | --- |
| Linux or macOS | `"/path/to/sdlc-team/sdlc" init` |
| PowerShell | `& "C:\Tools\sdlc-team\sdlc.cmd" init` |
| Any platform, using the JAR directly | `java -jar "/path/to/sdlc-team/sdlc-init.jar"` |

**Just exploring?** Append `--plan` to preview the proposed changes without applying them.
You can also choose a local check without installing the workflow. Running tests executes project code.

## Choose the team workflow

- **Joining a configured team** — The installer recognizes the team configuration. Review the local changes and type APPLY. You can skip the owner questionnaire.
- **First installation** — Start on a clean, dedicated branch from the team's base. Have your GitHub reviewer, Jira project keys, status names, Confluence space keys, parent page IDs and approver IDs ready. See [setup steps 3 and 5](docs/02-setup.md). Select the agents your team uses. Leave optional Jenkins and SonarQube URLs blank if you use GitHub checks alone.
- **Continuing after interruption** — Run the same command on the same branch. Review the saved plan and any conflicts. Your answers are saved locally only when application starts.

**Never enter tokens in the questionnaire.** Project answers go into Git. Read the plan, type
`files` for individual paths or `APPLY` to install. Enter cancels at the final prompt.
If settings or hooks conflict, keep the originals and follow [manual setup](docs/02-setup.md).

## Finish on your machine

1. Confirm `git check-ignore .agent/local.env` prints the path. Configure credentials privately following [step 4](docs/02-setup.md#step-4-tokens-in-agentlocalenv).
2. Review the configured service URLs. Run `java .agent/Sdlc.java doctor` to check access. A missing profile is expected during first installation. Resolve other failures using [troubleshooting](docs/07-troubleshooting.md).
3. Test each agent's hooks using [step 8](docs/02-setup.md#step-8-the-hook-test). Local checks alone cannot confirm the editor loaded the hooks.
4. **Owners only** — Review the file changes. Merge the kit through your normal review, then create a separate branch from the updated base, run `/analyse` and merge the profile. Run doctor again before the [first story](docs/04-daily-workflow.md).

The installer never stages, commits, pushes or opens a pull request in your project.
