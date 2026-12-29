package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.TestRepo.commit;
import static sdlc.selftest.TestRepo.commitStaged;
import static sdlc.selftest.TestRepo.git;
import static sdlc.selftest.TestRepo.write;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import sdlc.Main;
import sdlc.cli.GitHooks;
import sdlc.sister.WhereElse;

// sdlc where-else: after a fix, the functions that do a similar job are named, at the commit too, and nothing ever fails on it.
final class WhereElseTests {
    private WhereElseTests() {}

    private static final String SRC = "src/main/java/shop/", TEXT = "Where else? This fix changes ";

    private static int code;
    private static String out = "";

    static void run() throws IOException {
        TestRepo.run(repos -> {
            Path repo = shop(repos.temp("sdlc-where-else"));
            asked(repo);
            atCommit(repo);
            languages(repos.temp("sdlc-where-else-languages"));
            shapes(repos.temp("sdlc-where-else-shapes"));
            leftOut(repos.temp("sdlc-where-else-left-out"));
            rareWords(repos.temp("sdlc-where-else-words"));
        });
    }

    private static String listener(String name, String type, String store, String save) {
        return "package shop;\n\nclass " + name + "Listener {\n    // " + name + " in a comment {\n    @KafkaListener(topics = \"" + name + "\")\n    public void on" + name + "(@Payload " + type + " event, @Header(KEY) String key, Acknowledgment ack) {\n"
                + "        log.info(\"got { {}\", key);\n        " + save.formatted(store) + "\n        ack.acknowledge();\n    }\n}\n";
    }

    private static final String PLAIN = "%s.save(event);", ONCE = "if (seen.firstTime(key)) %s.save(event);";

    private static Path shop(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\nworkflow:\n  enabled: false\n");
        write(repo, ".gitignore", ".sdlc/\n");
        write(repo, SRC + "OrderListener.java", listener("Order", "Order", "orders", PLAIN));
        write(repo, SRC + "PaymentListener.java", listener("Payment", "Payment", "payments", PLAIN));
        write(repo, SRC + "RefundListener.java", listener("Refund", "Refund", "refunds", PLAIN));
        write(repo, SRC + "PointsListener.java", listener("Points", "Points", "points", ONCE));
        write(repo, "src/test/java/shop/StockListenerTest.java", listener("Stock", "Stock", "stock", PLAIN));
        write(repo, SRC + "Discounts.java", "package shop;\n\nclass Discounts {\n    static BigDecimal of(BigDecimal total, int percent) {\n        if (percent > 100) throw new IllegalArgumentException(\"percent\");\n        return total.multiply(rate(percent));\n    }\n\n"
                + "    static BigDecimal rate(int percent) {\n        return BigDecimal.valueOf(100 - percent).movePointLeft(2);\n    }\n}\n");
        commit(repo, "Take messages from Kafka");
        return repo;
    }

    private static void sdlc(Path repo, String... args) {
        TestOutput ran = TestOutput.merged(() -> Main.run(args, "", repo));
        code = ran.code();
        out = ran.out().replace("\r\n", "\n");
    }

    private static void asked(Path repo) throws IOException {
        write(repo, SRC + "PaymentListener.java", listener("Payment", "Payment", "payments", ONCE));
        sdlc(repo, "where-else");
        String open = out;
        check("where-else names the other listeners after a fix, each with its file and line: " + out, code == 0 && out.startsWith(TEXT + "onPayment.") && out.contains(SRC + "OrderListener.java  onOrder:6") && out.contains(SRC + "RefundListener.java  onRefund:6"));
        check("where-else names no test and no function with another job: " + out, !out.contains("onStock") && !out.contains("Discounts"));
        check("where-else tells a listener that already has the correction apart: " + out, out.contains("Already with what the change added: onPoints in " + SRC + "PointsListener.java.") && !out.contains("onPoints:"));
        commit(repo, "Charge once");
        sdlc(repo, "where-else");
        check("where-else reads the last commit when nothing is open: " + out, code == 0 && out.equals(open));
        write(repo, SRC + "Discounts.java", "package shop;\n\nclass Discounts {\n    static BigDecimal rate(int percent) {\n        return BigDecimal.valueOf(100L - percent).movePointLeft(4);\n    }\n}\n");
        sdlc(repo, "where-else", "HEAD");
        check("where-else reads the commit it is given, whatever is open: " + out, code == 0 && out.equals(open));
        sdlc(repo, "where-else");
        check("where-else says when no function is like the one that changed: " + out, code == 0 && out.startsWith("No other function does a job like rate."));
        git(repo, "checkout", "-q", "--", ".");
        write(repo, "notes.md", "A line\n");
        sdlc(repo, "where-else");
        check("where-else says when a change edits no function, and names what it reads: " + out, code == 0 && out.startsWith("This change edits no function") && out.contains("(Java, Kotlin, Groovy, Scala, C#, Go, Rust, JavaScript, TypeScript or Python)"));
        java.nio.file.Files.delete(repo.resolve("notes.md"));
        sdlc(repo, "where-else", "nope");
        check("where-else refuses a name that is no commit: " + out, code == 3 && out.contains("nope is not a commit of this repository"));
        sdlc(repo, "where-else", "HEAD", "HEAD");
        check("where-else takes one commit: " + out, code == 3 && out.contains("usage: java .agent/Sdlc.java where-else [<fix commit>]"));
    }

