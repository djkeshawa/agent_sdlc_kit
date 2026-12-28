package sdlc.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import sdlc.core.Config;
import sdlc.util.ShellWords;

record GitRules(Guard g) {
    Decision check(List<String> args) {
        return check(args, 0);
    }

    private Decision check(List<String> args, int depth) {
        int i = 0;
        while (i < args.size() && args.get(i).startsWith("-")) {
            String a = args.get(i);
            if (a.equals("-c") || a.startsWith("--config-env")) {
                Decision d = configKey(a.contains("=") ? a.substring(a.indexOf('=') + 1) : i + 1 < args.size() ? args.get(i + 1) : "");
                if (d != null) return d;
            }
            if (noVerify(a)) return Decision.deny("skips the git hooks.");
            if (a.startsWith("--git-dir") || a.startsWith("--work-tree")) return Decision.deny("points git at another repository or working tree; the guard checks this one.");
            if (a.startsWith("--exec-path=")) return Decision.deny("makes git run its commands from another folder.");
            i += GitWords.VALUED.contains(a) ? 2 : 1;
        }
        if (i >= args.size()) return Decision.allow();
        String sub = args.get(i);
        List<String> rest = args.subList(i + 1, args.size());
        GitWords words = GitWords.read(g.root, args);
        if (rest.stream().anyMatch(GitRules::noVerify)) return Decision.deny("skips the git hooks. Fix what the hook reports instead.");
        if (sub.startsWith("credential")) return Decision.deny("reads or changes the passwords and tokens git has stored.");
        Decision remote = remoteProgram(sub, rest);
        if (remote != null) return remote;
        if (words.folder() == null && words.changesFiles()) {
            return Decision.ask("`git -C` names its folder through a variable the guard cannot resolve, so it cannot tell which files `git " + sub + "` changes. "
                    + "To go on without a question, write the folder out in the command.");
        }
        if (Set.of("rm", "checkout", "restore").contains(sub) && words.has("--pathspec-from-file", 13) || sub.equals("checkout-index") && words.has("--stdin", 4)) {
            return Decision.ask("names the files to change in another file or in its input, which the guard does not read. Name them on the command line.");
        }
        // git -C and --git-dir name another repository than the one the line switched
        String switched = args.subList(0, i).stream().allMatch(a -> a.equals("-c") || !a.startsWith("-")) ? g.line.in(g.folders.base(), g.cfg::isProtectedBranch) : null;
        String branch = switched == null ? g.branch() : switched;
        boolean onProtected = g.cfg.isProtectedBranch(branch);
        String hint = switched == null ? g.line.hint() : "";
        String first = rest.stream().filter(a -> !a.startsWith("-")).findFirst().orElse("");
        return switch (sub) {
            case "push" -> push(rest, branch);
            case "fetch", "pull" -> remoteCopy(rest);
            case "symbolic-ref" -> symbolicRef(rest);
            case "commit" -> rest.stream().anyMatch(a -> ShellCommand.shortFlag(a, "n")) ? Decision.deny("`-n` skips the git hooks.")
                    : onProtected ? Decision.deny("commits go on a feature branch, never on `" + branch + "`" + Config.PROTECTED_BY + "." + hint) : Decision.allow();
            case "merge", "rebase", "cherry-pick", "revert", "am" -> onProtected ? Decision.deny("changes protected branch `" + branch + "`" + Config.PROTECTED_BY + ". Work on a feature branch." + hint)
                    : sub.equals("rebase") ? carried(words.values('x', "sXCS", "--exec", 4), "`git rebase --exec` runs a command at every commit, which the guard cannot check.")
                            : Decision.allow();
            case "remote" -> switch (first) {
                case "set-url" -> Decision.deny("changes where git pushes to and fetches from.");
                // git remote set-head origin mine points origin/HEAD at a branch of the command's choosing; -a asks the remote
                case "set-head" -> rest.stream().anyMatch(a -> a.equals("-a") || a.equals("--auto") || a.equals("-d") || a.equals("--delete")) ? Decision.allow()
                        : Decision.deny("points the local copy of the remote's default branch at a branch of the command's choosing. Use git remote set-head origin --auto.");
                case "add", "rename", "remove", "rm" -> Decision.ask("adds, renames or removes a git remote. Approve only if you know the address.");
                default -> Decision.allow();
            };
            case "bisect" -> first.equals("run") ? Decision.ask("`git bisect run` runs a command at every step, which the guard cannot check.") : Decision.allow();
            case "submodule" -> first.equals("foreach") ? Decision.ask("`git submodule foreach` runs a command in every submodule, which the guard cannot check.")
                    : first.equals("add") ? Decision.ask("adds another repository's code as a submodule.") : Decision.allow();
            case "lfs" -> Set.of("install", "uninstall", "update").contains(first) ? Decision.ask("`git lfs " + first + "` rewrites git hooks.")
                    : first.equals("migrate") && !rest.contains("info") ? Decision.deny("rewrites git history or refs.") : Decision.allow();
            case "difftool", "mergetool" -> carried(words.values('x', "t", "--extcmd", 3), "runs a program of the command's choosing on the files.");
            case "grep" -> carried(pagers(rest), "`git grep -O` runs a program of the command's choosing on the files it finds.");
            case "maintenance" -> Set.of("register", "unregister", "start", "stop").contains(first)
                    ? Decision.deny("`git maintenance " + first + "` changes git settings outside this repository.") : Decision.allow();
            case "daemon", "instaweb" -> Decision.deny("serves the repository on the network.");
            case "send-email" -> Decision.ask("sends commits by e-mail.");
            case "tag" -> listsTags(rest) ? Decision.allow() : Decision.deny("tags are made by the release process. To list them: git tag --list, --contains COMMIT or --points-at COMMIT.");
            case "config" -> config(rest);
            case "reset" -> rest.contains("--hard") || words.has("--hard", 3) ? Decision.ask("`git reset --hard` throws away uncommitted work.")
                    : words.has("--merge", 4) ? Decision.ask("`git reset --merge` throws away staged work.") : Decision.allow();
            case "read-tree" -> words.has("--reset", 5) && words.has('u', "") ? Decision.ask("`git read-tree --reset -u` throws away uncommitted work.") : Decision.allow();
            case "switch" -> words.has('f', "cC") || words.has("--force", 3) && !words.has("--force-create", 8) || words.has("--discard-changes", 4)
                    ? Decision.ask("discards uncommitted changes.") : Decision.allow();
            case "clean" -> words.dryRun() ? Decision.allow() : rest.stream().anyMatch(a -> ShellCommand.shortFlag(a, "xX")) ? Decision.deny("`git clean -x` deletes ignored files such as local settings and state.")
                    : rest.stream().anyMatch(a -> ShellCommand.shortFlag(a, "fi") || abbrev(a, "--force", 3) || abbrev(a, "--interactive", 3))
                            || words.settings().stream().anyMatch(s -> s.toLowerCase(Locale.ROOT).startsWith("clean.requireforce"))
                            ? Decision.ask("`git clean -f` deletes untracked files. `git clean -n` only lists them.") : Decision.allow();
            case "branch" -> rest.stream().anyMatch(a -> ShellCommand.shortFlag(a, "dDmMfF") || abbrev(a, "--delete", 3) || abbrev(a, "--force", 6) || abbrev(a, "--move", 4))
                    ? Decision.ask("deletes, renames or resets a branch.") : Decision.allow();
            case "update-ref", "filter-branch", "filter-repo", "replace" -> Decision.deny("rewrites git history or refs.");
            case "send-pack", "receive-pack" -> Decision.deny("`git " + sub + "` is the plumbing of git push and writes refs of the command's choosing. Use git push.");
            case "checkout-index" -> rest.stream().anyMatch(x -> x.startsWith("--p") || x.equals("--temp") || abbrev(x, "--temp", 3))
                    ? Decision.deny("`git checkout-index --prefix` writes files of the index to a folder of the command's choosing, which the guard cannot check.")
                    : (words.has('f', "") || words.has("--force", 3)) && (words.has('a', "") || words.has("--all", 3)) ? Decision.ask("discards uncommitted changes.") : Decision.allow();
            case "stash" -> !rest.isEmpty() && (rest.get(0).equals("drop") || rest.get(0).equals("clear")) ? Decision.ask("drops stashed work.") : Decision.allow();
            case "checkout", "restore" -> rest.contains(".") || !words.unstages() && words.whole(g.folders.base()) || sub.equals("checkout") && forced(words) ? Decision.ask("discards uncommitted changes.") : Decision.allow();
            case "update-index" -> hides(rest);
            case "clone", "init", "init-db" -> newRepository(sub, rest);
            case "worktree" -> first.equals("remove") || first.equals("prune") ? Decision.ask("removes a worktree.")
                    : first.equals("add") ? Decision.ask("adds a second working tree. The guard's branch and scope checks look at this one only.") : Decision.allow();
            default -> alias(sub, rest, depth);
        };
    }

