package sdlc.cli;

import static java.util.Map.entry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import sdlc.core.Ctx;
import sdlc.core.Git;
import sdlc.core.Store;
import sdlc.util.Glob;
import sdlc.util.SafeOut;
import sdlc.workflow.Checks;

public final class Analyse {
    // In report order. Match Node packages by their whole quoted names.
    private static final List<Map.Entry<String, String>> MARKERS = List.of(
            entry("spring-boot", "Spring Boot"), entry("spring-webflux", "Spring WebFlux (reactive)"), entry("quarkus", "Quarkus"), entry("micronaut", "Micronaut"),
            entry("lombok", "Lombok"), entry("mapstruct", "MapStruct"), entry("hibernate", "Hibernate/JPA"), entry("spring-boot-starter-data-jpa", "Spring Data JPA"),
            entry("mybatis", "MyBatis"), entry("flyway", "Flyway migrations"), entry("liquibase", "Liquibase migrations"),
            entry("kafka", "Kafka"), entry("rabbit", "RabbitMQ"),
            entry("junit-jupiter", "JUnit 5"), entry("junit:junit", "JUnit 4"), entry("mockito", "Mockito"), entry("assertj", "AssertJ"),
            entry("testcontainers", "Testcontainers"), entry("wiremock", "WireMock"), entry("archunit", "ArchUnit"),
            entry("resilience4j", "Resilience4j"), entry("springdoc", "springdoc OpenAPI"), entry("openapi-generator", "OpenAPI generator (contract first)"),
            node("react", "React"), node("next", "Next.js"), node("@angular/core", "Angular"), node("vue", "Vue"), node("express", "Express"),
            node("@nestjs/core", "NestJS"), node("typescript", "TypeScript"),
            node("jest", "Jest"), node("vitest", "Vitest"), node("mocha", "Mocha"), node("@playwright/test", "Playwright"),
            node("cypress", "Cypress"), node("@testing-library/react", "Testing Library"), node("eslint", "ESLint"), node("prettier", "Prettier"),
            node("zod", "zod validation"), node("redux", "Redux"), node("@reduxjs/toolkit", "Redux Toolkit"), node("axios", "axios"),
            node("fastify", "Fastify"), node("koa", "Koa"), node("@prisma/client", "Prisma"), node("typeorm", "TypeORM"), node("sequelize", "Sequelize"),
            node("mongoose", "Mongoose"), node("knex", "Knex"), node("drizzle-orm", "Drizzle ORM"), node("pino", "pino logging"),
            node("winston", "winston logging"), node("supertest", "Supertest"), node("msw", "MSW (mocked HTTP)"),
            node("@tanstack/react-query", "TanStack Query"), node("svelte", "Svelte"),
            entry("\"type\": \"module\"", "ES modules (\"type\": \"module\")"));

    private static Map.Entry<String, String> node(String name, String label) {
        return entry("\"" + name + "\"", label);
    }

    // Search for a literal first. Boundaries and line anchors must still see the whole file.
    private record Idiom(String name, String prefix, Matcher matcher) {
        int count(String text) {
            matcher.reset(text);
            int n = 0;
            if (prefix.isEmpty()) {
                while (matcher.find()) n++;
                return n;
            }
            for (int i = 0; (i = text.indexOf(prefix, i)) >= 0; ) {
                if (matcher.region(i, text.length()).lookingAt()) {
                    n++;
                    i = matcher.end();
                } else i++;
            }
            return n;
        }
    }

    private static Idiom idiom(String name, String before, String literal, String after) {
        Pattern pattern = Pattern.compile(before + Pattern.quote(literal) + after);
        return new Idiom(name, literal, pattern.matcher("").useTransparentBounds(true).useAnchoringBounds(false));
    }

    private static Idiom idiom(String name, String literal, String after) {
        return idiom(name, "", literal, after);
    }