    private static void message(Path repo, String subject) throws IOException {
        write(repo, ".sdlc/message", subject + "\n");
        sdlc(repo, "git-hook", "commit-msg", repo.resolve(".sdlc/message").toString());
    }

    private static void atCommit(Path repo) throws IOException {
        write(repo, SRC + "OrderListener.java", listener("Order", "Order", "orders", ONCE));
        git(repo, "add", "-A");
        message(repo, "fix: save an order once");
        check("workflow off: the commit of a fix gets no note: " + out, code == 0 && !out.contains(TEXT));
        git(repo, "reset", "-q");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\njira:\n  projectKeys: [PAY]\n");
        git(repo, "add", ".agent/sdlc.yml");
        commitStaged(repo, "Switch the workflow on");
        message(repo, "fix(PAY-1): save an order once");
        check("the commit of a fix says nothing of a file that is not staged: " + out, code == 0 && !out.contains(TEXT));
        git(repo, "add", "-A");
        message(repo, "fix(PAY-1): save an order once");
        check("the commit of a fix names the listener that is left, and goes on: " + out, code == 0 && out.contains("[sdlc commit-msg] " + TEXT + "onOrder.") && out.contains("onRefund:6") && !out.contains("onPayment:"));
        for (String subject : new String[] {"feat(PAY-1): save an order once", "chore(PAY-1): add a prefix to the key"}) {
            message(repo, subject);
            check("a commit that speaks of no fix gets no note: " + subject + ": " + out, code == 0 && !out.contains(TEXT));
        }
        write(repo, SRC + "RefundListener.java", listener("Refund", "Refund", "refunds", "refunds.check(event); %s.save(event);"));
        message(repo, "fix(PAY-1): save an order once");
        check("an edit beside the staged fix is no part of it: " + out, code == 0 && out.contains(TEXT + "onOrder.") && out.contains("onRefund:6"));
        write(repo, SRC + "OrderListener.java", listener("Order", "Order", "orders", PLAIN));
        message(repo, "fix(PAY-1): save an order once");
        check("the note reads what is staged, not what is open in the staged file: " + out, code == 0 && out.contains(TEXT + "onOrder."));
        git(repo, "checkout", "-q", "--", SRC);
        message(repo, "feat(PAY-1): end the bug that saved orders twice");
        check("a subject with bug is a fix too: " + out, code == 0 && out.contains(TEXT));
        commit(repo, "Save an order once");
        write(repo, SRC + "RefundListener.java", listener("Refund", "Refund", "refunds", ONCE));
        git(repo, "add", "-A");
        message(repo, "fix(PAY-1): pay a refund once");
        check("the last listener has no sister without the correction: " + out, code == 0 && !out.contains(TEXT));
        commit(repo, "Pay a refund once");
        givesUp(repo);
    }