    // The bits git status trusts instead of reading the file: a change made after it is not shown, in this repository or, by
    // git -C or cd, in a submodule, whose changes git status of this repository then does not report either.
    private static Decision hides(List<String> rest) {
        for (String a : rest) {
            if (a.equals("--")) break;
            String flag = abbrev(a, "--assume-unchanged", 4) ? "--assume-unchanged" : abbrev(a, "--skip-worktree", 4) ? "--skip-worktree"
                    : abbrev(a, "--fsmonitor-valid", 12) ? "--fsmonitor-valid" : null;
            if (flag != null) return Decision.deny("`git update-index " + flag + "` makes git status skip the file, so its changes are not shown "
                    + "to the guard, the Stop hook or the review. Leave the file as git sees it.");
        }
        return Decision.allow();
    }

    // A new repository takes settings from these: a template folder's config and hooks, the -c of git clone, and a git folder
    // elsewhere, which the guard does not protect. git init --template= (empty) copies nothing.
    private static Decision newRepository(String sub, List<String> rest) {
        for (int i = 0; i < rest.size(); i++) {
            String a = rest.get(i), next = i + 1 < rest.size() ? rest.get(i + 1) : "";
            if (a.equals("--")) break;
            if (abbrev(a, "--template", 3) && a.indexOf('=') != a.length() - 1) return Decision.deny("`git " + sub + " --template` copies a folder of the command's choosing into the new git folder, "
                    + "its settings and hooks included, which the guard cannot check.");
            if (abbrev(a, "--separate-git-dir", 4)) return Decision.deny("`git " + sub + " --separate-git-dir` puts the new git folder in a place of the command's choosing, "
                    + "where the guard does not protect its settings.");
            if (!sub.equals("clone") || !a.startsWith("-")) continue;
            String spec = null;
            if (a.startsWith("--")) {
                if (abbrev(a, "--config", 4)) spec = a.contains("=") ? a.substring(a.indexOf('=') + 1) : next;
            } else {
                for (int k = 1; k < a.length() && "obju".indexOf(a.charAt(k)) < 0; k++) {
                    if (a.charAt(k) != 'c') continue;
                    spec = k + 1 < a.length() ? a.substring(k + 1) : next;
                    break;
                }
            }
            Decision d = spec == null ? null : configKey(spec);
            if (d != null) return d;
        }
        return Decision.allow();
    }