    private static List<Idiom> idioms() {
        String route = "(get|post|put|patch|delete)\\(";
        return List.of(
                idiom("@RestController", "@RestController", "\\b"),
                idiom("@Service", "@Service", "\\b"),
                idiom("@Repository / JpaRepository", "@Repository", "\\b"),
                idiom("@Repository / JpaRepository", "extends ", "(Jpa|Crud|PagingAndSorting)Repository"),
                idiom("@Transactional", "@Transactional", "\\b"),
                idiom("field @Autowired", "@Autowired", "\\s+(private|protected|public)?\\s*[A-Z]\\w*(<[^>]*>)?\\s+\\w+\\s*;"),
                idiom("@RequiredArgsConstructor (Lombok ctor injection)", "@RequiredArgsConstructor", "\\b"),
                idiom("@Slf4j / LoggerFactory", "@Slf4j", "\\b"),
                idiom("@Slf4j / LoggerFactory", "LoggerFactory.getLogger", ""),
                idiom("@ControllerAdvice", "@", "(Rest)?ControllerAdvice\\b"),
                idiom("record types", "\\b", "record", "\\s+[A-Z]\\w*\\s*\\("),
                idiom("Optional", "\\b", "Optional<", ""),
                idiom("@Valid", "@Valid", "(ated)?\\b"),
                idiom("@Mapper (MapStruct)", "@Mapper", "\\b"),
                idiom("@Builder", "@Builder", "\\b"),
                idiom("System.out", "System.", "(out|err)\\.print"),
                idiom("async/await", "\\b", "await", "\\b"),
                idiom("console.log", "console.log(", ""),
                idiom("React function components", "", "export (default )?function [A-Z]\\w*\\(|const [A-Z]\\w* = \\([^)]*\\) =>"),
                idiom("React hooks (useX)", "\\b", "use", "[A-Z]\\w*\\("),
                idiom("any type", ":", "\\s*any\\b"),
                idiom("ESM import", "(?m)^", "import ", ".+ from ['\"]"),
                idiom("CommonJS require", "\\b", "require(", "['\"]"),
                idiom("Express/router routes", "\\b", "app.", route),
                idiom("Express/router routes", "\\b", "router.", route),
                idiom("NestJS @Controller/@Injectable", "@", "(Controller|Injectable)\\("),
                idiom("classes", "(?m)^", "export ", "(default )?class "),
                idiom("default exports", "(?m)^", "export default ", ""),
                idiom("promise .then chains", ".then(", ""),
                idiom("zod schemas", "\\b", "z.object(", ""),
                idiom("process.env reads", "process.env.", ""),
                idiom("@ts-ignore / @ts-expect-error", "@ts-", "(ignore|expect-error)"));
    }

    private Analyse() {}