    // The note must never fail or hold up a commit; and the kit's own code in the project is no place to look.
    private static void givesUp(Path repo) throws IOException {
        write(repo, SRC + "StockWorker.java", listener("Stock", "Stock", "stock", PLAIN));
        write(repo, SRC + "ShipWorker.java", listener("Ship", "Ship", "ships", PLAIN));
        write(repo, ".agent/src/KitListener.java", listener("Kit", "Kit", "kits", PLAIN));
        commit(repo, "Two workers");
        write(repo, SRC + "StockWorker.java", listener("Stock", "Stock", "stock", ONCE));
        git(repo, "add", "-A");
        message(repo, "fix(PAY-1): count stock once");
        check("the note names no function of the kit's own code: " + out, code == 0 && out.contains("onShip:6") && !out.contains("onKit"));
        // Ctx still names this repository, read by the hook above
        Supplier<List<String>> staged = () -> GitHooks.staged("M");
        check("the note is there within the limit", WhereElse.atCommit("fix: count", staged, 60_000).contains(TEXT + "onStock."));
        check("past the limit the note gives up in silence", WhereElse.atCommit("fix: count", () -> {
            try {
                Thread.sleep(2_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return staged.get();
        }, 50).isEmpty());
        TestOutput fault = TestOutput.merged(() -> WhereElse.atCommit("fix: count", () -> {
            throw new StackOverflowError();
        }, 60_000).length());
        check("a fault of the note's own is silence: " + fault.out(), fault.code() == 0 && fault.out().isEmpty());
        git(repo, "reset", "-q", "--hard");
    }

    // One pair of sisters in each kind of code: by braces, by arrows and by indentation, with a decorator over several lines.
    private static void languages(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\nworkflow:\n  enabled: false\n");
        String ts = "export const load%s = async (id: string): Promise<%s> => {\n  // it's { open\n  const answer = await fetch(`/api/{${id}`);\n  return parse(answer, `{`);\n};\n\nexport function title(text: string) {\n  return text.trim();\n}\n";
        write(repo, "web/order.ts", ts.formatted("Order", "Order"));
        write(repo, "web/refund.ts", ts.formatted("Refund", "Refund"));
        String py = "@router.post(\n    \"/%1$s (one\",\n)\ndef print_%1$s(\n    order: Order,\n    printer: str = None,\n):\n    \"\"\"Print { it.\"\"\"\n    page = layout(order)\n\n    spooler.send(page, printer=pick(printer))  # it's\n\n\ndef unrelated():\n    return 1\n";
        write(repo, "print/label.py", py.formatted("label"));
        write(repo, "print/invoice.py", py.formatted("invoice"));
        String rs = "pub(crate) struct %s {\n    name: String,\n}\n\nimpl<'a> Reader<'a> {\n    pub fn read_%s(&self, source: &'a Path) -> Result<Text> {\n        let bytes = std::fs::read(source)?;\n        self.decode(bytes, '{')\n    }\n}\n";
        write(repo, "core/a.rs", rs.formatted("First", "plain"));
        write(repo, "core/b.rs", rs.formatted("Second", "packed"));
        commit(repo, "Three languages");
        pair(repo, "web/order.ts", ts.formatted("Order", "Order").replace("  return parse", "  if (!answer.ok) throw new HttpError(answer);\n  return parse"), "loadOrder", "web/refund.ts  loadRefund:1");
        pair(repo, "print/label.py", py.formatted("label").replace("=pick(printer)", "=nearest(printer, order)"), "print_label", "print/invoice.py  print_invoice:4");
        pair(repo, "core/a.rs", rs.formatted("First", "plain").replace("        self.decode", "        ensure_small(&bytes)?;\n        self.decode"), "read_plain", "core/b.rs  read_packed:6");
        write(repo, "core/a.rs", rs.formatted("First", "plain").replace("name: String,", "name: String,\n    size: u64,"));
        sdlc(repo, "where-else");
        check("a struct of Rust with pub(crate) in front is no function: " + out, code == 0 && out.startsWith("This change edits no function"));
        git(repo, "checkout", "-q", "--", ".");
    }

    // Signatures with brackets, braces or a = between the name and the body.
    private static void shapes(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\nworkflow:\n  enabled: false\n");
        String[][] shapes = {
                {"web/list%s.jsx", "function List%s({ tenant }) {\n  const rows = useRows(tenant);\n  return paint(rows);\n}\n", "List"},
                {"web/grid%s.tsx", "export const Grid%s = ({ owner }: { owner: string; page: number }) => {\n  const cells = useCells(owner);\n  return draw(cells);\n};\n", "Grid"},
                {"store/get%s.go", "package store\n\nfunc (s *Store) Fetch%s(key interface{}) (*Row, error) {\n\trow := s.lookup(key)\n\treturn row.decode()\n}\n", "Fetch"},
                {"core/flush%s.rs", "pub fn flush_%s(sink: &mut Sink) -> Result<(), Fault> {\n    let queued = sink.drain_queue();\n    sink.transmit(queued)\n}\n", "flush_"},
                {"app/Rate%s.scala", "object Holder%1$s {\n  def rate%1$s[T](quote: Quote): Map[String, (Int, T)] = {\n    val spread = market.spreadOf(quote)\n    ledger.book(spread)\n  }\n}\n", "rate"},
                {"lib/sum%s.js", "exports.sum%s = function (basket) {\n  const lines = basket.entries();\n  return lines.reduce(addPrice, zero);\n};\n", "sum"},
        };
        for (String[] s : shapes) for (String n : new String[] {"One", "Two"}) write(repo, s[0].formatted(n), s[1].formatted(n));
        commit(repo, "Shapes");
        for (String[] s : shapes) {
            String file = s[0].formatted("One"), text = s[1].formatted("One"), twin = s[0].formatted("Two");
            // the new line goes before the last line of the body
            int end = text.lastIndexOf('\n', text.lastIndexOf(file.endsWith(".scala") ? "  }" : "}") - 2);
            write(repo, file, text.substring(0, end) + "\n  guardAgainstEmpty(1)" + text.substring(end));
            sdlc(repo, "where-else");
            check("where-else reads " + file + ": " + out, code == 0 && out.startsWith(TEXT + s[2] + "One.") && out.contains("\n  " + twin + "  " + s[2] + "Two:"));
            git(repo, "checkout", "-q", "--", ".");
        }
    }

    // What the guard keeps from agents is not read, and neither is a file with a line that no person wrote.
    private static void leftOut(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\nworkflow:\n  enabled: false\n");
        write(repo, SRC + "OrderListener.java", listener("Order", "Order", "orders", PLAIN));
        write(repo, SRC + "PaymentListener.java", listener("Payment", "Payment", "payments", PLAIN));
        write(repo, "secrets/VaultListener.java", listener("Vault", "Vault", "vaults", PLAIN));
        write(repo, SRC + "BundleListener.java", listener("Bundle", "Bundle", "bundles", PLAIN) + "// " + "x".repeat(6000) + "\n");
        commit(repo, "Listeners");
        write(repo, ".ssh/KeyListener.java", listener("Key", "Key", "keys", PLAIN));
        write(repo, ".aws/CloudListener.java", listener("Cloud", "Cloud", "clouds", PLAIN));
        write(repo, SRC + "PaymentListener.java", listener("Payment", "Payment", "payments", ONCE));
        sdlc(repo, "where-else");
        check("where-else names no function of a private file: " + out, code == 0 && out.contains("onOrder:6") && !out.contains("onVault") && !out.contains("onKey") && !out.contains("onCloud"));
        check("where-else skips a file with a very long line: " + out, code == 0 && !out.contains("onBundle"));
    }

    // The words that every function uses say little: the one that shares a rare word comes first, though another shares more of the others.
    private static void rareWords(Path repo) throws IOException {
        git(repo, "init", "-q", "-b", "main");
        write(repo, ".agent/sdlc.yml", "stack: java-maven\nworkflow:\n  enabled: false\n");
        String all = "audit(input); check(input);";
        StringBuilder many = new StringBuilder("class Many {\n");
        for (int i = 0; i < 12; i++) many.append("    void job").append(i).append("(Request input) { ").append(all).append(" }\n");
        write(repo, SRC + "Many.java", many + "}\n");
        write(repo, SRC + "Mail.java", "class Mail {\n    void welcome(Request input) {\n        " + all + "\n        smtp.deliver(input);\n    }\n}\n");
        write(repo, SRC + "Zeta.java", "class Zeta {\n    void goodbye(Address who) {\n        smtp.deliver(who);\n    }\n}\n");
        commit(repo, "Mail");
        write(repo, SRC + "Mail.java", "class Mail {\n    void welcome(Request input) {\n        " + all + "\n        retry(() -> smtp.deliver(input));\n    }\n}\n");
        sdlc(repo, "where-else");
        check("a rare word counts more than many common ones: " + out, code == 0 && out.contains("similar job and do not have what it added:\n  " + SRC + "Zeta.java  goodbye:2\n"));
    }

    private static void pair(Path repo, String file, String fixed, String changed, String sister) throws IOException {
        write(repo, file, fixed);
        sdlc(repo, "where-else");
        check("where-else reads the functions of " + file + ": " + out, code == 0 && out.startsWith(TEXT + changed + ".") && out.contains("\n  " + sister));
        git(repo, "checkout", "-q", "--", ".");
    }
}