    // git checkout -f throws away every change; with paths after `--` it discards those only, as git checkout -- <path> does
    private static boolean forced(GitWords words) {
        boolean paths = words.args().contains("--") && !words.paths().isEmpty();
        return !paths && (words.has('f', "bB") || words.has("--force", 3));
    }

    // git grep -O alone opens the files in the pager; -Ovim and --open-files-in-pager=vim name another program
    private static List<String> pagers(List<String> rest) {
        List<String> out = new ArrayList<>();
        for (String a : rest) {
            if (a.equals("--")) break;
            java.util.regex.Matcher m = GREP_PAGER.matcher(a);
            if (m.matches()) out.add(m.group(1));
            else if (abbrev(a, "--open-files-in-pager", 4) && a.contains("=")) out.add(a.substring(a.indexOf('=') + 1));
        }
        out.removeIf(GitRules::harmlessProgram);
        return out;
    }

    private static final java.util.regex.Pattern GREP_PAGER = java.util.regex.Pattern.compile("^-[^-efABCmO]*O(.+)$", java.util.regex.Pattern.DOTALL);

    // A command that git is told to run is refused where the guard refuses it on its own, and asked about otherwise.
    private Decision carried(List<String> commands, String question) {
        Decision result = commands.isEmpty() ? Decision.allow() : Decision.ask(question);
        java.nio.file.Path cd = g.folders.cd();
        for (String command : commands) {
            Decision d = g.shell.check(command);
            if (d.denied()) result = d;
            g.folders.returnTo(cd);
        }
        return result;
    }

