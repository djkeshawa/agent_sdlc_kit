package sdlc.selftest;

import static sdlc.selftest.Asserts.check;
import static sdlc.selftest.Asserts.expect;
import static sdlc.selftest.Asserts.json;
import static sdlc.selftest.Asserts.shell;
import static sdlc.selftest.Asserts.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import sdlc.cli.Upgrade;
import sdlc.core.Config;
import sdlc.core.Locks;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.Work;
import sdlc.guard.Decision;
import sdlc.util.Proc;
import sdlc.workflow.Approvals;
import sdlc.workflow.Catalog;
import sdlc.workflow.Checks;
import sdlc.workflow.CatalogScan;
import sdlc.workflow.CoChange;
import sdlc.workflow.Contracts;
import sdlc.workflow.Eval;
import sdlc.workflow.Lanes;
import sdlc.workflow.Solution;
import sdlc.workflow.TestLocks;
import sdlc.workflow.Verify;
import sdlc.workflow.Workflow;

final class MultiRepoTests {
    private MultiRepoTests() {}

    static void run(Path tmp) throws IOException {
        eval(tmp);
        Config saved = Ctx.cfg;
        Ctx.cfg = Config.parse(CONFIG);
        try {
            catalog(tmp);
            contracts();
            scan(tmp);
            solution();
            epicFlow(tmp);
            lockFiles(tmp);
            locks(tmp);
            contractPolicy(tmp);
            phase3(tmp);
        } finally {
            Ctx.cfg = saved;
            for (String f : List.of("catalog-info.yaml", "api/openapi.yaml", "api/events.yaml")) Files.deleteIfExists(tmp.resolve(f));
        }
    }

    static final String CONFIG = "stack: java-maven\nproject:\n  name: payments-service\n  team: pay\njira:\n  projectKeys: [PROJ]\n"
            + "confluence:\n  publish:\n    lld: {space: DEV}\n    testDesign: {space: QE}\n    solution: {space: ARCH}\n"
            + "gates:\n  approvers:\n    solution: [arch]\nlanes:\n  enabled: true\n";

    static final String OPENAPI = """
            openapi: 3.0.3
            paths:
              /orders/{orderId}/refunds:
                post:
                  parameters:
                    - {name: Idempotency-Key, in: header, required: true, schema: {type: string}}
                  requestBody:
                    content:
                      application/json:
                        schema: {$ref: '#/components/schemas/RefundRequest'}
                  responses:
                    "201": {description: created}
                    "409": {description: closed}
              /refunds/{id}:
                get:
                  responses:
                    "200":
                      description: ok
                      content:
                        application/json:
                          schema:
                            type: object
                            properties:
                              status: {type: string, enum: [PENDING, DONE]}
                              amount: {type: string}
            components:
              schemas:
                RefundRequest:
                  type: object
                  required: [amount]
                  properties:
                    amount: {type: string}
                    reason: {type: string, enum: [DAMAGED, OTHER]}
            """;

    static final String ASYNCAPI = """
            asyncapi: 2.6.0
            channels:
              refund-events:
                publish:
                  message:
                    name: RefundRequested
                    payload:
                      type: object
                      properties:
                        refundId: {type: string}
            """;

    static final String CATALOG = """
            apiVersion: backstage.io/v1alpha1
            kind: Component
            metadata:
              name: payments-service
              annotations:
                sdlc/owns: "payment, Refund"
                sdlc/invariants: "a captured payment is never deleted; refunds never exceed the payment"
            spec:
              type: service
              owner: group:default/team-payments
              providesApis: [payments-api, refund-events]
              consumesApis: [orders-api]
            ---
            apiVersion: backstage.io/v1alpha1
            kind: API
            metadata:
              name: payments-api
            spec:
              type: openapi
              owner: team-payments
              definition:
                $text: ./api/openapi.yaml
            ---
            apiVersion: backstage.io/v1alpha1
            kind: API
            metadata:
              name: refund-events
            spec:
              type: asyncapi
              owner: team-payments
              definition:
                $text: ./api/events.yaml
            """;

    static final String ORDERS_CATALOG = """
            apiVersion: backstage.io/v1alpha1
            kind: Component
            metadata:
              name: orders-service
              annotations:
                sdlc/owns: "order"
            spec:
              owner: team-orders
              providesApis: [orders-api]
              consumesApis: [refund-events]
            ---
            apiVersion: backstage.io/v1alpha1
            kind: API
            metadata:
              name: orders-api
            spec:
              type: openapi
              definition:
                $text: ./api/orders.yaml
            """;

