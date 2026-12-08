package com.fms.tenant;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Properties;

/** 固定夹具的子进程入口；只能由备份与停写门禁已满足的固定启动器调用。 */
public final class TenantFieldTestBaselineCommand {
    public static void main(String[] args) {
        String stage = "INPUT";
        try {
            if (args.length != 9 || !("Prepare".equals(args[0]) || "ConfirmedRecovery".equals(args[0]))
                || !TenantFieldTestBaseline.PLAN_SHA256.equals(args[2])
                || !("true".equals(args[8]) || "false".equals(args[8]))) throw new IllegalArgumentException();
            var installPackage = TenantFieldInstallPackage.read(Path.of(args[3]), TenantFieldInstallPackage.MANIFEST_SHA256);
            var plan = TenantFieldTestBaseline.read(Path.of(args[1]), installPackage);
            var gates = new TenantFieldTestBaseline.DeclaredGates(args[5], args[6], args[7], Boolean.parseBoolean(args[8]));
            Path output = TenantFieldInstallPackage.local(Path.of(args[4]));
            stage = "AUTHENTICATION";
            String password = System.getenv("MYSQL_PWD");
            if (password == null || password.isEmpty()) throw new IllegalStateException();
            Properties properties = new Properties();
            properties.setProperty("user", "root"); properties.setProperty("password", password);
            properties.setProperty("connectTimeout", "5000"); properties.setProperty("socketTimeout", "30000");
            properties.setProperty("characterEncoding", "UTF-8"); properties.setProperty("autoReconnect", "false");
            boolean recovery = "ConfirmedRecovery".equals(args[0]);
            stage = recovery ? "RECOVERY" : "PREPARATION";
            try (var connection = DriverManager.getConnection(TenantFieldInstallInspector.JDBC_URL, properties)) {
                properties.clear(); password = null;
                if (recovery) TenantFieldTestBaseline.recover(connection, plan, gates, output);
                else TenantFieldTestBaseline.prepare(connection, plan, gates, output);
            } finally { properties.clear(); password = null; }
            System.out.println(recovery ? "TENANT_FIELD_BASELINE_RECOVERY_CORE_OK" : "TENANT_FIELD_BASELINE_CORE_OK");
        } catch (Exception failure) {
            String reason = TenantFieldTestBaseline.refusalReason(failure);
            System.err.println("TENANT_FIELD_BASELINE_FAILED stage=" + stage + " reason=" + reason);
            System.exit(1);
        } catch (LinkageError unavailable) {
            System.err.println("TENANT_FIELD_BASELINE_FAILED stage=" + stage + " reason=DEPENDENCY_FAILURE");
            System.exit(1);
        }
    }
}