    // git fetch origin +mine:refs/remotes/origin/develop, git fetch . x:refs/remotes/origin/develop: the local copy of a remote
    // branch is what the checks measure a change against. A fetch may bring it up to date from that branch of that remote
    // (git fetch origin develop:refs/remotes/origin/develop), and from nothing else.
    private static Decision remoteCopy(List<String> rest) {
        if (rest.stream().anyMatch(a -> abbrev(a, "--stdin", 5))) {
            return Decision.deny("`--stdin` reads the refspecs from the command's input, where the guard cannot check which refs they write. Give them on the command line.");
        }
        List<String> plain = rest.stream().filter(a -> !a.startsWith("-")).toList();
        List<String> specs = new ArrayList<>(plain);
        for (int i = 0; i < rest.size(); i++) {
            String a = rest.get(i);
            if (!abbrev(a, "--refmap", 5)) continue;
            specs.add(a.contains("=") ? a.substring(a.indexOf('=') + 1) : i + 1 < rest.size() ? rest.get(i + 1) : "");
        }
        for (String spec : specs) {
            int colon = spec.lastIndexOf(':');
            if (colon < 0) continue;
            String to = spec.substring(colon + 1).replaceFirst("^/+", "");
            String lower = to.toLowerCase(Locale.ROOT); // on macOS and Windows refs/Remotes/... is the file of refs/remotes/...
            if (lower.startsWith("refs/replace/")) return REPLACE;
            if (!lower.startsWith("refs/remotes/") && !lower.startsWith("remotes/")) continue;
            String[] parts = to.substring(lower.indexOf("remotes/") + 8).split("/", 2);
            String from = spec.substring(0, colon).replaceFirst("^\\+", "").replaceFirst("^refs/heads/", "");
            if (parts.length == 2 && from.equals(parts[1]) && plain.contains(parts[0])) continue;
            return Decision.deny("sets the local copy of a remote branch (`" + ShellRules.brief(to) + "`) from something other than that branch. Fetch the branch itself (git fetch origin), and any other ref into a branch of your own (git fetch origin refs/pull/1/head:pr-1).");
        }
        return Decision.allow();
    }

    // A ref below refs/replace/ makes git read another commit wherever the one it names stands, the base of a change too.
    private static final Decision REPLACE = Decision.deny("writes a replace ref (refs/replace/), which makes git read another commit in the place of one it names. Fetch and push branches only.");

    // git symbolic-ref HEAD prints a ref; with a second word, or -d, it rewrites one
    private static Decision symbolicRef(List<String> rest) {
        int words = 0;
        for (int i = 0; i < rest.size(); i++) {
            String a = rest.get(i);
            if (REDIRECT.matcher(a).matches()) { // git symbolic-ref --short HEAD 2>/dev/null: the file is the shell's, no ref
                i++;
                continue;
            }
            if (a.equals("-d") || a.equals("--delete")) return Decision.deny("rewrites git history or refs.");
            if (a.equals("-m")) i++;
            else if (!a.startsWith("-")) words++;
        }
        return words > 1 ? Decision.deny("rewrites git history or refs.") : Decision.allow();
    }