    public static int facts() throws IOException {
        // A name that would break a line of the facts file is left out of them.
        var protectedPaths = Glob.matching(Ctx.cfg.list("paths.protected"));
        List<String> files = Git.names("ls-files", "-z").stream().filter(f -> !SafeOut.breaksLine(f) && !protectedPaths.test(f)).toList();
        List<String> main = files.stream().filter(Checks.mainCode()).toList();
        List<String> tests = files.stream().filter(Glob.matching(Ctx.cfg.list("paths.test"))).toList();
        StringBuilder sb = new StringBuilder("# Repository facts\n\nGenerated by `java .agent/Sdlc.java analyse` at commit " + Git.shortHead() + ". Facts only; the analyst agent turns them into docs/agent/project-profile.md.\n\n");
        sb.append("## Stack\n\n- Configured stack: ").append(Ctx.cfg.stack()).append('\n');
        for (String marker : List.of("pom.xml", "build.gradle", "build.gradle.kts", "settings.gradle", "package.json", "tsconfig.json", "angular.json", "nx.json", "lerna.json", "pnpm-workspace.yaml", "Jenkinsfile", "Dockerfile", "docker-compose.yml", "sonar-project.properties", ".editorconfig"))
            if (files.contains(marker)) sb.append("- Has `").append(marker).append("`\n");
        sb.append("\n## Size\n\n- Tracked files: ").append(files.size()).append('\n');
        Map<String, Long> byExt = files.stream().map(Checks::ext).collect(Collectors.groupingBy(ext -> ext.isEmpty() ? "(none)" : ext, TreeMap::new, Collectors.counting()));
        sb.append("- By extension: ").append(top(byExt, 15)).append('\n');
        Map<String, Long> byTop = files.stream().collect(Collectors.groupingBy(f -> f.contains("/") ? f.substring(0, f.indexOf('/')) : "(root)", TreeMap::new, Collectors.counting()));
        sb.append("- By top-level folder: ").append(top(byTop, 15)).append('\n');
        sb.append("- Main code files: ").append(main.size()).append(", test files: ").append(tests.size()).append('\n');

        sb.append("\n## Modules\n\n");
        StringBuilder build = new StringBuilder();
        for (String f : files) {
            String name = f.substring(f.lastIndexOf('/') + 1);
            if (name.equals("pom.xml") || name.equals("build.gradle") || name.equals("build.gradle.kts") || name.equals("package.json") && !f.contains("node_modules")) sb.append("- `").append(f).append("`\n");
            if (name.equals("pom.xml") || name.startsWith("build.gradle") || name.equals("package.json")) build.append(read(f));
        }
        sb.append("\n## Frameworks and libraries detected\n\n");
        for (Map.Entry<String, String> m : MARKERS) if (build.indexOf(m.getKey()) >= 0) sb.append("- ").append(m.getValue()).append('\n');
        Matcher jv = Pattern.compile("<(java\\.version|maven\\.compiler\\.release|maven\\.compiler\\.source)>([^<]+)<").matcher(build);
        if (jv.find()) sb.append("- Java version: ").append(jv.group(2)).append('\n');
        Matcher sbv = Pattern.compile("spring-boot-starter-parent</artifactId>\\s*<version>([^<]+)<").matcher(build);
        if (sbv.find()) sb.append("- Spring Boot version: ").append(sbv.group(1)).append('\n');

        sb.append("\n## Naming (class / file name suffixes)\n\n");
        Map<String, Long> suffix = new TreeMap<>();
        Matcher sfx = Pattern.compile("([A-Z][a-z]+)\\.(java|kt|ts|tsx)$").matcher("");
        Matcher js = Pattern.compile("[.-]([a-z]+)\\.(ts|tsx|js|jsx|mjs|cjs)$").matcher("");
        Matcher testName = Pattern.compile(".*\\.(test|spec)\\.[^/]+$").matcher("");
        for (String f : main) {
            if (sfx.reset(f).find()) suffix.merge(sfx.group(1), 1L, Long::sum);
            if (js.reset(f).find() && !testName.reset(f).matches()) suffix.merge("*" + f.charAt(js.start()) + js.group(1), 1L, Long::sum);
        }
        sb.append("- Main code: ").append(top(suffix, 20)).append('\n');
        Map<String, Long> testSuffix = new TreeMap<>();
        Matcher test = Pattern.compile("(IT|Tests?)\\.(?:java|kt)$|\\.(test|spec)\\.[jt]sx?$").matcher("");
        for (String f : tests) {
            String kind = !test.reset(f).find() ? "other" : test.group(1) != null ? "*" + test.group(1) : "*." + test.group(2) + ".*";
            testSuffix.merge(kind, 1L, Long::sum);
        }
        sb.append("- Test files: ").append(testSuffix).append('\n');

        sb.append("\n## Code idioms (occurrences in main code, sample of up to 400 files)\n\n");
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> example = new LinkedHashMap<>();
        List<Idiom> idioms = idioms();
        for (String f : main.subList(0, Math.min(400, main.size()))) {
            String text = read(f);
            for (Idiom idiom : idioms) {
                int n = idiom.count(text);
                if (n == 0) continue;
                counts.merge(idiom.name(), n, Integer::sum);
                example.putIfAbsent(idiom.name(), f);
            }
        }
        for (Map.Entry<String, Integer> e : counts.entrySet()) sb.append("- ").append(e.getKey()).append(": ").append(e.getValue()).append(" (e.g. `").append(example.get(e.getKey())).append("`)\n");

        sb.append("\n## Largest packages / folders of main code\n\n");
        Map<String, Long> pkg = main.stream().collect(Collectors.groupingBy(f -> f.contains("/") ? f.substring(0, f.lastIndexOf('/')) : "", TreeMap::new, Collectors.counting()));
        pkg.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue(), x.getValue())).limit(15).forEach(e -> sb.append("- `").append(e.getKey()).append("`: ").append(e.getValue()).append(" files\n"));

        sb.append("\n## Quality tooling\n\n");
        Matcher tooling = Pattern.compile("(checkstyle.*\\.xml|spotbugs.*\\.xml|pmd.*\\.xml|\\.eslintrc.*|eslint\\.config\\..*|\\.prettierrc.*|tsconfig.*\\.json|jest\\.config\\..*|vitest\\.config\\..*|\\.editorconfig|sonar-project\\.properties|lombok\\.config)").matcher("");
        for (String f : files) {
            String n = f.substring(f.lastIndexOf('/') + 1).toLowerCase();
            if (tooling.reset(n).matches()) sb.append("- `").append(f).append("`\n");
        }
        for (String t : List.of("spotless", "jacoco", "checkstyle", "spotbugs", "pmd", "enforcer", "failsafe")) if (build.indexOf(t) >= 0) sb.append("- build uses ").append(t).append('\n');
        if (files.contains("Jenkinsfile")) {
            Matcher st = Pattern.compile("stage\\s*\\(\\s*['\"]([^'\"]+)['\"]").matcher(read("Jenkinsfile"));
            List<String> stages = new ArrayList<>();
            while (st.find()) stages.add(st.group(1));
            sb.append("- Jenkins stages: ").append(stages).append('\n');
        }
        sb.append("\n## Docs in the repository\n\n");
        files.stream().filter(f -> f.toLowerCase().endsWith(".md") && !f.startsWith(".github/") && !f.startsWith(".agent/")).limit(30).forEach(f -> sb.append("- `").append(f).append("`\n"));

        Path out = Ctx.work("analysis", "facts.md");
        Store.writeText(out, sb.toString());
        System.out.println(sb);
        System.out.println("Saved: " + Ctx.rel(out) + "\nNext: the analyst agent reads it, samples files, and writes " + Ctx.cfg.str("analyse.output") + " from .agent/templates/project-profile.md");
        return 0;
    }

    private static String top(Map<String, Long> m, int n) {
        return m.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue(), x.getValue())).limit(n).map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
    }

    private static String read(String rel) {
        try {
            Path p = Ctx.root.resolve(rel);
            return Files.size(p) > 2_000_000 ? "" : Files.readString(p);
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }
}
