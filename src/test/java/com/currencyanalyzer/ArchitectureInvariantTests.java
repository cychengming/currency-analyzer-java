package com.currencyanalyzer;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executable architectural, security, Flyway, and UI hygiene invariants promoted from AGENTS.md.
 * Fails fast during Tier 1 verification so regressions cannot slip past prose guidelines.
 */
class ArchitectureInvariantTests {

    private static final String BASE_PACKAGE = "com.currencyanalyzer";
    private static final List<String> POSTGRES_ONLY_DDL_MARKERS = List.of(
        "create extension",
        "pgvector",
        "pg_trgm",
        "using gin",
        "using hnsw",
        "vector("
    );
    private static final List<String> LOCALE_FORMAT_METHODS = List.of(
        ".toLocaleString(",
        ".toLocaleDateString(",
        ".toLocaleTimeString("
    );

    private static JavaClasses productionClasses;

    @BeforeAll
    static void importProductionClasses() {
        productionClasses = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(BASE_PACKAGE);
    }

    @Test
    void postCloseOhlcSyncMustNotUseInProcessScheduledClock() {
        List<String> unexpectedScheduledMethods = new ArrayList<>();
        boolean yahooPollScheduled = false;
        for (JavaClass javaClass : productionClasses) {
            Class<?> reflected = javaClass.reflect();
            for (Method method : reflected.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(Scheduled.class)) {
                    continue;
                }
                String scheduledMethod = reflected.getName() + "#" + method.getName();
                if ("com.currencyanalyzer.marketdata.YahooQuotePoller#poll".equals(scheduledMethod)) {
                    yahooPollScheduled = true;
                    continue;
                }
                unexpectedScheduledMethods.add(scheduledMethod);
            }
        }
        assertTrue(
            unexpectedScheduledMethods.isEmpty(),
            () -> "Cloud Run min-instances=0 and CPU throttling make in-process @Scheduled an unreliable production clock; "
                + "trigger post-close OHLC sync from OIDC Pub/Sub push instead: " + unexpectedScheduledMethods
        );
        assertTrue(
            yahooPollScheduled,
            "YahooQuotePoller#poll must stay @Scheduled so quotes refresh only while this process is awake"
        );
        assertTrue(
            CurrencyAnalyzerApplication.class.isAnnotationPresent(EnableScheduling.class),
            "YahooQuotePoller needs @EnableScheduling; without it the while-awake poll never starts"
        );
    }

    @Test
    void noUnboundedVirtualThreadsInEmbeddingOrRagPackages() {
        noClasses()
            .that().resideInAnyPackage("..ai.rag..", "..ai.knowledge..")
            .should().callMethod(Executors.class, "newVirtualThreadPerTaskExecutor")
            .because("CPU/JNI-bound embedding and RAG pipelines must use a bounded platform thread pool")
            .check(productionClasses);
    }

    @Test
    void noGlobalCsrfDisable() {
        noClasses()
            .should().callMethod(CsrfConfigurer.class, "disable")
            .because("Stateless chains must scope csrf.ignoringRequestMatchers(...) instead of csrf.disable() (java:S4502)")
            .check(productionClasses);
    }

    @Test
    void noDeprecatedPayloadTooLargeHttpStatus() {
        noClasses()
            .should().accessField(HttpStatus.class, "PAYLOAD_TOO_LARGE")
            .because("Spring Boot 4 / Spring 7 replaces PAYLOAD_TOO_LARGE with HttpStatus.CONTENT_TOO_LARGE")
            .check(productionClasses);
    }

    @Test
    void recordsWithArrayComponentsMustOverrideEqualsHashCodeAndToString() {
        List<String> violations = new ArrayList<>();
        for (JavaClass javaClass : productionClasses) {
            Class<?> reflected = javaClass.reflect();
            if (!reflected.isRecord()) {
                continue;
            }
            boolean hasArrayComponent = Arrays.stream(reflected.getRecordComponents())
                .map(RecordComponent::getType)
                .anyMatch(Class::isArray);
            if (!hasArrayComponent) {
                continue;
            }
            if (!declaresMethod(reflected, "equals", Object.class)
                || !declaresMethod(reflected, "hashCode")
                || !declaresMethod(reflected, "toString")) {
                violations.add(reflected.getName());
            }
        }
        assertTrue(
            violations.isEmpty(),
            () -> "Records with array fields must override equals, hashCode, and toString (java:S6218): " + violations
        );
    }

    @Test
    void noCompetingComponentBeansForSameProjectInterface() {
        Map<String, List<String>> implementationsByInterface = new HashMap<>();
        for (JavaClass javaClass : productionClasses) {
            if (javaClass.isInterface() || !isDirectSpringStereotype(javaClass)) {
                continue;
            }
            for (JavaClass iface : javaClass.getAllRawInterfaces()) {
                if (iface.getPackageName().startsWith(BASE_PACKAGE)) {
                    implementationsByInterface
                        .computeIfAbsent(iface.getName(), ignored -> new ArrayList<>())
                        .add(javaClass.getName());
                }
            }
        }

        List<String> conflicts = implementationsByInterface.entrySet().stream()
            .filter(entry -> entry.getValue().size() > 1)
            .map(entry -> entry.getKey() + " -> " + entry.getValue())
            .sorted()
            .toList();

        assertTrue(
            conflicts.isEmpty(),
            () -> "Avoid multiple @Component/@Service/@Repository beans implementing the same interface (java:S9352); "
                + "use a single @Bean factory method in @Configuration instead: " + conflicts
        );
    }

    @Test
    void baseFlywayMigrationsMustNotContainPostgreSqlOnlyDdl() throws IOException {
        Path migrationRoot = Path.of("src", "main", "resources", "db", "migration");
        assertTrue(Files.isDirectory(migrationRoot), "Expected Flyway base migration directory: " + migrationRoot);

        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(migrationRoot)) {
            for (Path sqlFile : paths.filter(path -> path.toString().endsWith(".sql")).toList()) {
                String content = Files.readString(sqlFile, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                for (String marker : POSTGRES_ONLY_DDL_MARKERS) {
                    if (content.contains(marker)) {
                        violations.add(sqlFile + " contains PostgreSQL-only marker '" + marker + "'");
                    }
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            () -> "PostgreSQL-only DDL must live in src/main/resources/db/postgresql-migration/: " + violations
        );
    }

    @Test
    void postgreSqlMigrationsMustGuardCreateExtensionWithAvailabilityCheck() throws IOException {
        Path pgMigrationRoot = Path.of("src", "main", "resources", "db", "postgresql-migration");
        assertTrue(Files.isDirectory(pgMigrationRoot), "Expected PostgreSQL migration directory: " + pgMigrationRoot);

        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(pgMigrationRoot)) {
            for (Path sqlFile : paths.filter(path -> path.toString().endsWith(".sql")).toList()) {
                String content = Files.readString(sqlFile, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                if (content.contains("create extension") && !content.contains("pg_available_extensions")) {
                    violations.add(sqlFile.toString());
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            () -> "PostgreSQL migrations creating extensions must guard with pg_available_extensions: " + violations
        );
    }

    @Test
    void staticUiLocaleFormattingMustExplicitlyUseEnUs() throws IOException {
        Path staticRoot = Path.of("src", "main", "resources", "static");
        assertTrue(Files.isDirectory(staticRoot), "Expected static UI directory: " + staticRoot);

        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(staticRoot)) {
            List<Path> uiFiles = paths
                .filter(Files::isRegularFile)
                .filter(path -> {
                    String name = path.getFileName().toString();
                    return name.endsWith(".js") || name.endsWith(".html");
                })
                .toList();

            for (Path uiFile : uiFiles) {
                List<String> lines = Files.readAllLines(uiFile, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    for (String method : LOCALE_FORMAT_METHODS) {
                        int index = line.indexOf(method);
                        while (index >= 0) {
                            String argsTail = line.substring(index + method.length()).trim();
                            if (!argsTail.startsWith("'en-US'") && !argsTail.startsWith("\"en-US\"")) {
                                violations.add(uiFile + ":" + (i + 1) + " -> " + line.trim());
                            }
                            index = line.indexOf(method, index + method.length());
                        }
                    }
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            () -> "Dashboard UI must use explicit 'en-US' locale formatting instead of browser default locale: " + violations
        );
    }

    @Test
    void staticUiFileInputsMustBeHiddenBehindCustomEnglishControls() throws IOException {
        Path staticRoot = Path.of("src", "main", "resources", "static");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(staticRoot)) {
            List<Path> uiFiles = paths
                .filter(Files::isRegularFile)
                .filter(path -> {
                    String name = path.getFileName().toString();
                    return name.endsWith(".js") || name.endsWith(".html");
                })
                .toList();

            for (Path uiFile : uiFiles) {
                List<String> lines = Files.readAllLines(uiFile, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String normalized = lines.get(i).toLowerCase(Locale.ROOT);
                    boolean isFileInput = normalized.contains("<input")
                        && (normalized.contains("type=\"file\"") || normalized.contains("type='file'"));
                    if (!isFileInput) {
                        continue;
                    }
                    boolean isHidden = normalized.contains("display:none")
                        || normalized.contains("display: none")
                        || normalized.contains(" hidden")
                        || normalized.contains("sr-only");
                    if (!isHidden) {
                        violations.add(uiFile + ":" + (i + 1) + " -> " + lines.get(i).trim());
                    }
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            () -> "Raw browser-locale <input type=\"file\"> controls must stay hidden behind custom English UI buttons: "
                + violations
        );
    }

    @Test
    void mavenWorkflowsMustInstallDistributionThroughSharedRetryAction() throws IOException {
        Path workflowRoot = Path.of(".github", "workflows");
        assertTrue(Files.isDirectory(workflowRoot), "Expected GitHub workflow directory: " + workflowRoot);

        Path sharedAction = Path.of(".github", "actions", "install-maven-distribution", "action.yml");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.list(workflowRoot)) {
            for (Path workflow : paths.filter(path -> {
                String name = path.getFileName().toString();
                return name.endsWith(".yml") || name.endsWith(".yaml");
            }).toList()) {
                String content = Files.readString(workflow, StandardCharsets.UTF_8);
                if (!content.contains("./mvnw")) {
                    continue;
                }
                if (!content.contains("uses: ./.github/actions/install-maven-distribution")) {
                    violations.add(workflow + " runs ./mvnw without the shared Maven download retry action");
                }
            }
        }

        if (!Files.isRegularFile(sharedAction)) {
            violations.add("Missing shared Maven download retry action: " + sharedAction);
        } else {
            String action = Files.readString(sharedAction, StandardCharsets.UTF_8);
            if (!action.contains("Failed to fetch") || !action.contains("attempts=3") || !action.contains("delay_seconds=5")) {
                violations.add(sharedAction + " must keep the CI retry: 3 attempts, 5s delay, retry only Failed to fetch");
            }
        }

        assertTrue(
            violations.isEmpty(),
            () -> "Maven workflows must share one download-retry action instead of copying wget-without-retry: " + violations
        );
    }

    private static boolean isDirectSpringStereotype(JavaClass javaClass) {
        return javaClass.isAnnotatedWith(Component.class)
            || javaClass.isAnnotatedWith(Service.class)
            || javaClass.isAnnotatedWith(Repository.class);
    }

    private static boolean declaresMethod(Class<?> clazz, String name, Class<?>... parameterTypes) {
        try {
            Method method = clazz.getDeclaredMethod(name, parameterTypes);
            return method.getDeclaringClass().equals(clazz);
        } catch (NoSuchMethodException ignored) {
            return false;
        }
    }
}
