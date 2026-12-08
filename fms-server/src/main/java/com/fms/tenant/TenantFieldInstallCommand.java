package com.fms.tenant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import java.util.Properties;

/** 固定测试库的具名维护命令；启动器另核工具绑定、备份和持续停写门禁。 */
public final class TenantFieldInstallCommand {
    private static final Path ROOT = Path.of("F:/finance-system-1.0");
    private static final ObjectMapper JSON = JsonMapper.builder()
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build()
        .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    static {
        JSON.coercionConfigFor(String.class)
            .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Integer, com.fasterxml.jackson.databind.cfg.CoercionAction.Fail)
            .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Float, com.fasterxml.jackson.databind.cfg.CoercionAction.Fail)
            .setCoercion(com.fasterxml.jackson.databind.cfg.CoercionInputShape.Boolean, com.fasterxml.jackson.databind.cfg.CoercionAction.Fail);
    }

    record Result(int formatVersion, boolean readOnly, String declaredToolBindingSha256,
            String packageDirectory, TenantFieldInstallInspector.Inspection inspection) {}
    record Finalized(int formatVersion, String packageDirectory, String inspectRunBindingSha256,
            String backupReceiptPath, TenantFieldInstallExecutor.Gates gates,
            TenantFieldInstallInspector.Inspection inspection,
            Map<String, TenantFieldInstallInspector.KeptTable> keptTables) {}

    public static void main(String[] args) {
        int result = run(args);
        if (result != 0) System.exit(result);
    }

    static int run(String[] args) {
        if (args.length > 0 && Set.of("Finalize", "Apply", "Resume", "ConfirmedRecovery").contains(args[0])) {
            return maintenance(args);
        }
        String stage = "INPUT";
        try {
            if (args.length != 5 || !"Inspect".equals(args[0]) || !args[4].matches("[0-9A-F]{64}")) {
                throw new IllegalArgumentException();
            }
            Path packageDirectory = TenantFieldInstallPackage.local(Path.of(args[1]));
            var installPackage = TenantFieldInstallPackage.read(packageDirectory, args[2]);
            Path output = output(Path.of(args[3]));
            stage = "AUTHENTICATION";
            String password = System.getenv("MYSQL_PWD");
            if (password == null || password.isEmpty()) throw new IllegalStateException();
            Properties properties = new Properties();
            properties.setProperty("user", "root");
            properties.setProperty("password", password);
            properties.setProperty("connectTimeout", "5000");
            properties.setProperty("socketTimeout", "30000");
            TenantFieldInstallInspector.Inspection inspection;
            stage = "INSPECTION";
            try (var connection = DriverManager.getConnection(TenantFieldInstallInspector.JDBC_URL, properties)) {
                properties.clear();
                connection.setReadOnly(true);
                inspection = TenantFieldInstallInspector.inspect(connection, installPackage);
            } finally {
                properties.clear();
                password = null;
            }
            stage = "OUTPUT";
            TenantFieldInstallPackage.read(packageDirectory, args[2]);
            output = output(output);
            Files.createDirectory(output);
            byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(new Result(1, true,
                args[4], packageDirectory.toString(), inspection));
            Files.write(output.resolve("inspect-plan.json"), bytes,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            System.out.println("TENANT_FIELD_INSPECT_OK");
            return 0;
        } catch (Exception failure) {
            // 驱动异常可能含认证内容，只公开枚举检查类别及标准状态／整数码。
            String diagnostic = "TENANT_FIELD_INSPECT_FAILED stage=" + stage
                + " reason=" + TenantFieldInstallInspector.refusalReason(failure);
            if (failure instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.matches("[0-9A-Z]{5}")) diagnostic += " sqlState=" + state;
                diagnostic += " vendorCode=" + sql.getErrorCode();
            }
            System.err.println(diagnostic);
            return 1;
        } catch (LinkageError unavailable) {
            System.err.println("TENANT_FIELD_INSPECT_FAILED stage=" + stage + " reason=DEPENDENCY_FAILURE");
            return 1;
        }
    }

    private static int maintenance(String[] args) {
        String stage = "INPUT";
        try {
            boolean finalize = "Finalize".equals(args[0]);
            boolean controlledFailure = "Apply".equals(args[0]) && args.length == 10;
            if ((args.length != (finalize ? 14 : 9) && !controlledFailure) || !args[4].matches("[A-F0-9]{64}")
                    || (controlledFailure && !Set.of("true", "false").contains(args[9]))) throw new IllegalArgumentException();
            controlledFailure = controlledFailure && Boolean.parseBoolean(args[9]);
            Path packageDirectory = TenantFieldInstallPackage.local(Path.of(args[1]));
            var installPackage = TenantFieldInstallPackage.read(packageDirectory, args[2]);
            Path directory = finalize || "Apply".equals(args[0]) ? output(Path.of(args[3]))
                : TenantFieldInstallPackage.local(Path.of(args[3]));
            Finalized plan;
            if (finalize) {
                if (!Set.of("true", "false").contains(args[13]) || args[9].isBlank()
                        || args[9].contains("\n") || args[9].contains("\r")) throw new IllegalArgumentException();
                byte[] original = checkedBytes(Path.of(args[5]), args[6]);
                var inspected = JSON.readValue(original, Result.class);
                var runBinding = JSON.readTree(checkedBytes(Path.of(args[7]), args[8]));
                requireRunBinding(runBinding, "Inspect", args[6], args[4], args[2]);
                if (inspected.formatVersion() != 1 || !inspected.readOnly()
                        || !args[4].equals(inspected.declaredToolBindingSha256())
                        || !packageDirectory.toString().equals(inspected.packageDirectory())
                        || !flag(runBinding, "connectionClosedBeforeOutput", true)) throw new IllegalArgumentException();
                var gates = new TenantFieldInstallExecutor.Gates(args[6], args[4], args[10], args[11], args[12], Boolean.parseBoolean(args[13]));
                plan = new Finalized(1, packageDirectory.toString(), args[8], args[9], gates, inspected.inspection(), Map.of());
            } else {
                plan = JSON.readValue(checkedBytes(Path.of(args[5]), args[6]), Finalized.class);
                if (plan.formatVersion() != 1 || !args[4].equals(plan.gates().toolSha256())
                        || !packageDirectory.toString().equals(plan.packageDirectory())
                        || !plan.keptTables().keySet().equals(Set.copyOf(plan.inspection().keepTables()))) throw new IllegalArgumentException();
                for (var kept : plan.keptTables().values()) {
                    if (!kept.structureSha256().matches("[A-F0-9]{64}") || !kept.checksum().matches("[0-9]{1,20}")) throw new IllegalArgumentException();
                }
                var completed = JSON.readTree(checkedBytes(Path.of(args[7]), args[8]));
                requireRunBinding(completed, "Finalize", args[6], args[4], args[2]);
                if (!text(completed, "backupReceiptSha256", plan.gates().backupReceiptSha256())
                        || !text(completed, "originalKeepSha256", plan.gates().keepSha256())) throw new IllegalArgumentException();
            }
            if (controlledFailure && plan.inspection().tenants().stream().noneMatch(tenant -> tenant.fieldState().equals("ABSENT"))) throw new IllegalArgumentException();
            stage = "AUTHENTICATION";
            Properties properties = new Properties();
            String password = System.getenv("MYSQL_PWD");
            if (password == null || password.isEmpty()) throw new IllegalStateException();
            properties.setProperty("user", "root"); properties.setProperty("password", password);
            properties.setProperty("connectTimeout", "5000"); properties.setProperty("socketTimeout", "30000");
            properties.setProperty("autoReconnect", "false");
            stage = finalize ? "FINALIZE" : "EXECUTION";
            try (var connection = DriverManager.getConnection(TenantFieldInstallInspector.JDBC_URL, properties)) {
                properties.clear();
                if (finalize) {
                    connection.setReadOnly(true);
                    var observed = TenantFieldInstallInspector.inspect(connection, installPackage);
                    var normalized = new TenantFieldInstallInspector.Inspection(observed.formatVersion(), observed.packageManifestSha256(),
                        observed.database(), plan.inspection().connectionId(), observed.originalInventory(), observed.keepTables(),
                        observed.unavailablePublicTables(), observed.tenants());
                    if (observed.connectionId() == plan.inspection().connectionId() || !normalized.equals(plan.inspection())) throw new IllegalStateException();
                    var kept = TenantFieldInstallInspector.keep(connection, plan.inspection().keepTables());
                    if (!kept.equals(TenantFieldInstallInspector.keep(connection, plan.inspection().keepTables()))) throw new IllegalStateException();
                    plan = new Finalized(1, plan.packageDirectory(), plan.inspectRunBindingSha256(), plan.backupReceiptPath(),
                        plan.gates(), plan.inspection(), kept);
                } else {
                    var fixedPlan = plan;
                    boolean injectFailure = controlledFailure;
                    var mode = switch (args[0]) {
                        case "Apply" -> TenantFieldInstallExecutor.Mode.APPLY;
                        case "Resume" -> TenantFieldInstallExecutor.Mode.RESUME;
                        case "ConfirmedRecovery" -> TenantFieldInstallExecutor.Mode.CONFIRMED_RECOVERY;
                        default -> throw new IllegalArgumentException();
                    };
                    TenantFieldInstallExecutor.execute(connection, installPackage, plan.inspection(), plan.gates(), directory, mode, () -> {
                        if (!fixedPlan.keptTables().equals(TenantFieldInstallInspector.keep(connection, fixedPlan.inspection().keepTables()))) {
                            throw new SQLException("FIELD_KEEP_CHANGED", "FMS01", 0);
                        }
                        if (injectFailure && Files.exists(directory.resolve("event-000001.json"))) {
                            var created = JSON.readTree(Files.readAllBytes(directory.resolve("event-000001.json")));
                            if (text(created, "step", "CREATED")) controlledDdlFailure(connection, directory, fixedPlan, created);
                        }
                    });
                }
            } finally { properties.clear(); password = null; }
            TenantFieldInstallPackage.read(packageDirectory, args[2]);
            if (finalize) {
                Files.createDirectory(output(directory));
                Files.write(directory.resolve("finalized-plan.json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(plan),
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            }
            System.out.println("TENANT_FIELD_" + args[0].toUpperCase(java.util.Locale.ROOT) + "_OK");
            return 0;
        } catch (Exception failure) {
            System.err.println("TENANT_FIELD_MAINTENANCE_FAILED stage=" + stage + " reason=COMMAND_FAILURE");
            return 1;
        } catch (LinkageError unavailable) {
            System.err.println("TENANT_FIELD_MAINTENANCE_FAILED stage=" + stage + " reason=DEPENDENCY_FAILURE");
            return 1;
        }
    }

    private static byte[] checkedBytes(Path path, String expected) throws Exception {
        if (!expected.matches("[A-F0-9]{64}")) throw new IllegalArgumentException();
        path = TenantFieldInstallPackage.local(path);
        if ((!path.startsWith(ROOT.resolve("tests/tmp")) && !path.startsWith(ROOT.resolve("docs-dev/runtime/test/field-installs")))
                || !Set.of("inspect-plan.json", "inspect-run-binding.json", "finalized-plan.json", "finalize-run-binding.json").contains(path.getFileName().toString())) throw new IllegalArgumentException();
        byte[] bytes = Files.readAllBytes(path);
        if (!expected.equals(TenantFieldInstallPackage.sha256(bytes))) throw new IllegalArgumentException();
        return bytes;
    }

    private static void requireRunBinding(JsonNode value, String operation, String planSha, String toolSha, String packageSha) {
        if (!value.isObject() || !value.path("formatVersion").isInt() || value.path("formatVersion").intValue() != 1
                || !text(value, "operation", operation) || !text(value, "planSha256", planSha)
                || !text(value, "toolSha256", toolSha) || !text(value, "packageSha256", packageSha)
                || !value.path("processExit").isInt() || value.path("processExit").intValue() != 0
                || !value.path("powershell").isTextual() || !value.path("powershell").textValue().startsWith("5.1.")
                || !flag(value, "connectionClosedBeforeReceipt", true) || !flag(value, "privateDirectoryRemoved", true)
                || !flag(value, "realCredentialValueWritten", false)) throw new IllegalArgumentException();
    }
    private static boolean text(JsonNode value, String name, String expected) {
        return value.path(name).isTextual() && expected.equals(value.path(name).textValue());
    }
    private static boolean flag(JsonNode value, String name, boolean expected) {
        return value.path(name).isBoolean() && value.path(name).booleanValue() == expected;
    }

    /** 仅固定finance_test维护入口可达：在真实创建已确认后触发无目标的DDL语法错误。 */
    private static void controlledDdlFailure(java.sql.Connection connection, Path journal, Finalized plan, JsonNode created) throws Exception {
        String sql = "CREATE TABLE";
        try (var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        } catch (SQLException failure) {
            String state = failure.getSQLState();
            boolean safeState = state != null && state.matches("[0-9A-Z]{5}");
            var result = Map.of("formatVersion", 1, "controlledFailureRequested", true,
                "inspectPlanSha256", plan.gates().inspectPlanSha256(), "toolSha256", plan.gates().toolSha256(),
                "connectionId", created.path("connectionId").longValue(), "sqlSha256", TenantFieldInstallPackage.sha256(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                "sqlState", safeState ? state : "UNAVAILABLE", "vendorCode", failure.getErrorCode(),
                "expectedFailureObserved", safeState && state.equals("42000") && failure.getErrorCode() == 1064);
            Files.write(TenantFieldInstallPackage.local(journal.resolveSibling(journal.getFileName() + ".controlled-ddl-failure.json")),
                JSON.writeValueAsBytes(result), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            throw failure;
        }
        throw new IllegalStateException("CONTROLLED_DDL_FAILURE_NOT_OBSERVED");
    }

    private static Path output(Path value) throws Exception {
        Path path = TenantFieldInstallPackage.local(value);
        if ((!path.startsWith(ROOT.resolve("tests/tmp"))
                && !path.startsWith(ROOT.resolve("docs-dev/runtime/test/field-installs")))
            || Files.exists(path) || !Files.isDirectory(path.getParent())) throw new IllegalArgumentException();
        return path;
    }
}