    private static final java.util.regex.Pattern TAG_LIST = java.util.regex.Pattern.compile("--list|-i*l?i*n[0-9]*|-i*li*|--(contains|no-contains|merged|no-merged|points-at)(=.*)?", java.util.regex.Pattern.DOTALL),
            TAG_LOOK = java.util.regex.Pattern.compile("-i+|--ignore-case|--omit-empty|--(sort|format)(=.*)?|--(column|color)(=.*)?|--no-(column|color)", java.util.regex.Pattern.DOTALL),
            FILE_NEXT = java.util.regex.Pattern.compile("[\\w{}]*&?[<>].*", java.util.regex.Pattern.DOTALL);
    private static final Set<String> TAG_VALUED = Set.of("--contains", "--no-contains", "--merged", "--no-merged", "--points-at", "--sort", "--format");

    // Only a listing: every option is one of a listing, and one of them makes git list (the words are patterns then) or there is no word, which
    // would be a tag to make. An option git takes as another's value (-m -l v1, --sort -l v1) lists nothing; --no-points-at takes a listing back.
    private static boolean listsTags(List<String> rest) {
        List<String> words = new ArrayList<>();
        for (int i = 0; i < rest.size(); i++) {
            if (rest.get(i).equals("2>") && i + 1 < rest.size() && rest.get(i + 1).equals("/dev/null")) i++;
            else if (!rest.get(i).equals("2>&1")) words.add(rest.get(i));
        }
        boolean lists = false, sure = false, named = false;
        for (int i = 0; i < words.size(); i++) {
            String a = words.get(i);
            if (!lists && FILE_NEXT.matcher(a).matches()) return false; // the word behind it is a file, or an option's value: not known
            if (!sure && GitWords.unknown(a)) return false;
            if (a.equals("--")) {
                named |= i + 1 < words.size();
                break;
            }
            if (!a.startsWith("-") || a.equals("-")) {
                named = true;
                continue;
            }
            boolean list = TAG_LIST.matcher(a).matches();
            if (!list && !TAG_LOOK.matcher(a).matches()) return false;
            lists |= list;
            sure |= list && !a.startsWith("--points-at");
            if (TAG_VALUED.contains(a) && ++i < words.size() && !sure && (GitWords.unknown(words.get(i)) || FILE_NEXT.matcher(words.get(i)).matches())) return false;
        }
        return lists || !named;
    }

    private static final java.util.regex.Pattern REDIRECT = java.util.regex.Pattern.compile("^[0-9]*(>>?|&>>?|<<?<?)$");

    // Git accepts unambiguous prefixes of long options, with or without an attached value.
    static boolean abbrev(String arg, String full, int min) {
        int equals = arg.indexOf('=');
        int length = equals < 0 ? arg.length() : equals;
        return length >= min && full.regionMatches(0, arg, 0, length);
    }

    private static boolean noVerify(String a) {
        return abbrev(a, "--no-verify", 6);
    }

    // The program git starts at the other end of a transfer: with a local path or an ssh remote it runs on this machine, a command
    // of the agent's choosing that the guard never sees. Any start of the option's name git takes is read as the option.
    private static final Set<String> TRANSFERS = Set.of("fetch", "pull", "clone", "ls-remote", "archive", "fetch-pack", "send-pack", "push");

    private static Decision remoteProgram(String sub, List<String> rest) {
        if (!TRANSFERS.contains(sub)) return null;
        // Every word is read, past `--` too: git takes `--` as the value of an option before it (`fetch -o --`) and goes on
        // reading options. Only a ref or path literally named like one of these options would be a false alarm.
        for (String a : rest) {
            for (String option : List.of("--upload-pack", "--receive-pack", "--exec")) {
                if (abbrev(a, option, 3)) return Decision.deny("`git " + sub + " " + option + "` runs a program of the command's choosing at the other end, "
                        + "on this machine for a local path or an ssh remote. Run the transfer plainly.");
            }
            if (sub.equals("clone") && a.length() > 1 && a.startsWith("-") && !a.startsWith("--")) {
                for (char c : a.substring(1).toCharArray()) {
                    if (c == 'u') return Decision.deny("`git clone -u` runs a program of the command's choosing at the other end, on this machine for a local path "
                            + "or an ssh remote. Run the transfer plainly.");
                    if ("obcj".indexOf(c) >= 0) break;
                }
            }
        }
        return null;
    }

