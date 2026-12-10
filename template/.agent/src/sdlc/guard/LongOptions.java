package sdlc.guard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

// GNU programs take a long option cut short to any part of its name no other option of theirs starts with (tar --ext is
// tar --extract, make --fil=x is make --file=x), and so do zip and the Python tools built on argparse (mypy --linecount-r DIR is
// --linecount-report). The words of such a program are read with each option named in full, so that every rule reads the option
// the program runs. A part that two names start with stays as written: the program refuses it. The names are those the programs
// list in their help (GNU tar 1.35, make 4.3, coreutils 9.4, zip 3.0, mypy, flake8).
final class LongOptions {
    private LongOptions() {
    }

    private static final Map<String, List<String>> NAMES = Map.ofEntries(
            Map.entry("tar", "absolute-names acls add-file after-date anchored append atime-preserve auto-compress backup block-number blocking-factor bzip2 catenate "
                    + "check-device check-links checkpoint checkpoint-action clamp-mtime compare compress concatenate confirmation create delay-directory-restore "
                    + "delete dereference diff directory exclude exclude-backups exclude-caches exclude-caches-all exclude-caches-under exclude-from exclude-ignore "
                    + "exclude-ignore-recursive exclude-tag exclude-tag-all exclude-tag-under exclude-vcs exclude-vcs-ignores extract file files-from force-local "
                    + "format full-time get group group-map gunzip gzip hard-dereference help hole-detection ignore-case ignore-command-error ignore-failed-read "
                    + "ignore-zeros incremental index-file info-script interactive keep-directory-symlink keep-newer-files keep-old-files label level list "
                    + "listed-incremental lzip lzma lzop mode mtime multi-volume new-volume-script newer newer-mtime no-acls no-anchored no-auto-compress "
                    + "no-check-device no-delay-directory-restore no-ignore-case no-ignore-command-error no-null no-overwrite-dir no-quote-chars no-recursion "
                    + "no-same-owner no-same-permissions no-seek no-selinux no-unquote no-verbatim-files-from no-wildcards no-wildcards-match-slash no-xattrs null "
                    + "numeric-owner occurrence old-archive one-file-system one-top-level overwrite overwrite-dir owner owner-map pax-option portability posix "
                    + "preserve-order preserve-permissions quote-chars quoting-style read-full-records record-size recursion recursive-unlink remove-files restrict "
                    + "rmt-command rsh-command same-order same-owner same-permissions seek selinux show-defaults show-omitted-dirs show-snapshot-field-ranges "
                    + "show-stored-names show-transformed-names skip-old-files sort sparse sparse-version starting-file strip-components suffix tape-length "
                    + "test-label to-command to-stdout totals touch transform uncompress ungzip unlink-first unquote update usage use-compress-program utc "
                    + "verbatim-files-from verbose verify version volno-file warning wildcards wildcards-match-slash xattrs xattrs-exclude xattrs-include xform xz "
                    + "zstd"),
            Map.entry("make", "always-make assume-new assume-old check-symlink-times debug directory dry-run environment-overrides eval file help ignore-errors include-dir "
                    + "jobs just-print keep-going load-average makefile max-load new-file no-builtin-rules no-builtin-variables no-keep-going no-print-directory "
                    + "no-silent old-file output-sync print-data-base print-directory question quiet recon silent stop touch trace version warn-undefined-variables "
                    + "what-if"),
            Map.entry("cp", "archive attributes-only backup context copy-contents debug dereference force help interactive link no-clobber no-dereference no-preserve "
                    + "no-target-directory one-file-system parents preserve recursive reflink remove-destination sparse strip-trailing-slashes suffix symbolic-link "
                    + "target-directory update verbose version"),
            Map.entry("mv", "backup context debug force help interactive no-clobber no-copy no-target-directory strip-trailing-slashes suffix target-directory update "
                    + "verbose version"),
            Map.entry("install", "backup compare context debug directory group help mode no-target-directory owner preserve-context preserve-timestamps strip strip-program "
                    + "suffix target-directory verbose version"),
            Map.entry("ln", "backup directory force help interactive logical no-dereference no-target-directory physical relative suffix symbolic target-directory "
                    + "verbose version"),
            Map.entry("rm", "dir force help interactive no-preserve-root one-file-system preserve-root recursive verbose version"),
            Map.entry("iconv", "from-code help list output silent to-code usage verbose version"),
            Map.entry("sed", "debug expression file follow-symlinks help in-place line-length null-data posix quiet regexp-extended sandbox separate silent unbuffered "
                    + "version"),
            Map.entry("sort", "batch-size buffer-size check compress-program debug dictionary-order field-separator files0-from general-numeric-sort help "
                    + "human-numeric-sort ignore-case ignore-leading-blanks ignore-nonprinting key merge month-sort numeric-sort output parallel random-sort "
                    + "random-source reverse sort stable temporary-directory unique version version-sort zero-terminated"),
            Map.entry("split", "additional-suffix bytes elide-empty-files filter help hex-suffixes line-bytes lines number numeric-suffixes separator suffix-length "
                    + "unbuffered verbose version"),
            Map.entry("csplit", "digits elide-empty-files help keep-files prefix quiet silent suffix-format suppress-matched version"),
            Map.entry("tee", "append help ignore-interrupts output-error version"),
            Map.entry("touch", "date help no-create no-dereference reference time version"),
            Map.entry("mkdir", "context help mode parents verbose version"),
            Map.entry("file", "apple brief checking-printout compile debug dereference exclude exclude-quiet extension files-from help keep-going list magic-file mime "
                    + "mime-encoding mime-type no-buffer no-dereference no-pad no-sandbox parameter preserve-date print0 raw separator special-files uncompress "
                    + "uncompress-noreport version"),
            Map.entry("patch", "backup backup-if-mismatch basename-prefix batch binary context directory dry-run ed force forward fuzz get help ifdef ignore-whitespace "
                    + "input merge no-backup-if-mismatch normal output posix prefix quiet quoting-style read-only reject-file reject-format remove-empty-files "
                    + "reverse set-time set-utc silent strip suffix unified verbose version version-control"),
            Map.entry("diff", "GTYPE-group-format LTYPE-line-format brief color context ed exclude exclude-from expand-tabs from-file help horizon-lines ifdef "
                    + "ignore-all-space ignore-blank-lines ignore-case ignore-file-name-case ignore-matching-lines ignore-space-change ignore-tab-expansion "
                    + "ignore-trailing-space initial-tab label left-column line-format minimal new-file no-dereference no-ignore-file-name-case normal paginate "
                    + "palette rcs recursive report-identical-files show-c-function show-function-line side-by-side speed-large-files starting-file "
                    + "strip-trailing-cr suppress-blank-empty suppress-common-lines tabsize text to-file unidirectional-new-file unified version width"),
            Map.entry("gzip", "best decompress fast force help keep license list name no-name quiet recursive rsyncable stdout suffix synchronous test verbose version"),
            Map.entry("xz", "compress decompress extreme force help keep list long-help quiet stdout test threads verbose version"),
            Map.entry("bzip2", "best compress decompress fast force help keep license quiet small stdout test verbose version"),
            Map.entry("xargs", "arg-file delimiter eof exit help interactive max-args max-chars max-lines max-procs no-run-if-empty null open-tty process-slot-var replace "
                    + "show-limits verbose version"),
            Map.entry("env", "block-signal chdir debug default-signal help ignore-environment ignore-signal list-signal-handling null split-string unset version"),
            Map.entry("shuf", "echo head-count help input-range output random-source repeat version zero-terminated"),
            Map.entry("truncate", "help io-blocks no-create reference size version"),
            Map.entry("shred", "exact force help iterations random-source remove size verbose version zero"),
            Map.entry("chmod", "changes help no-preserve-root preserve-root quiet recursive reference silent verbose version"),
            Map.entry("chown", "changes dereference from help no-dereference no-preserve-root preserve-root quiet recursive reference silent verbose version"),
            Map.entry("mktemp", "directory dry-run help quiet suffix tmpdir version"),
            Map.entry("wget", "accept accept-regex adjust-extension append-output ask-password auth-no-challenge background backup-converted backups base bind-address "
                    + "body-data body-file ca-certificate ca-directory certificate certificate-type ciphers compression config connect-timeout content-disposition "
                    + "content-on-error continue convert-file-only convert-links crl-file cut-dirs debug default-page delete-after directory-prefix dns-timeout "
                    + "domains exclude-directories exclude-domains execute follow-ftp follow-tags force-directories force-html ftp-password ftp-user "
                    + "ftps-clear-data-connection ftps-fallback-to-ftp ftps-implicit ftps-resume-ssl header help hsts-file http-password http-user https-only "
                    + "ignore-case ignore-length ignore-tags include-directories inet4-only inet6-only input-file keep-session-cookies level limit-rate "
                    + "load-cookies local-encoding max-redirect method mirror no-cache no-check-certificate no-clobber no-config no-cookies no-directories "
                    + "no-dns-cache no-glob no-host-directories no-hsts no-http-keep-alive no-if-modified-since no-iri no-netrc no-parent no-passive-ftp no-proxy "
                    + "no-remove-listing no-use-server-timestamps no-verbose no-warc-compression no-warc-digests no-warc-keep-log output-document output-file "
                    + "page-requisites password pinnedpubkey post-data post-file prefer-family preserve-permissions private-key private-key-type progress "
                    + "protocol-directories proxy-password proxy-user quiet quota random-file random-wait read-timeout recursive referer regex-type reject "
                    + "reject-regex rejected-log relative remote-encoding report-speed restrict-file-names retr-symlinks retry-connrefused retry-on-host-error "
                    + "retry-on-http-error save-cookies save-headers secure-protocol server-response show-progress span-hosts spider start-pos strict-comments "
                    + "timeout timestamping tries trust-server-names unlink use-askpass user user-agent verbose version wait waitretry warc-cdx warc-dedup "
                    + "warc-file warc-header warc-max-size warc-tempdir xattr"),
            Map.entry("timeout", "foreground help kill-after preserve-status signal verbose version"),
            Map.entry("uniq", "all-repeated check-chars count group help ignore-case repeated skip-chars skip-fields unique version zero-terminated"),
            Map.entry("nice", "adjustment help version"),
            Map.entry("nohup", "help version"),
            Map.entry("stdbuf", "error help input output version"),
            Map.entry("base64", "decode help ignore-garbage version wrap"),
            Map.entry("zip", "DOS-names adjust-sfx archive-comment before-date compress-1 compress-2 compress-3 compress-4 compress-5 compress-6 compress-7 compress-8 "
                    + "compress-9 compression-method copy-entries delete difference-archive display-bytes display-counts display-dots display-globaldots "
                    + "display-usize display-volume dot-size encrypt entry-comments exclude fifo filesync fix fixfix force-descriptors force-zip64 freshen "
                    + "from-crlf from-date grow help include junk-paths junk-sfx latest-time license log-append log-info logfile-path more-help move must-match "
                    + "names-stdin no-dir-entries no-wild output-file password paths quiet recurse-paths recurse-patterns regex show-command show-debug show-files "
                    + "show-just-unicode show-options show-unicode split-bell split-pause split-size split-verbose store strip-extra suffixes symlinks temp-path "
                    + "test to-crlf unicode unzip-command update verbose version wild-stop-dirs"),
            Map.entry("mypy", "allow-any-generics allow-any-unimported allow-redefinition allow-redefinition-new allow-redefinition-old allow-untyped-calls "
                    + "allow-untyped-decorators allow-untyped-defs allow-untyped-globals always-false always-true any-exprs-report cache-dir cache-fine-grained "
                    + "check-untyped-defs cobertura-xml-report command config-file custom-typeshed-dir custom-typing-module deprecated-calls-exclude "
                    + "disable-error-code disallow-any-decorated disallow-any-explicit disallow-any-expr disallow-any-generics disallow-any-unimported "
                    + "disallow-incomplete-defs disallow-redefinition disallow-redefinition-new disallow-subclassing-any disallow-untyped-calls "
                    + "disallow-untyped-decorators disallow-untyped-defs disallow-untyped-globals enable-error-code enable-incomplete-feature exclude "
                    + "exclude-gitignore explicit-package-bases extra-checks find-occurrences fixed-format-cache follow-imports follow-untyped-imports help "
                    + "hide-column-numbers hide-error-code-links hide-error-codes hide-error-context hide-error-end html-report ignore-missing-imports "
                    + "implicit-optional implicit-reexport incremental install-types interactive junit-format junit-xml linecount-report linecoverage-report "
                    + "lineprecision-report module namespace-packages native-parser no-check-untyped-defs no-color-output no-error-summary no-exclude-gitignore "
                    + "no-fixed-format-cache no-implicit-optional no-implicit-reexport no-incremental no-install-types no-namespace-packages no-native-parser "
                    + "no-pretty no-silence-site-packages no-site-packages no-sqlite-cache no-strict-bytes no-strict-equality no-strict-equality-for-none "
                    + "no-strict-optional no-warn-no-return no-warn-redundant-casts no-warn-unreachable no-warn-unused-configs no-warn-unused-ignores "
                    + "non-interactive num-workers output package pdb platform pretty python-executable python-version raise-exceptions report-deprecated-as-note "
                    + "scripts-are-modules shadow-file show-absolute-path show-column-numbers show-error-code-links show-error-codes show-error-context "
                    + "show-error-end show-traceback skip-cache-mtime-checks skip-version-check sqlite-cache strict strict-bytes strict-equality "
                    + "strict-equality-for-none tb txt-report untyped-calls-exclude verbose version warn-incomplete-stub warn-no-return warn-redundant-casts "
                    + "warn-return-any warn-unreachable warn-unused-configs warn-unused-ignores xml-report xslt-html-report xslt-txt-report"),
            Map.entry("flake8", "append-config benchmark bug-report builtins color config count disable-noqa doctests enable-extensions exclude exit-zero extend-exclude "
                    + "extend-ignore extend-select filename format hang-closing help ignore indent-size isolated jobs max-complexity max-doc-length max-line-length "
                    + "no-show-source output-file per-file-ignores quiet require-plugins select show-source statistics stdin-display-name tee verbose version")
    ).entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> Arrays.asList(e.getValue().split(" "))));
    // the programs that run a command after their own options: their options end at the first word that is none
    private static final Set<String> RUNNERS = Set.of("env", "xargs", "timeout", "nice", "nohup", "stdbuf");

    // The words with each long option of the program named in full, up to `--`. The shell's redirections and their files are
    // passed by.
    static List<String> complete(List<String> words) {
        if (words.isEmpty()) return words;
        String program = ShellRules.baseName(words.get(0));
        List<String> names = NAMES.get(program);
        if (names == null) return words;
        List<String> out = new ArrayList<>(words);
        for (int k = 1; k < out.size(); k++) {
            String w = out.get(k);
            if (w.matches("^[0-9]*(>>?|>\\||&>>?|<>|>&|<&|<<<|<<-?|<)$")) {
                k++;
                continue;
            }
            if (w.equals("--") || RUNNERS.contains(program) && !w.startsWith("-")) break;
            String full = full(names, w);
            if (full != null) out.set(k, full);
        }
        return out;
    }

    private static String full(List<String> names, String w) {
        if (!w.startsWith("--") || w.length() < 3) return null;
        int eq = w.indexOf('=');
        String part = eq < 0 ? w.substring(2) : w.substring(2, eq);
        if (part.isEmpty() || names.contains(part)) return null;
        String found = null;
        for (String n : names) {
            if (!n.startsWith(part)) continue;
            if (found != null) return null;
            found = n;
        }
        return found == null ? null : "--" + found + (eq < 0 ? "" : w.substring(eq));
    }
}