    private static void catalog(Path tmp) throws IOException {
        check("catalog: missing file is a problem", Catalog.checkProblems().get(0).contains("missing"));
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG.replace("sdlc/owns: \"payment, Refund\"", "sdlc/owns: \"\""));
        Store.writeText(tmp.resolve("api/openapi.yaml"), OPENAPI);
        List<String> p = Catalog.checkProblems();
        check("catalog: empty owns and a missing API file are problems", p.stream().anyMatch(x -> x.contains("sdlc/owns")) && p.stream().anyMatch(x -> x.contains("api/events.yaml does not exist")));
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG);
        Store.writeText(tmp.resolve("api/events.yaml"), ASYNCAPI);
        check("catalog: complete file has no problems", Catalog.checkProblems().isEmpty());
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG.replaceFirst("\n---\n", "\n--- # the API\n")
                .replace("  name: payments-service\n", "  name: payments-service\n  description: |\n    Takes payments.\n    ---\n    Refunds too.\n"));
        check("catalog: a --- with a comment parts the entities, and a --- inside a | block does not", Catalog.checkProblems().isEmpty() && Catalog.load().apis.size() == 2);
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG.replace("\n", "\r\n"));
        check("catalog: a file with CR LF line ends parts its entities", Catalog.checkProblems().isEmpty() && Catalog.load().apis.size() == 2);
        String second = CATALOG.replace("  name: payments-api\n", "  name: payments-api\n  bad: [x\n");
        Store.writeText(tmp.resolve("catalog-info.yaml"), second);
        check("catalog: an error in the second entity names the file's line", Catalog.checkProblems().stream().anyMatch(x -> x.startsWith("catalog-info.yaml: YAML line " + line(second, "  bad: [x") + ": ")));
        String third = CATALOG.replace("  name: refund-events\n", "  name: refund-events\n  name: again\n");
        Store.writeText(tmp.resolve("catalog-info.yaml"), third);
        check("catalog: a key twice in the third entity names the file's line", Catalog.checkProblems().stream()
                .anyMatch(x -> x.startsWith("catalog-info.yaml: YAML line " + line(third, "  name: again") + ": the key 'name' a second time")));
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG.replace("  name: payments-api\n", "  name: payments-api\n  description: a\u001B[2Jb\n"));
        String said = printed(Catalog::check);
        check("catalog: check prints a problem's text of the file with a control sign as ?" + (said.contains("PROBLEM ") ? "" : " (printed " + said + ")"),
                said.contains("PROBLEM catalog-info.yaml: YAML line ") && said.contains("description: a?[2Jb") && said.indexOf('\u001B') < 0);
        Config cfg = Ctx.cfg;
        try {
            Ctx.cfg = Config.parse(CONFIG + "catalog:\n  file: docs/catalog.yaml\n");
            Store.writeText(tmp.resolve("docs/catalog.yaml"), second);
            check("catalog: a problem names the catalog file set in sdlc.yml, with its line", Catalog.checkProblems().stream()
                    .anyMatch(x -> x.startsWith("docs/catalog.yaml: YAML line " + line(second, "  bad: [x") + ": ")));
            Store.writeText(tmp.resolve("docs/catalog.yaml"), CATALOG);
            String ok = printed(Catalog::check);
            check("catalog: check names the catalog file set in sdlc.yml when it is complete" + (ok.startsWith("docs/catalog.yaml OK: ") ? "" : " (printed " + ok + ")"),
                    ok.startsWith("docs/catalog.yaml OK: component payments-service"));
            Ctx.cfg = Config.parse(CONFIG + "github:\n  relatedRepos:\n    - {repo: acme/orders-service, name: orders}\n");
            String orders = ORDERS_CATALOG.replace("  name: orders-api\n", "  name: orders-api\n  name: again\n");
            Store.writeText(Ctx.work("repos", "orders", "catalog-info.yaml"), orders);
            String synced = printed(Catalog::sync);
            check("catalog: sync names a problem in another repository's catalog with its file and line" + (synced.contains("  PROBLEM ") ? "" : " (printed " + synced + ")"),
                    synced.contains("- acme/orders-service: component orders-service, 0 API definition(s)\n  PROBLEM acme/orders-service/catalog-info.yaml: YAML line "
                            + line(orders, "  name: again") + ": the key 'name' a second time"));
            Files.write(Ctx.work("repos", "orders", "catalog-info.yaml"), latin1(ORDERS_CATALOG + "  description: caf", new byte[] {(byte) 0xe9}, "\n"));
            String notText = printed(Catalog::sync);
            check("catalog: sync names another repository's catalog file that is not UTF-8, and reads none of it" + (notText.contains("not read") ? "" : " (printed " + notText + ")"),
                    notText.contains("- acme/orders-service: not read\n  PROBLEM acme/orders-service/catalog-info.yaml: it is not UTF-8 text, so it is not read: save it as UTF-8\n")
                            && notText.contains("0 of 1 repositories synced"));
        } finally {
            Ctx.cfg = cfg;
            Files.deleteIfExists(tmp.resolve("docs/catalog.yaml"));
            Files.deleteIfExists(Ctx.work("repos", "orders", "catalog-info.yaml"));
            for (String f : List.of("orders-service.yaml", "orders-service.yaml.json")) Files.deleteIfExists(Ctx.work("catalog", "repos", f));
        }
        Files.write(tmp.resolve("catalog-info.yaml"), latin1(CATALOG + "# caf", new byte[] {(byte) 0xe9}, "\n"));
        String latin = "";
        try {
            Catalog.checkProblems();
        } catch (sdlc.core.UsageException e) {
            latin = e.getMessage();
        }
        check("catalog: check names its file that is not UTF-8 (said " + latin + ")", latin.equals("catalog-info.yaml is not valid: it is not UTF-8 text: save it as UTF-8"));
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG);
        Catalog c = Catalog.load();
        check("catalog: this repo's component with owner, owns and invariants", c.self() != null && c.self().name().equals("payments-service") && c.self().owner().equals("team-payments")
                && c.self().owns().equals(List.of("payment", "refund")) && c.self().invariants().size() == 2);
        check("catalog: APIs belong to the component that provides them", "payments-service".equals(c.apis.get("refund-events").component()));
        check("catalog: contract files are the API definitions", c.contractFiles().equals(List.of("api/openapi.yaml", "api/events.yaml")));
        Store.writeText(tmp.resolve(".sdlc/catalog/repos/orders-service.yaml"), ORDERS_CATALOG);
        Store.write(tmp.resolve(".sdlc/catalog/repos/orders-service.yaml.json"), Store.map("repo", "acme/orders-service"));
        Store.writeText(tmp.resolve(".sdlc/catalog/apis/orders-api.yaml"), "openapi: 3.0.3\npaths:\n  /orders/{id}:\n    get:\n      responses:\n        \"200\": {description: ok}\n");
        c = Catalog.load();
        check("catalog: synced components load with their repository", c.components.get("orders-service") != null && c.components.get("orders-service").repo().equals("acme/orders-service"));
        check("catalog: repository -> component", Catalog.componentOfRepo("acme/orders-service").equals("orders-service") && Catalog.componentOfRepo("acme/Other").equals("other"));
        String graph = c.graphText();
        check("catalog: graph lists components, owns and operations", graph.contains("| orders-service | acme/orders-service |") && graph.contains("POST /orders/{orderId}/refunds")
                && graph.contains("message RefundRequested on refund-events") && graph.contains("GET /orders/{id}"));
        Path orders = c.apis.get("orders-api").localCopy();
        String original = Files.readString(orders);
        Store.writeText(orders, "openapi: 3.0.3\npaths:\n  /status:\n    get: {}\n");
        String updated = c.graphText();
        Store.writeText(orders, original);
        check("catalog: a new graph rereads changed API files even when the catalog instance is reused",
                updated.contains("GET /status") && !updated.contains("GET /orders/{id}") && c.graphText().equals(graph));
    }

    private static byte[] latin1(String a, byte[] mid, String b) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes(a.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        out.writeBytes(mid);
        out.writeBytes(b.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private static String printed(java.util.function.IntSupplier run) {
        java.io.PrintStream out = System.out;
        java.io.ByteArrayOutputStream sink = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(sink, true, java.nio.charset.StandardCharsets.UTF_8));
        try {
            run.getAsInt();
        } finally {
            System.setOut(out);
        }
        return sink.toString(java.nio.charset.StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static long line(String text, String at) {
        return text.substring(0, text.indexOf(at)).chars().filter(ch -> ch == '\n').count() + 1;
    }

    private static void contracts() {
        Contracts.Spec v1 = Contracts.parse(OPENAPI);
        check("contracts: OpenAPI operations", v1.operations().keySet().equals(Set.of("POST /orders/{orderId}/refunds", "GET /refunds/{id}")));
        Contracts.Op post = v1.operations().get("POST /orders/{orderId}/refunds");
        check("contracts: $ref body, required field and header", post.requiredRequest().containsAll(Set.of("body:amount", "header:Idempotency-Key")) && post.requestEnums().get("body:reason").contains("OTHER"));
        check("contracts: AsyncAPI messages", Contracts.parse(ASYNCAPI).operations().containsKey("message RefundRequested on refund-events"));
        String v2 = OPENAPI.replace("required: [amount]", "required: [amount, reason]").replace("enum: [DAMAGED, OTHER]", "enum: [DAMAGED]")
                .replace("\"409\": {description: closed}", "\"422\": {description: closed}").replace("        amount: {type: string}\n        reason", "        amount: {type: number}\n        reason")
                .replace("  /refunds/{id}:\n    get:", "  /refunds/{id}:\n    delete:") + "";
        List<Contracts.Change> d = Contracts.diff(v1, Contracts.parse(v2));
        check("contracts: new required field is breaking", d.stream().anyMatch(x -> x.breaking() && x.detail().contains("new required body:reason")));
        check("contracts: removed enum value is breaking", d.stream().anyMatch(x -> x.breaking() && x.detail().contains("enum value OTHER removed")));
        check("contracts: removed response code is breaking", d.stream().anyMatch(x -> x.breaking() && x.detail().contains("response 409 removed")));
        check("contracts: a changed property type is breaking", d.stream().anyMatch(x -> x.breaking() && x.detail().contains("body:amount type string -> number")));
        check("contracts: removed and added operations", d.stream().anyMatch(x -> x.kind().equals("removed") && x.operation().equals("GET /refunds/{id}"))
                && d.stream().anyMatch(x -> x.kind().equals("added") && x.operation().equals("DELETE /refunds/{id}")));
        check("contracts: an unchanged spec has no changes", Contracts.diff(v1, Contracts.parse(OPENAPI)).isEmpty());
        check("contracts: a path with a slash at its end is another path",
                Contracts.diff(v1, Contracts.parse(OPENAPI.replace("/orders/{orderId}/refunds:", "/orders/{orderId}/refunds/:"))).stream().anyMatch(c -> c.kind().equals("removed")));
        check("contracts: a channel written in another case is another channel",
                Contracts.diff(Contracts.parse(ASYNCAPI), Contracts.parse(ASYNCAPI.replace("refund-events", "Refund-Events"))).stream().anyMatch(c -> c.kind().equals("removed")));
        check("contracts: another name for a path parameter is not another operation",
                Contracts.diff(v1, Contracts.parse(OPENAPI.replace("/orders/{orderId}/refunds", "/orders/{id}/refunds"))).isEmpty());
        check("contracts: operation names normalise", Contracts.normalize("post  /orders/{orderId}/refunds").equals(Contracts.normalize("POST /orders/{id}/refunds"))
                && !Contracts.normalize("GET /orders/").equals(Contracts.normalize("GET /orders")) && !Contracts.normalize("message A on Orders").equals(Contracts.normalize("message A on orders"))
                && !Contracts.normalize("message A on room 1").equals(Contracts.normalize("message A on room  1"))
                && !Contracts.normalize("message A on orders").equals(Contracts.normalize("message A on orders ")));
        check("contracts: called paths match templates", Contracts.pathMatches("/orders/{id}", "/orders/{orderId}") && Contracts.pathMatches("/orders/{id}", "/orders/42?x=1")
                && !Contracts.pathMatches("/orders/{id}", "/orders/42/lines"));
    }

    private static void scan(Path tmp) throws IOException {
        Store.writeText(tmp.resolve("src/main/resources/application.yml"), "clients:\n  orders:\n    url: http://orders-service.internal:8080\n    path: /orders\n"
                + "topics:\n  refunds: refund-events\n");
        Store.writeText(tmp.resolve("src/main/java/com/acme/pay/OrdersClient.java"), "@FeignClient(name = \"orders\", url = \"${clients.orders.url}\")\ninterface OrdersClient {\n"
                + "  @GetMapping(\"${clients.orders.path}/{id}\")\n  Order get(@PathVariable String id);\n}\n");
        Store.writeText(tmp.resolve("src/main/java/com/acme/pay/Events.java"), "class Events {\n  @KafkaListener(topics = {\"order-events\", \"${topics.refunds}\"}, groupId = \"pay\")\n  void on(String m) {}\n"
                + "  void send() { kafkaTemplate.send(\"refund-events\", m); }\n  void call() { webClient.get().uri(\"/customers/{id}\", id).retrieve(); }\n}\n");
        Store.writeText(tmp.resolve("src/test/java/com/acme/pay/FakeTest.java"), "class FakeTest { void t() { restTemplate.getForObject(\"/test-only\", String.class); } }\n");
        Catalog c = Catalog.load();
        List<CatalogScan.Edge> edges = CatalogScan.scan(tmp, "payments-service", c);
        java.util.function.Predicate<String> has = t -> edges.stream().anyMatch(e -> (e.kind() + " " + e.target()).equals(t));
        check("scan: provided operations from the API files", has.test("provides POST /orders/{orderId}/refunds") && has.test("provides message RefundRequested on refund-events"));
        check("scan: Feign call with resolved path and host", has.test("calls GET /orders/{id}") && has.test("calls host orders-service.internal"));
        check("scan: Kafka listener topics, placeholder resolved", has.test("consumes topic order-events") && has.test("consumes topic refund-events"));
        check("scan: KafkaTemplate send and WebClient call", has.test("produces topic refund-events") && has.test("calls GET /customers/{id}"));
        check("scan: test code is not scanned", !has.test("calls GET /test-only"));
        check("scan: evidence has file and line", edges.stream().anyMatch(e -> e.target().equals("GET /orders/{id}") && e.file().endsWith("OrdersClient.java") && e.line() == 3));
        check("scan: the call resolves to the providing component", "orders-service".equals(CatalogScan.provider(c, "GET /orders/{id}")) && "orders-service".equals(CatalogScan.provider(c, "host orders-service.internal")));
        check("scan: declared use is not reported", CatalogScan.undeclared(c, edges).isEmpty());
        Store.writeText(tmp.resolve("src/main/resources/application-dev.yml"), "a: 1\n---\nb: [x\n---\ntopics:\n  later: later-events\n");
        Store.writeText(tmp.resolve("src/main/java/com/acme/pay/Later.java"), "class Later {\n  @KafkaListener(topics = {\"${topics.later}\"}, groupId = \"pay\")\n  void on(String m) {}\n}\n");
        Store.writeText(tmp.resolve("src/main/resources/application-ci.yml"), "logging:\n  console: |\n    %d %msg%n");
        List<String> problems = new java.util.ArrayList<>();
        List<CatalogScan.Edge> again = CatalogScan.scan(tmp, "payments-service", c, problems);
        check("scan: an application yml the reader refuses is named with its file and line, and the others still resolve" + (problems.size() == 1 ? "" : " (said " + problems + ")"),
                problems.equals(List.of("src/main/resources/application-dev.yml: YAML line 3: expected , or ] in a list: b: [x (its values resolve no ${...})"))
                        && again.stream().anyMatch(e -> (e.kind() + " " + e.target()).equals("consumes topic refund-events")));
        check("scan: the documents after a refused one in the same application yml still resolve",
                again.stream().anyMatch(e -> (e.kind() + " " + e.target()).equals("consumes topic later-events")));
        Files.delete(tmp.resolve("src/main/resources/application-dev.yml"));
        Files.delete(tmp.resolve("src/main/java/com/acme/pay/Later.java"));
        Store.writeText(tmp.resolve("src/main/resources/application-dir.yml"), "%YAML 1.2\n---\ntopics:\n  d: delta-events\n");
        Store.writeText(tmp.resolve("src/main/java/com/acme/pay/Dir.java"), "class Dir {\n  @KafkaListener(topics = {\"${topics.d}\"}, groupId = \"pay\")\n  void on(String m) {}\n}\n");
        problems.clear();
        List<CatalogScan.Edge> dir = CatalogScan.scan(tmp, "payments-service", c, problems);
        check("scan: a document headed by a directive is refused whole, as its WARN says, and none of its values resolve" + " (said " + problems + ")",
                problems.equals(List.of("src/main/resources/application-dir.yml: YAML line 1: a directive (%YAML, %TAG), which the kit does not read: %YAML 1.2 (its values resolve no ${...})"))
                        && dir.stream().noneMatch(e -> (e.kind() + " " + e.target()).equals("consumes topic delta-events"))
                        && dir.stream().anyMatch(e -> (e.kind() + " " + e.target()).equals("consumes topic refund-events")));
        Files.delete(tmp.resolve("src/main/resources/application-dir.yml"));
        Files.delete(tmp.resolve("src/main/java/com/acme/pay/Dir.java"));
        Files.delete(tmp.resolve("src/main/resources/application-ci.yml"));
        byte[] e9 = {(byte) 0xe9};
        Files.write(tmp.resolve("src/main/resources/application-aa.yml"), latin1("topics:\n  refunds: caf", e9, "\n"));
        Files.write(tmp.resolve("src/main/resources/application-ab.properties"), latin1("topics.latin=caf", e9, "-events\n"));
        Files.write(tmp.resolve("src/main/java/com/acme/pay/Latin.java"), latin1("// caf", e9, "\nclass Latin {\n  @KafkaListener(topics = {\"${topics.latin}\"}, groupId = \"pay\")\n  void on(String m) {}\n}\n"));
        problems.clear();
        List<CatalogScan.Edge> latin = CatalogScan.scan(tmp, "payments-service", c, problems);
        check("scan: an application yml that is not UTF-8 is named and the files after it still resolve" + (problems.size() == 1 ? "" : " (said " + problems + ")"),
                problems.equals(List.of("src/main/resources/application-aa.yml: it is not UTF-8 text (its values resolve no ${...})"))
                        && latin.stream().anyMatch(e -> (e.kind() + " " + e.target()).equals("consumes topic refund-events")));
        check("scan: a .properties file in ISO-8859-1 is read as java.util.Properties reads it, and code that is not UTF-8 is still scanned",
                latin.stream().anyMatch(e -> (e.kind() + " " + e.target()).equals("consumes topic caf\u00e9-events") && e.file().endsWith("Latin.java")));
        Files.delete(tmp.resolve("src/main/resources/application-aa.yml"));
        Files.delete(tmp.resolve("src/main/resources/application-ab.properties"));
        Files.delete(tmp.resolve("src/main/java/com/acme/pay/Latin.java"));
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG.replace("consumesApis: [orders-api]", "consumesApis: []"));
        check("scan: undeclared use is reported", CatalogScan.undeclared(Catalog.load(), edges).stream().anyMatch(x -> x.contains("uses orders-service")));
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG);
        Files.deleteIfExists(tmp.resolve("src/test/java/com/acme/pay/FakeTest.java"));
        check("scan: JS fetch, axios and kafkajs", jsEdges().containsAll(List.of("calls POST /orders/{}", "calls GET /refunds", "consumes topic order-events", "produces topic refund-events")));
    }

    private static List<String> jsEdges() {
        List<CatalogScan.Edge> out = new java.util.ArrayList<>();
        CatalogScan.scanCode("web", "src/api.ts", "await fetch(`${BASE}/orders/${id}`, { method: 'POST' });\nconst r = await axios.get('/refunds');\n"
                + "await consumer.subscribe({ topics: ['order-events'] });\nawait producer.send({ topic: 'refund-events', messages });\n", Map.of(), out);
        check("scan: evidence stays on its original line when later matchers return to the start of the file",
                out.stream().map(CatalogScan.Edge::line).toList().equals(List.of(3, 4, 2, 1)));
        return out.stream().map(e -> e.kind() + " " + e.target()).toList();
    }

    static final String SOLUTION_MD = """
            # PROJ-50 - Solution design

            ## Requirements

            - R-01: When a paid order is less than 30 days old, the payments service shall accept a refund request.
            - R-02: When a refund is requested, the orders service shall show the refund status on the order.

            ```yaml
            # sdlc-solution
            requirements: [R-01, R-02]
            components:
              - name: payments-service
                role: provider
                change: new refund endpoint and RefundRequested event
                requirements: [R-01]
                evidence: [src/main/java/com/acme/pay/PaymentService.java:42]
              - name: orders-service
                role: consumer
                change: show refund status on the order
                requirements: [R-02]
            ruledOut:
              - {name: notification-service, reason: already notifies on any status change}
            disputed: []
            contracts:
              - {provider: payments-service, api: payments-api, add: ["POST /orders/{orderId}/refunds"], compatibility: additive}
            order: [payments-service, orders-service]
            ```
            """;

    private static void solution() {
        Solution s = Solution.parse(SOLUTION_MD);
        check("solution: parsed with requirement texts", s.components.keySet().equals(Set.of("payments-service", "orders-service")) && s.requirementText.get("R-01").startsWith("When a paid order"));
        check("solution: a valid design has no problems", s.problems(Catalog.load()).isEmpty());
        List<String> bad = Solution.parse(SOLUTION_MD.replace("requirements: [R-02]", "requirements: []").replace("disputed: []", "disputed: [ledger-service]")
                .replace("name: orders-service", "name: shipping-service").replace("compatibility: additive", "compatibility: additive, remove: [\"GET /refunds/{id}\"]")).problems(Catalog.load());
        check("solution: uncovered requirement", bad.stream().anyMatch(x -> x.contains("R-02 is covered by no component")));
        check("solution: disputed components block publishing", bad.stream().anyMatch(x -> x.contains("disputed")));
        check("solution: unknown component", bad.stream().anyMatch(x -> x.contains("shipping-service is not in the catalog")));
        check("solution: a removal must be declared breaking", bad.stream().anyMatch(x -> x.contains("breaking change")));
        check("solution: slice has the component's requirements and contracts", s.slice("orders-service").contains("R-02: When a refund") && s.slice("orders-service").contains("mayConsume:\n  - {provider: payments-service")
                && s.slice("orders-service").contains("mergeOrder: 2 of 2"));
        Solution s2 = Solution.parse(SOLUTION_MD.replace("change: new refund endpoint and RefundRequested event", "change: new refund endpoint only"));
        check("solution: a change to one component re-hashes only its slice", !s.sliceHash("payments-service").equals(s2.sliceHash("payments-service")) && s.sliceHash("orders-service").equals(s2.sliceHash("orders-service")));
        check("solution: allowed contract operations", s.allowedAdds("payments-api").equals(Set.of("POST /orders/{}/refunds")) && !s.breakingAllowed("payments-api"));
        check("solution: draft without block is refused", Asserts.throwsUsage(() -> Solution.parse("# no block")));
    }

    private static void epicFlow(Path tmp) throws IOException {
        Fakes.Tracker tracker = new Fakes.Tracker();
        Fakes.Wiki wiki = new Fakes.Wiki();
        Fakes.Recorder said = new Fakes.Recorder();
        Workflow w = new Workflow(tracker, wiki, said);
        Path draft = tmp.resolve(".sdlc/PROJ-50/drafts/solution.md");
        Store.writeText(draft, SOLUTION_MD.replace("disputed: []", "disputed: [ledger-service]"));
        check("epic: publishing refused while a component is disputed", Asserts.throwsUsage(() -> {
            try {
                w.docs.publish("PROJ-50", "solution", draft);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }));
        Store.writeText(draft, SOLUTION_MD);
        check("epic: solution design published", w.docs.publish("PROJ-50", "solution", draft) == 0 && wiki.byTitle("ARCH", "PROJ-50 - Solution design") != null);
        check("epic: stories refused before the architect approves", w.stories.create("PROJ-50") == 1 && tracker.created.isEmpty());
        String page = wiki.byTitle("ARCH", "PROJ-50 - Solution design").id();
        tracker.say("PROJ-50", Approvals.line("PROJ-50", "solution", wiki.page(page)), "dev", false);
        check("epic: only a named architect approves", !w.approvals.check("PROJ-50", "solution").approved());
        tracker.say("PROJ-50", Approvals.line("PROJ-50", "solution", wiki.page(page)), "arch", false);
        check("epic: one story per component, in merge order", w.stories.create("PROJ-50") == 0 && tracker.created.size() == 2
                && tracker.created.get(0).summary().startsWith("[payments-service]") && tracker.created.get(0).type().equals("Story")
                && tracker.parent.get(tracker.created.get(0).key()).equals("PROJ-50"));
        String payStory = tracker.created.get(0).key(), ordersStory = tracker.created.get(1).key();
        Solution s = Solution.parse(SOLUTION_MD);
        check("epic: the story carries its slice and hash", tracker.descriptions.get(payStory).contains("solutionSlice: " + s.sliceHash("payments-service")));
        check("epic: stories create again adds nothing", w.stories.create("PROJ-50") == 0 && tracker.created.size() == 2);
        tracker.add("PROJ-49", "PROJ-50", "[orders-service] old attempt", "Done", "Story");
        said.err.clear();
        check("epic: a second child tagged [orders-service] keeps the recorded story, creates nothing, and names both", w.stories.create("PROJ-50") == 0
                && tracker.created.size() == 3 && sdlc.util.Json.obj(sdlc.util.Json.obj(Work.state("PROJ-50").get("stories")).get("orders-service")).get("key").equals(ordersStory)
                && String.join("\n", said.err).contains("[orders-service] has 2 children of PROJ-50: " + ordersStory + " (To Do), PROJ-49 (Done)"));
        Map<String, Object> epicState = Work.state("PROJ-50");
        Object storiesBefore = epicState.remove("stories");
        Work.save("PROJ-50", epicState);
        said.err.clear();
        check("epic: with no story recorded, two children tagged [orders-service] refuse stories create, and nothing is created", w.stories.create("PROJ-50") == 1
                && tracker.created.size() == 3 && String.join("\n", said.err).contains("Nothing created under PROJ-50"));
        epicState.put("stories", storiesBefore);
        Work.save("PROJ-50", epicState);
        tracker.parent.remove("PROJ-49");
        tracker.created.remove(2);

        List<String> reads = new ArrayList<>();
        wiki.read = p -> { reads.add(p.id()); return p; };
        check("epic: docs pull writes this repo's slice", w.docs.pull(payStory) == 0 && Files.readString(tmp.resolve(".sdlc/" + payStory + "/sources/solution-slice.md")).contains("solutionSlice: " + s.sliceHash("payments-service")));
        check("epic: the solution slice and the local page come from a single read", java.util.Collections.frequency(reads, page) == 1);
        wiki.indexing = true;
        reads.clear();
        check("epic: the solution is pulled once even before search returns it", w.docs.pull(payStory) == 0
                && java.util.Collections.frequency(reads, page) == 1
                && Files.readString(tmp.resolve(".sdlc/" + payStory + "/sources/index.md")).contains("solution-" + page + ".md"));
        wiki.indexing = false;
        Proc.run(tmp, "git", "switch", "-q", "-c", "feature/" + payStory + "-refunds");
        Path lld = tmp.resolve(".sdlc/" + payStory + "/drafts/lld.md");
        Store.writeText(lld, lldText("cross-component", "000000000000"));
        w.docs.publish(payStory, "lld", lld);
        String lldPage = wiki.byTitle("DEV", payStory + " - LLD - pay").id();
        tracker.say(payStory, Approvals.line(payStory, "lld", wiki.page(lldPage)), "lead", false);
        wiki.approvedTestDesign(tracker, payStory);
        check("lanes: an LLD from an old slice is refused", w.tasks.create(payStory) == 1 && String.join("\n", said.err).contains("solutionSlice is '000000000000'"));
        Store.writeText(lld, lldText("patch", s.sliceHash("payments-service")));
        w.docs.publish(payStory, "lld", lld);
        tracker.say(payStory, Approvals.line(payStory, "lld", wiki.page(lldPage)), "lead", false);
        check("lanes: a lane below the facts is refused", w.tasks.create(payStory) == 1 && String.join("\n", said.err).contains("Set lane: cross-component"));
        Store.writeText(lld, lldText("cross-component", s.sliceHash("payments-service")));
        w.docs.publish(payStory, "lld", lld);
        tracker.say(payStory, Approvals.line(payStory, "lld", wiki.page(lldPage)), "lead", false);
        reads.clear();
        check("lanes: the right lane and slice create tasks", w.tasks.create(payStory) == 0 && "cross-component".equals(Work.state(payStory).get("lane")));
        check("lanes: the approval, slice and allowance share one solution page", java.util.Collections.frequency(reads, page) == 1);
        wiki.read = p -> p;
        said.out.clear();
        check("feature: status is not ready while a component has no approved LLD", w.feature.status("PROJ-50") == 1
                && String.join("\n", said.out).contains("v3 approved") && String.join("\n", said.out).contains("no LLD yet") && String.join("\n", said.out).contains("1 of 2"));

        Store.writeText(draft, SOLUTION_MD.replace("change: new refund endpoint and RefundRequested event", "change: new refund endpoint only"));
        w.docs.publish("PROJ-50", "solution", draft);
        tracker.say("PROJ-50", Approvals.line("PROJ-50", "solution", wiki.page(page)), "arch", false);
        int before = tracker.comments.getOrDefault(ordersStory, List.of()).size();
        check("epic: a new solution version comments only on the changed story", w.stories.create("PROJ-50") == 0
                && tracker.comments.get(payStory).stream().anyMatch(c -> c.body().contains("changed this story's slice"))
                && tracker.comments.getOrDefault(ordersStory, List.of()).size() == before);
        check("lanes: task start refused once the solution changed this component's slice", w.tasks.start(tracker.created.get(2).key()) == 1
                && String.join("\n", said.err).contains("changed this component's slice"));
        said.out.clear();
        w.feature.status("PROJ-50");
        check("feature: an LLD from the old slice shows as outdated", String.join("\n", said.out).contains("OUTDATED"));
        Proc.run(tmp, "git", "switch", "-q", "feature/PROJ-7-refunds");

        Store.writeText(tmp.resolve(".sdlc/PROJ-60/drafts/lld.md"), lldText("patch", "").replace("src/main/java/com/acme/refund/**", "api/openapi.yaml"));
        w.docs.publish("PROJ-60", "lld", tmp.resolve(".sdlc/PROJ-60/drafts/lld.md"));
        tracker.say("PROJ-60", Approvals.line("PROJ-60", "lld", wiki.page(wiki.byTitle("DEV", "PROJ-60 - LLD - pay").id())), "lead", false);
        wiki.approvedTestDesign(tracker, "PROJ-60");
        check("lanes: a patch whose task edits a contract file is refused", w.tasks.create("PROJ-60") == 1 && String.join("\n", said.err).contains("may edit contract file api/openapi.yaml"));
        said.out.clear();
        check("lanes: classify names the floor and why", Lanes.classify(w, "PROJ-60") == 0 && String.join("\n", said.out).contains("Lowest lane for PROJ-60: component"));
    }

    private static void lockFiles(Path tmp) throws IOException {
        Path repo = Files.createTempDirectory(tmp, "locks");
        int limit = Proc.maxOutput;
        try {
            TestRepo.git(repo, "init", "-q", "-b", "main");
            for (int i = 0; i < 10; i++) TestRepo.write(repo, Locks.DIR + "/T-" + i + ".json",
                    "{\"story\":\"T-" + i + "\",\"files\":{\"test/" + i + "\":\"" + "0".repeat(64) + "\"}}");
            TestRepo.write(repo, Locks.DIR + "/broken.json", "{");
            TestRepo.commit(repo, "locks");
            List<String> damaged = new ArrayList<>();
            List<List<String>> commands = new ArrayList<>();
            Proc.watch(commands::add);
            Map<String, Locks.Entry> locks = Locks.lockedAt(repo, "HEAD", damaged);
            Proc.watch(null);
            check("locks: the given repository's locks are read together, reporting the damaged one",
                    locks.size() == 10 && locks.get("test/8").story().equals("T-8") && damaged.size() == 1 && damaged.get(0).contains("broken.json")
                    && commands.stream().filter(c -> c.contains("show") || c.contains("cat-file")).count() == 1);
            Proc.maxOutput = 512;
            List<String> retry = new ArrayList<>();
            check("locks: when the batch is too large, reading each file preserves all locks and errors",
                    Locks.lockedAt(repo, "HEAD", retry).equals(locks) && retry.equals(damaged));
        } finally {
            Proc.watch(null);
            Proc.maxOutput = limit;
            TestRepo.delete(repo);
        }
    }

    private static void locks(Path tmp) throws IOException {
        java.io.PrintStream out = System.out, err = System.err;
        java.io.PrintStream sink = new java.io.PrintStream(java.io.OutputStream.nullOutputStream(), false, java.nio.charset.StandardCharsets.UTF_8);
        System.setOut(sink);
        System.setErr(sink);
        try {
            lockChecks(tmp);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    private static void lockChecks(Path tmp) throws IOException {
        String test = "src/test/java/com/acme/refund/RefundAcceptanceTest.java";
        Path draft = tmp.resolve(".sdlc/PROJ-70/drafts/acceptance/" + test);
        Store.writeText(draft, "class RefundAcceptanceTest { /* TS-01 */ }\n");
        Store.writeText(tmp.resolve(".sdlc/PROJ-70/drafts/acceptance/src/main/java/Sneaky.java"), "class Sneaky {}\n");
        check("locks: only test code can be locked", Asserts.throwsUsage(() -> {
            try {
                TestLocks.lock("PROJ-70", "");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }));
        Files.delete(tmp.resolve(".sdlc/PROJ-70/drafts/acceptance/src/main/java/Sneaky.java"));
        check("locks: QE locks the drafted acceptance test", TestLocks.lock("PROJ-70", "") == 0 && Files.exists(tmp.resolve(test))
                && Locks.isLocked(tmp, test) && Locks.broken(tmp).isEmpty());
        String[] git = {"git", "-c", "user.name=t", "-c", "user.email=t@x", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null"};
        String back = Proc.run(tmp, "git", "rev-parse", "--abbrev-ref", "HEAD").out().strip();
        Path lockFile = tmp.resolve("docs/test-locks/PROJ-70.json");
        String lockText = Files.readString(lockFile);
        Proc.run(tmp, "git", "switch", "-q", "-c", "lock-base");
        Proc.run(tmp, "git", "add", "-f", test, "docs/test-locks/PROJ-70.json");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "test(PROJ-70): lock"));
        String lockedAt = Proc.run(tmp, "git", "rev-parse", "HEAD").out().strip();
        check("locks: nothing loosened against the commit that holds the lock", Locks.loosened(tmp, lockedAt).isEmpty());
        Files.delete(lockFile);
        check("locks: CI sees a lock the base has and the pull request deleted", Locks.loosened(tmp, lockedAt).contains(test + " (PROJ-70): lock removed"));
        Store.writeText(lockFile, lockText.replaceAll("[0-9a-f]{64}", "0".repeat(64)));
        check("locks: CI sees a lock the pull request re-hashed", Locks.loosened(tmp, lockedAt).contains(test + " (PROJ-70): lock changed"));
        check("locks: a lock change beside code is not a lock-only pull request", !Checks.lockOnly(List.of("docs/test-locks/PROJ-70.json", test, "src/main/java/A.java"), lockedAt));
        check("locks: QE's pull request with only the lock and its test is lock-only", Checks.lockOnly(List.of("docs/test-locks/PROJ-70.json", test), lockedAt));
        String sneaky = lockText.replace("\"files\": {", "\"files\": {\"src/main/java/Service.java\": \"" + "0".repeat(64) + "\", ");
        Store.writeText(lockFile, sneaky);
        check("locks: production code listed in the pull request's own lock does not make it lock-only", Locks.isLocked(tmp, "src/main/java/Service.java")
                && !Checks.lockOnly(List.of("docs/test-locks/PROJ-70.json", test, "src/main/java/Service.java"), lockedAt));
        Store.writeText(lockFile, lockText);
        String moved = test.replace("RefundAcceptanceTest", "MovedAcceptanceTest");
        Proc.run(tmp, "git", "mv", test, moved);
        check("locks: git mv of a locked test is its deletion for the pre-commit hook", sdlc.cli.GitHooks.stagedLockProblems(sdlc.cli.GitHooks.staged("ACMR"), sdlc.cli.GitHooks.staged("D"))
                .contains(test + " (PROJ-70): deleted"));
        Proc.run(tmp, "git", "mv", moved, test);
        Proc.run(tmp, "git", "switch", "-q", back);
        Store.writeText(tmp.resolve(test), "class RefundAcceptanceTest { /* TS-01 */ }\n");
        Store.writeText(lockFile, lockText);
        check("locks: a CRLF checkout hashes the same", Locks.hash("a\r\nb\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)).equals(Locks.hash("a\nb\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        Store.write(tmp.resolve(".sdlc/PROJ-70/state.json"), Store.map("story", "PROJ-70", "tasks", Map.of("PROJ-71", Store.map("scope", List.of("src/main/java/com/acme/refund/**")))));
        check("locks: a locked acceptance test is not 'code outside the tasks' scope'", Checks.outsideScope("PROJ-70", List.of(test, "src/main/java/demo/A.java")).equals(List.of("src/main/java/demo/A.java")));
        var guard = sdlc.workflow.Gates.guard(null);
        String doc = "docs/temporary-note.md";
        List<String> batch = List.of("docs/readme.md", doc);
        Path temporary = tmp.resolve(Locks.DIR + "/PROJ-72.json");
        check("locks: an edit and a shell command start without a lock on either document",
                !guard.files.checkEdit(batch).denied() && !guard.shell.check("touch docs/readme.md " + doc, false).denied());
        Store.write(temporary, Store.map("story", "PROJ-72", "files", Map.of(doc, "0".repeat(64))));
        check("locks: the same guard sees the next lock even on a later path in a batch",
                guard.files.checkEdit(batch).reason().contains("locked by QE") && guard.shell.check("touch docs/readme.md " + doc, false).denied());
        Files.delete(temporary);
        check("locks: the same guard sees the removal on the next check",
                !guard.files.checkEdit(batch).denied() && !guard.shell.check("touch docs/readme.md " + doc, false).denied());
        expect("locks: agent edit tool refused on a locked test", tool("replace_string_in_file", "{\"filePath\":\"" + json(tmp) + "/" + test + "\"}"), Decision.Kind.DENY);
        expect("locks: shell write refused on a locked test", shell("echo '' > " + test), Decision.Kind.DENY);
        expect("locks: sed -i refused on a locked test", shell("sed -i s/TS/XX/ " + test), Decision.Kind.DENY);
        expect("locks: rm refused on a locked test", shell("rm " + test), Decision.Kind.DENY);
        expect("locks: agents cannot lock", shell("java .agent/Sdlc.java tests lock PROJ-70 --paths " + test), Decision.Kind.DENY);
        expect("locks: agents may read the lock status", shell("java .agent/Sdlc.java tests status PROJ-70"), Decision.Kind.ALLOW);
        expect("locks: the lock file is protected", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/docs/test-locks/PROJ-70.json\"}"), Decision.Kind.DENY);
        Store.writeText(tmp.resolve(test), "class RefundAcceptanceTest { /* weakened */ }\n");
        check("locks: a changed locked test is broken", Locks.broken(tmp).stream().anyMatch(b -> b.startsWith(test + " (PROJ-70): changed")));
        Config before = Ctx.cfg;
        Ctx.cfg = Config.parse(CONFIG + "build:\n  verify: \"true\"\ntests:\n  lockAcceptance: true\n");
        try {
            check("locks: verify refuses while a locked test is changed", Verify.run() == 1);
            Store.writeText(tmp.resolve(test), "class RefundAcceptanceTest { /* TS-01 */ }\n");
            check("locks: restored, nothing broken", Locks.broken(tmp).isEmpty());
        } finally {
            Ctx.cfg = before;
        }
        Store.writeText(tmp.resolve(test), "class RefundAcceptanceTest { /* weakened */ }\n");
        Proc.run(tmp, "git", "add", "-f", test);
        Store.writeText(tmp.resolve(test), "class RefundAcceptanceTest { /* TS-01 */ }\n");
        check("locks: a weakened test that is staged is caught although the working tree is restored", Locks.broken(tmp).isEmpty()
                && sdlc.cli.GitHooks.stagedLockProblems(List.of(test), List.of()).stream().anyMatch(b -> b.startsWith(test + " (PROJ-70): changed")));
        Proc.run(tmp, "git", "add", "-f", test);
        Store.writeText(tmp.resolve(test), "class RefundAcceptanceTest { /* weakened, not staged */ }\n");
        check("locks: an unstaged change does not block a good staged test", sdlc.cli.GitHooks.stagedLockProblems(List.of(test), List.of()).isEmpty());
        check("locks: a staged deletion of a locked test is caught", sdlc.cli.GitHooks.stagedLockProblems(List.of(), List.of(test)).stream().anyMatch(b -> b.endsWith(": deleted")));
        Proc.run(tmp, "git", "rm", "-q", "-f", "--cached", test);
        Store.writeText(tmp.resolve(test), "class RefundAcceptanceTest { /* weakened */ }\n");
        Store.writeText(tmp.resolve("docs/test-locks/PROJ-70.json"), "{ \"story\": \"PROJ-70\", \"files\": {");
        check("locks: a damaged lock file is reported as broken", Locks.locked(tmp).isEmpty() && Locks.broken(tmp).stream().anyMatch(b -> b.startsWith("docs/test-locks/PROJ-70.json (lock file)")));
        check("locks: a damaged lock file does not count as the story's lock", !Locks.hasStory(tmp, "PROJ-70"));
        check("locks: pre-commit refuses while a lock file is damaged", sdlc.cli.GitHooks.stagedLockProblems(List.of(), List.of()).size() == 1);
        Ctx.cfg = Config.parse(CONFIG + "build:\n  verify: \"true\"\n");
        try {
            check("locks: verify refuses while a lock file is damaged", Verify.run() == 1);
        } finally {
            Ctx.cfg = before;
        }
        Files.delete(tmp.resolve(test));
        Files.delete(tmp.resolve("docs/test-locks/PROJ-70.json"));
        check("locks: with the lock gone, nothing is broken", Locks.broken(tmp).isEmpty());
    }

    private static void contractPolicy(Path tmp) throws IOException {
        sdlc.core.Trusted.env = name -> null;
        try {
            contractPolicyOnADevelopersMachine(tmp);
        } finally {
            sdlc.core.Trusted.env = System::getenv;
        }
    }

    private static void contractPolicyOnADevelopersMachine(Path tmp) throws IOException {
        String[] git = {"git", "-c", "user.name=t", "-c", "user.email=t@x", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=/dev/null"};
        Proc.run(tmp, "git", "switch", "-q", "-c", "feature/PROJ-80-contract");
        Store.writeText(tmp.resolve("api/openapi.yaml"), OPENAPI);
        Proc.run(tmp, "git", "add", "api/openapi.yaml");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "test(PROJ-80): v1"));
        String base = Proc.run(tmp, "git", "rev-parse", "HEAD").out().strip();
        Store.writeText(tmp.resolve("api/openapi.yaml"), OPENAPI.replace("\ncomponents:", "\n  /refunds:\n    get:\n      responses:\n        \"200\": {description: ok}\ncomponents:"));
        Proc.run(tmp, "git", "add", "api/openapi.yaml");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "feat(PROJ-80): list refunds"));
        List<String> changed = List.of("api/openapi.yaml");
        Path allow = Lanes.allowanceFile("PROJ-80");
        check("contracts: a change with no recorded lane fails", Contracts.prPolicy("PROJ-80", base, changed).fails().stream().anyMatch(f -> f.contains("has no PROJ-80.json")));
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "patch", "apis", Map.of()));
        check("contracts: a patch lane allows no contract change", Contracts.prPolicy("PROJ-80", base, changed).fails().stream().anyMatch(f -> f.contains("patch lane of PROJ-80 allows no change")));
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "component", "apis", Map.of("payments-api", Store.map("add", List.of("*"), "remove", List.of(), "breaking", false))));
        check("contracts: a component lane allows an added operation", Contracts.prPolicy("PROJ-80", base, changed).fails().isEmpty());
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "cross-component", "apis", Map.of("payments-api", Store.map("add", List.of("POST /orders/{}/refunds"), "remove", List.of(), "breaking", false))));
        check("contracts: an operation the slice does not list fails", Contracts.prPolicy("PROJ-80", base, changed).fails().stream().anyMatch(f -> f.contains("GET /refunds added, but the solution slice does not list it")));
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "cross-component", "apis", Map.of("payments-api", Store.map("add", List.of("GET /refunds"), "remove", List.of(), "breaking", false))));
        check("contracts: an operation the slice lists passes", Contracts.prPolicy("PROJ-80", base, changed).fails().isEmpty());
        Store.write(allow, Store.map("story", "PROJ-80", "lane", "cross-component", "apis", Map.of("payments-api", Store.map("add", List.of("GET /refunds"), "remove", List.of(), "breaking", false))));
        check("contracts: an operation in an allowance is taken as written, a space at its end included",
                Work.exact(List.of("message A on orders ", "GET /a")).equals(List.of("message A on orders ", "GET /a"))
                && !Contracts.normalize(Work.exact(List.of("message A on orders ")).get(0)).equals(Contracts.normalize("message A on orders")));
        check("contracts: an allowance written before operations were kept exactly is refused, with the way to write it again",
                Contracts.prPolicy("PROJ-80", base, changed).fails().stream().anyMatch(f -> f.contains("earlier version of the kit") && f.contains("tasks create PROJ-80")));
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "cross-component", "apis", Map.of("payments-api", Store.map("add", List.of("GET /refunds/"), "remove", List.of(), "breaking", false))));
        check("contracts: an allowance for a path with a slash at its end does not cover the path without it",
                Contracts.prPolicy("PROJ-80", base, changed).fails().stream().anyMatch(f -> f.contains("GET /refunds added, but the solution slice does not list it")));
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "cross-component", "apis", Map.of("payments-api", Store.map("add", List.of("GET /refunds"), "remove", List.of(), "breaking", false))));
        int limit = Proc.maxOutput;
        Proc.maxOutput = 200;
        try {
            check("contracts: a contract too large to read fails the check", Contracts.prPolicy("PROJ-80", base, changed).fails().stream().anyMatch(f -> f.contains("could not be read") || f.contains("cannot be read")));
        } finally {
            Proc.maxOutput = limit;
        }
        sdlc.core.Trusted.env = name -> name.equals("GITHUB_BASE_REF") ? "main" : null;
        try {
            Contracts.Policy own = Contracts.prPolicy("PROJ-80", base, changed);
            check("contracts: in a pull request build the pull request's own allowance is not used",
                    own.fails().stream().anyMatch(f -> f.contains("has no docs/agent/contracts/PROJ-80.json on") && f.contains("merged first")));
            Proc.run(tmp, "git", "switch", "-q", "-c", "allowance-merged", base);
            Proc.run(tmp, "git", "add", "-f", "docs/agent/contracts/PROJ-80.json");
            Proc.run(tmp, concat(git, "commit", "-q", "-m", "docs(PROJ-80): contract allowance"));
            Proc.run(tmp, "git", "switch", "-q", "feature/PROJ-80-contract");
            Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "patch", "apis", Map.of()));
            Contracts.Policy merged = Contracts.prPolicy("PROJ-80", "allowance-merged", List.of("api/openapi.yaml", "docs/agent/contracts/PROJ-80.json"));
            check("contracts: an allowance merged on the base branch is the one that counts",
                    merged.fails().isEmpty() && merged.warns().stream().anyMatch(w -> w.contains("is not used to judge this pull request")));
        } finally {
            sdlc.core.Trusted.env = name -> null;
        }
        Store.writeText(tmp.resolve("api/openapi.yaml"), OPENAPI.replace("required: [amount]", "required: [amount, reason]"));
        Proc.run(tmp, "git", "add", "api/openapi.yaml");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "feat(PROJ-80): reason required"));
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "component", "apis", Map.of("payments-api", Store.map("add", List.of("*"), "remove", List.of(), "breaking", false))));
        check("contracts: a breaking change fails outside a planned breaking change", Contracts.prPolicy("PROJ-80", base, changed).fails().stream().anyMatch(f -> f.contains("new required body:reason is a breaking change")));
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "cross-component", "apis", Map.of("payments-api", Store.map("add", List.of(), "remove", List.of(), "breaking", true))));
        check("contracts: a planned breaking change passes", Contracts.prPolicy("PROJ-80", base, changed).fails().isEmpty());
        Config before = Ctx.cfg;
        Ctx.cfg = Config.parse(CONFIG.replace("enabled: true", "enabled: false"));
        try {
            Contracts.Policy off = Contracts.prPolicy("PROJ-80", base, changed);
            check("contracts: without lanes a breaking change is a warning", off.fails().isEmpty() && off.warns().stream().anyMatch(x -> x.contains("breaking change")));
        } finally {
            Ctx.cfg = before;
        }
        Proc.run(tmp, "git", "switch", "-q", "-c", "base-moved", base);
        Store.writeText(tmp.resolve("api/openapi.yaml"), OPENAPI.replace("\ncomponents:", "\n  /base-only:\n    get:\n      responses:\n        \"200\": {description: ok}\ncomponents:"));
        Proc.run(tmp, "git", "add", "api/openapi.yaml");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "feat(PROJ-81): base only"));
        Proc.run(tmp, "git", "switch", "-q", "feature/PROJ-80-contract");
        Store.write(allow, Store.map("operations", "exact", "story", "PROJ-80", "lane", "cross-component", "apis", Map.of("payments-api", Store.map("add", List.of("GET /refunds"), "remove", List.of(), "breaking", true))));
        Contracts.Policy moved = Contracts.prPolicy("PROJ-80", "base-moved", changed);
        check("contracts: an operation added on the base branch later is not seen as removed", moved.fails().isEmpty() && Contracts.mergeBase("base-moved").equals(base));
        check("contracts: without a common ancestor the base itself is compared", Contracts.mergeBase("no-such-ref").equals("no-such-ref"));
        Proc.run(tmp, "git", "switch", "-q", "-c", "feature/PROJ-82-move", base);
        Proc.run(tmp, "git", "mv", "api/openapi.yaml", "api/moved.yaml");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "chore(PROJ-82): move the contract"));
        Path allow82 = Lanes.allowanceFile("PROJ-82");
        Store.write(allow82, Store.map("operations", "exact", "story", "PROJ-82", "lane", "component", "apis", Map.of("payments-api", Store.map("add", List.of("*"), "remove", List.of(), "breaking", false))));
        check("contracts: a contract moved away with git mv is checked as removed", !Contracts.prPolicy("PROJ-82", base, List.of("api/moved.yaml")).fails().isEmpty());
        Files.deleteIfExists(allow82);
        Proc.run(tmp, "git", "switch", "-q", "-c", "catalog-base", base);
        Proc.run(tmp, "git", "add", "-f", "catalog-info.yaml");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "chore(PROJ-83): catalog"));
        String catalogBase = Proc.run(tmp, "git", "rev-parse", "HEAD").out().strip();
        Proc.run(tmp, "git", "switch", "-q", "-c", "feature/PROJ-83-hide", catalogBase);
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG.replace("providesApis: [payments-api, refund-events]", "providesApis: [refund-events]"));
        Store.writeText(tmp.resolve("api/openapi.yaml"), OPENAPI.replace("\ncomponents:", "\n  /hidden:\n    get:\n      responses:\n        \"200\": {description: ok}\ncomponents:"));
        Proc.run(tmp, "git", "add", "-f", "catalog-info.yaml", "api/openapi.yaml");
        Proc.run(tmp, concat(git, "commit", "-q", "-m", "feat(PROJ-83): hidden operation"));
        Path allow83 = Lanes.allowanceFile("PROJ-83");
        Store.write(allow83, Store.map("operations", "exact", "story", "PROJ-83", "lane", "patch", "apis", Map.of()));
        check("contracts: an API dropped from the pull request's catalog is still checked", Contracts.prPolicy("PROJ-83", catalogBase, List.of("catalog-info.yaml", "api/openapi.yaml")).fails().stream()
                .anyMatch(f -> f.contains("patch lane of PROJ-83 allows no change")));
        Files.deleteIfExists(allow83);
        Proc.run(tmp, "git", "switch", "-q", "feature/PROJ-80-contract");
        Store.writeText(tmp.resolve("catalog-info.yaml"), CATALOG);
        Files.deleteIfExists(allow);
        Proc.run(tmp, "git", "switch", "-q", "feature/PROJ-7-refunds");
    }

    private static void phase3(Path tmp) throws IOException {
        Config layered = Config.parseLayers("gates:\n  lld: optional\n  testDesign: optional\npaths:\n  protected+: [docs/legal/**]\n", "gates:\n  testDesign: required\n");
        check("org layer: org rule applies", layered.str("gates.lld").equals("optional"));
        check("org layer: the repository overrides the org", layered.str("gates.testDesign").equals("required"));
        check("org layer: org list additions keep the defaults", layered.list("paths.protected").contains("docs/legal/**") && layered.list("paths.protected").contains(".agent/**"));

        Map<String, Set<String>> byEpic = new java.util.LinkedHashMap<>();
        byEpic.put("E-1", Set.of("orders", "payments", "ledger"));
        byEpic.put("E-2", Set.of("orders", "payments"));
        byEpic.put("E-3", Set.of("payments", "ledger"));
        List<CoChange.Pair> pairs = CoChange.pairs(byEpic, Set.of("orders|payments"), Set.of());
        check("cochange: pairs counted over epics, most frequent first", pairs.get(0).count() == 2 && pairs.size() == 3);
        check("cochange: a declared pair is explained", pairs.stream().anyMatch(p -> p.a().equals("orders") && p.b().equals("payments") && p.known().startsWith("declared")));
        check("cochange: an undeclared frequent pair is unexplained", pairs.stream().anyMatch(p -> p.a().equals("ledger") && p.b().equals("payments") && p.count() == 2 && p.known().equals("none")));

        java.io.PrintStream out = System.out;
        System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream(), false, java.nio.charset.StandardCharsets.UTF_8));
        try {
            Path traces = tmp.resolve(".sdlc/PROJ-90/drafts/deps.json");
            Store.writeText(traces, "{\"data\": [{\"parent\": \"payments-service\", \"child\": \"orders-service\", \"callCount\": 42}, {\"parent\": \"x\", \"child\": \"x\"}]}");
            CoChange.importTraces(traces);
            Catalog c = Catalog.load();
            check("traces: Jaeger dependencies become edges from the calling service", c.graphText().contains("| payments-service | runtime host orders-service | orders-service | traces (42 calls)"));

            Path kit = tmp.resolve("kit/template");
            Store.writeText(kit.resolve(".agent/Sdlc.java"), "class Sdlc {}\n");
            Store.writeText(kit.resolve(".agent/sdlc.yml"), "stack: node\n");
            Store.writeText(kit.resolve(".agent/org.yml"), "gates:\n  lld: required\n");
            Store.writeText(kit.resolve(".github/agents/reviewer.agent.md"), "---\nname: reviewer\ntools: ['read']\n---\nReview.\n");
            Store.writeText(tmp.resolve(".github/skills/our-own/SKILL.md"), "ours\n");
            String repoYml = Files.readString(tmp.resolve(".agent/sdlc.yml"));
            check("upgrade --check: out of date, nothing written", Upgrade.run(tmp.resolve("kit").toString(), "r4", true) == 1 && !Files.exists(tmp.resolve(".agent/org.yml")));
            check("upgrade: copies kit files and pins the version", Upgrade.run(tmp.resolve("kit").toString(), "r4", false) == 0
                    && Files.exists(tmp.resolve(".agent/org.yml")) && Store.read(tmp.resolve(".agent/kit.version")).get("version").equals("r4"));
            check("upgrade: the repository's sdlc.yml and its own skills stay", Files.readString(tmp.resolve(".agent/sdlc.yml")).equals(repoYml) && Files.exists(tmp.resolve(".github/skills/our-own/SKILL.md")));
            check("upgrade --check: up to date afterwards", Upgrade.run(tmp.resolve("kit").toString(), "r4", true) == 0);
        } finally {
            System.setOut(out);
            for (String f : List.of(".agent/Sdlc.java", ".agent/org.yml", ".agent/kit.version", ".github/agents/reviewer.agent.md", ".github/skills/our-own/SKILL.md", "docs/agent/lessons.md")) Files.deleteIfExists(tmp.resolve(f));
        }
        expect("upgrade: agents cannot run it", shell("java .agent/Sdlc.java upgrade --from ../kit"), Decision.Kind.DENY);
    }

    private static String[] concat(String[] a, String... b) {
        String[] out = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static String lldText(String lane, String slice) {
        return "# LLD\n\n```yaml\n# sdlc-tasks\nlane: " + lane + "\n" + (slice.isEmpty() ? "" : "solutionSlice: " + slice + "\n") + "tasks:\n  - id: T1\n    title: Refund API\n"
                + "    scope: [src/main/java/com/acme/refund/**]\n    acceptance:\n      - Given a paid order, then 201\n```\n";
    }

    private static void eval(Path tmp) throws IOException {
        check("eval: components from a YAML list", Eval.components("components: [Orders-Service, payments-service]").equals(Set.of("orders-service", "payments-service")));
        check("eval: components from mappings", Eval.components("components:\n  - name: a\n    role: provider\n  - {name: b}\n").equals(Set.of("a", "b")));
        check("eval: components from a solution draft", Eval.components("# Sol\n\n```yaml\n# sdlc-solution\ncomponents:\n  - name: pay\n```\n").equals(Set.of("pay")));
        check("eval: no components in junk", Eval.components(": : [").isEmpty());
        Eval.CaseScore s = Eval.score("E-1", Set.of("a", "b"), List.of(Set.of("a", "b"), Set.of("a"), Set.of("a", "b", "c")));
        check("eval: recall averaged over runs", Math.abs(s.recall() - (1 + 0.5 + 1) / 3) < 1e-9);
        check("eval: precision averaged over runs", Math.abs(s.precision() - (1 + 1 + 2.0 / 3) / 3) < 1e-9);
        check("eval: pass@k when one run is exact, not pass^k", s.anyExact() && !s.allExact() && !s.consistent());
        Eval.CaseScore all = Eval.score("E-2", Set.of("a"), List.of(Set.of("a"), Set.of("a")));
        check("eval: pass^k and consistent when every run is exact", all.allExact() && all.consistent());
        Eval.CaseScore none = Eval.score("E-3", Set.of("a"), List.of(Set.of()));
        check("eval: an empty answer scores zero", none.recall() == 0 && none.precision() == 0);

        Store.writeText(tmp.resolve(".sdlc/hidden/eval/truth/E-9.yml"), "components: [a]\n");
        expect("eval: agents cannot read the ground truth", tool("read_file", "{\"filePath\":\"" + json(tmp) + "/.sdlc/hidden/eval/truth/E-9.yml\"}"), Decision.Kind.DENY);
        expect("eval: nor cat it", shell("cat .sdlc/hidden/eval/truth/E-9.yml"), Decision.Kind.DENY);
        expect("eval: nor by glob", shell("cat .sdlc/hidden/eval/truth/*"), Decision.Kind.DENY);
        expect("eval: nor edit it", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/.sdlc/hidden/eval/truth/E-9.yml\"}"), Decision.Kind.DENY);
        expect("eval: case inputs stay readable", tool("read_file", "{\"filePath\":\"" + json(tmp) + "/docs/agent/eval/scoping/cases/E-9.md\"}"), Decision.Kind.ALLOW);
        expect("eval: hold-out folder is hidden", shell("cat .sdlc/hidden/holdout/T.java"), Decision.Kind.DENY);
        expect("eval: agents cannot score (the report shows the truth)", shell("java .agent/Sdlc.java eval score"), Decision.Kind.DENY);
        expect("eval: nor collect", shell("sh .agent/bin/sdlc eval collect E-9"), Decision.Kind.DENY);
        expect("eval: answers are agent-writable", tool("create_file", "{\"filePath\":\"" + json(tmp) + "/.sdlc/eval/inbox/run1/E-9.yml\"}"), Decision.Kind.ALLOW);
    }
}