    private static Decision configKey(String spec) {
        int equals = spec.indexOf('=');
        String key = (equals < 0 ? spec : spec.substring(0, equals)).toLowerCase(Locale.ROOT);
        if (key.startsWith("core.hookspath")) return Decision.deny("changes where git hooks run from.");
        if (runsProgram(key) && !harmlessProgram(equals < 0 ? "true" : spec.substring(equals + 1))) {
            return Decision.deny("`" + sdlc.util.SafeOut.oneLine(key) + "` makes git run a program the guard cannot check.");
        }
        if (key.matches("credential\\.(.+\\.)?helper") && equals >= 0 && !HELPER.matcher(spec.substring(equals + 1).strip()).matches()) {
            return Decision.deny("`" + sdlc.util.SafeOut.oneLine(key) + "` makes git run a program the guard cannot check.");
        }
        // git -c remote.x.fetch=+HEAD:refs/remotes/origin/develop fetch x: the same keys git config refuses to change
        if (key.startsWith("remote.") || key.startsWith("url.")) {
            return Decision.deny("`" + sdlc.util.SafeOut.oneLine(key) + "` changes a remote or its refs for this command. Run the command with the repository's own remotes.");
        }
        if (key.startsWith("alias.") || key.startsWith("include.") || key.startsWith("includeif.")) {
            return Decision.deny("defines a git alias or config include the guard cannot check. Run the git command directly.");
        }
        return null;
    }

    // the helpers that come with git and the GitHub client, without an option that names a file; an empty value turns the helpers off
    private static final java.util.regex.Pattern HELPER = java.util.regex.Pattern.compile("|!gh auth git-credential|cache --timeout[= ][0-9]+|[A-Za-z][A-Za-z0-9-]*");

    private Decision alias(String sub, List<String> rest, int depth) {
        if (depth > 3) return Decision.deny("git aliases nest too deeply to check.");
        String expansion = g.repo.alias(sub);
        if (expansion.isEmpty()) return Decision.allow();
        if (expansion.startsWith("!")) return Decision.deny("`git " + sdlc.util.SafeOut.oneLine(sub) + "` is a shell alias (" + sdlc.util.SafeOut.oneLine(expansion) + ") the guard cannot check. Run the commands directly.");
        List<List<String>> parsed = ShellWords.commands(expansion);
        List<String> expanded = new ArrayList<>(parsed.isEmpty() ? List.of() : parsed.get(0));
        expanded.addAll(rest);
        return check(expanded, depth + 1);
    }

    private static final java.util.regex.Pattern PROGRAM_KEY = java.util.regex.Pattern.compile("^(core\\.(fsmonitor|pager|editor|sshcommand|askpass|gitproxy|worktree)|sequence\\.editor"
            + "|diff\\.external|diff\\..+\\.(textconv|command)|difftool\\..+|mergetool\\..+|merge\\..+\\.driver|filter\\..+|gpg\\.program|gpg\\..+\\.program|pager\\..+"
            + "|uploadpack\\.packobjectshook|sendemail\\..+|browser\\..+\\.cmd|man\\..+\\.cmd|trailer\\..+\\.(command|cmd)|interactive\\.difffilter|init\\.templatedir"
            + "|tar\\..+\\.command|gpg\\..+\\.defaultkeycommand|guitool\\..+\\.cmd|(man|browser)\\..+\\.path|imap\\.tunnel|core\\.alternaterefscommand"
            + "|submodule\\..+\\.update|protocol\\.ext\\.allow|protocol\\.allow|remote\\..+\\.(uploadpack|receivepack))$");

    static boolean runsProgram(String key) {
        return PROGRAM_KEY.matcher(key.toLowerCase(Locale.ROOT)).matches();
    }

    static boolean harmlessProgram(String value) {
        return value.strip().matches("(?i)|cat|more|less( -[A-Za-z]+)*|true|false|:");
    }

    // git config takes options shortened, negated, grouped and with operands that look like options: only known options are allowed.
    // Options end at "--" or the first word that is not one: in git config core.hooksPath -l, "-l" is the value.
    private static final Set<String> CONFIG_SCOPE = Set.of("--local", "--global", "--system", "--worktree");
    private static final Set<String> CONFIG_READ = Set.of("--get", "--get-all", "--get-regexp", "--list", "-l");
    private static final Set<String> CONFIG_WRITE = Set.of("--add", "--unset", "--unset-all", "--replace-all");
    private static final Set<String> CONFIG_SHOW = Set.of("--show-origin", "--show-scope", "--name-only", "-z", "--null", "--bool", "--int", "--bool-or-int", "--path",
            "--expiry-date", "--includes", "--no-includes", "--fixed-value", "--all", "--regexp", "--show-names");
    private static final Set<String> CONFIG_OPERAND = Set.of("--file", "-f", "--default", "--type", "--value", "--url");
    private static final Set<String> CONFIG_SUBCOMMAND = Set.of("get", "list", "set", "unset", "edit", "remove-section", "rename-section");
    private static final Decision CONFIG_UNKNOWN = Decision.deny("uses a form of `git config` the guard does not know, so it cannot tell a read from a change. "
            + "Write the options out in full, each once, before the key: `git config --get <key>`, `git config --get-all <key>`, `git config --list`, "
            + "`git config --file <file> --list`, `git config <key> <value>`.");

    private static Decision config(List<String> rest) {
        boolean file = false, outside = false, unset = false;
        int reads = 0, writes = 0;
        String subcommand = null;
        int i = 0;
        for (; i < rest.size(); i++) {
            String a = rest.get(i);
            if (a.equals("--")) {
                i++;
                break;
            }
            if (!a.startsWith("-") || a.equals("-")) {
                if (subcommand == null && CONFIG_SUBCOMMAND.contains(a)) {
                    subcommand = a;
                    continue;
                }
                break;
            }
            if (CONFIG_SCOPE.contains(a)) outside |= a.equals("--global") || a.equals("--system");
            else if (CONFIG_READ.contains(a) || a.equals("-lz") || a.equals("-zl")) reads++;
            else if (CONFIG_WRITE.contains(a)) {
                writes++;
                unset |= a.startsWith("--unset");
            } else if (CONFIG_SHOW.contains(a) || a.startsWith("--type=") || a.startsWith("--default=") || a.startsWith("--value=") || a.startsWith("--url=")) continue;
            else if (a.startsWith("--file=")) file = true;
            else if (CONFIG_OPERAND.contains(a)) {
                if (i + 1 >= rest.size()) return CONFIG_UNKNOWN;
                file |= a.equals("--file") || a.equals("-f");
                i++;
            } else return CONFIG_UNKNOWN;
        }
        List<String> keys = rest.subList(Math.min(i, rest.size()), rest.size());
        if (subcommand == null) subcommand = "";
        if (subcommand.equals("edit") || subcommand.equals("remove-section") || subcommand.equals("rename-section")) {
            return Decision.deny("opens git settings in an editor, or removes or renames a whole section of them, protected keys included. Set single keys instead.");
        }
        if (subcommand.equals("get") || subcommand.equals("list")) reads++;
        if (subcommand.equals("set") || subcommand.equals("unset")) writes++;
        unset |= subcommand.equals("unset");
        if (reads > 1 || reads > 0 && writes > 0) return CONFIG_UNKNOWN;
        if (reads == 1 || writes == 0 && subcommand.isEmpty() && keys.size() == 1) return Decision.allow();
        if (outside) return Decision.deny("changes git settings outside this repository.");
        if (file) return Decision.deny("writes git settings into a file of the command's choosing, which the guard does not check. Set the key in the repository's own settings.");
        for (int k = 0; k < keys.size(); k++) {
            String a = keys.get(k);
            String name = a.toLowerCase(Locale.ROOT);
            if (runsProgram(name) && !unset && k + 1 < keys.size() && !harmlessProgram(keys.get(k + 1))) {
                return Decision.deny("`" + sdlc.util.SafeOut.oneLine(a) + "` makes git run a program the guard cannot check.");
            }
            if (name.equals("clean.requireforce") && !unset) return Decision.ask("lets `git clean` delete untracked files without -f.");
            if (name.startsWith("core.hookspath") || name.startsWith("user.") || name.startsWith("credential") || name.startsWith("url.") || name.startsWith("remote.")
                    || name.startsWith("alias.") || name.startsWith("include.") || name.startsWith("includeif.")) {
                return Decision.deny("changes git hooks, identity, credentials, remotes, aliases or config includes.");
            }
        }
        return Decision.allow();
    }

    private Decision push(List<String> rest, String branch) {
        List<String> positional = new ArrayList<>();
        for (String a : rest) {
            if (a.startsWith("--")) {
                if (abbrev(a, "--force", 5) || abbrev(a, "--force-with-lease", 9) || abbrev(a, "--force-if-includes", 9) || abbrev(a, "--mirror", 3)) {
                    return Decision.deny("force pushes rewrite shared history.");
                }
                if (abbrev(a, "--tags", 4) || abbrev(a, "--follow-tags", 5)) return Decision.deny("pushes tags.");
                if (abbrev(a, "--delete", 4) || abbrev(a, "--prune", 5) || abbrev(a, "--all", 4) || abbrev(a, "--branches", 3)) return Decision.deny("deletes or pushes every remote branch.");
                if (abbrev(a, "--repo", 4)) return Decision.deny("pushes to an address instead of the repository's remote. Push to `origin`.");
                if (abbrev(a, "--receive-pack", 5) || abbrev(a, "--exec", 4)) return Decision.deny("makes the push run a program of the command's choosing.");
            } else if (a.startsWith("-") && a.length() > 1) {
                if (a.contains("f")) return Decision.deny("force pushes rewrite shared history.");
                if (a.contains("d")) return Decision.deny("deletes a remote branch.");
            } else {
                positional.add(a);
            }
        }
        Decision where = Decision.allow();
        if (!positional.isEmpty()) {
            String remote = positional.get(0);
            if (remote.matches(".*(://|[@:\\\\]).*|^[/.~].*")) return Decision.deny("pushes to an address (`" + ShellRules.brief(remote) + "`) instead of the repository's remote. Push to `origin`.");
            if (!remote.equals("origin")) where = Decision.ask("pushes to the remote `" + sdlc.util.SafeOut.oneLine(remote) + "`, not `origin`. Approve only if that is where this work belongs.");
        }
        List<String> refspecs = positional.size() > 1 ? positional.subList(1, positional.size()) : List.of();
        if (refspecs.isEmpty() && g.cfg.isProtectedBranch(branch)) return Decision.deny("pushes to protected branch `" + sdlc.util.SafeOut.oneLine(branch) + "`" + Config.PROTECTED_BY + ". Open a pull request instead.");
        for (String spec : refspecs) {
            if (spec.startsWith("+")) return Decision.deny("force pushes rewrite shared history.");
            if (spec.startsWith(":")) return Decision.deny("deletes a remote branch.");
            String target = spec.contains(":") ? spec.substring(spec.indexOf(':') + 1) : spec;
            if (target.startsWith("refs/tags/")) return Decision.deny("pushes a tag.");
            // from a clone back into this repository: git push origin HEAD:refs/remotes/origin/develop, or HEAD:origin/develop,
            // which git matches to that ref on the receiving side. Those copies are what the checks measure a change against.
            String bare = target.replaceFirst("^/+", "").toLowerCase(Locale.ROOT);
            if (bare.startsWith("refs/replace/")) return REPLACE;
            if (bare.startsWith("refs/remotes/") || bare.startsWith("remotes/") || bare.startsWith("origin/")) {
                return Decision.deny("pushes into the local copy of a remote branch (`" + ShellRules.brief(target) + "`). Push to a branch of your own.");
            }
            target = target.replaceFirst("^refs/heads/", "");
            if (target.equals("HEAD")) target = branch;
            if (g.cfg.isProtectedBranch(target)) return Decision.deny("pushes to protected branch `" + sdlc.util.SafeOut.oneLine(target) + "`" + Config.PROTECTED_BY + ". Open a pull request instead.");
        }
        return g.gate.push().strictest(where);
    }
}
