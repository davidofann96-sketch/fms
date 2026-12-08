import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.flywaydb.core.internal.resolver.ChecksumCalculator;
import org.flywaydb.core.internal.resource.StringResource;

/** 固定公共迁移文本的字节摘要及Flyway 10.10原生校验和；不解析或执行SQL。 */
public final class PublicMigrationChecksum {
    private static final Set<String> SOURCES = Set.of(
        "V1_10_0__tenant_lifecycle_controls.sql",
        "V1_11_0__platform_identity_audit.sql",
        "V1_12_0__system_print_templates.sql",
        "V1_13_0__tenant_creation_command_snapshot.sql",
        "V1_14_0__wecom_login_attempt.sql",
        "V1_15_0__identity_qualification.sql",
        "V1_16_0__wecom_login_session.sql",
        "V1_17_0__platform_audit_source_identity.sql",
        "V1_18_0__platform_business_audit_event.sql",
        "V1_19_0__platform_audit_archive.sql",
        "V1_1_0__tenant_registry.sql",
        "V1_20_0__global_login_identity.sql",
        "V1_21_0__password_login_session.sql",
        "V1_22_0__public_login_challenge.sql",
        "V1_23_0__identity_notice_reliable_delivery.sql",
        "V1_24_0__identity_password_history.sql",
        "V1_25_0__wecom_session_source_snapshot.sql",
        "V1_26_0__global_login_identity_coverage.sql",
        "V1_27_0__cross_authorization_revision.sql",
        "V1_28_0__identity_notice_channel_preference.sql",
        "V1_29_0__identity_password_recovery.sql",
        "V1_2_0__tenant_directory_boundary.sql",
        "V1_30_0__wecom_recovery_attempt.sql",
        "V1_31_0__wecom_recovery_source_user.sql",
        "V1_32_0__cross_authorization_legacy_source.sql",
        "V1_33_0__platform_login_lock_revision.sql",
        "V1_34_0__system_auxiliary_type_preset_version.sql",
        "V1_35_0__platform_print_template_versions.sql",
        "V1_36_0__shared_auxiliary_preset_records.sql",
        "V1_3_0__tenant_creation_reservation.sql",
        "V1_4_0__system_accounting_subject_template.sql",
        "V1_5_0__system_report_templates.sql",
        "V1_6_0__identity_notifications.sql",
        "V1_7_0__cross_tenant_relationships.sql",
        "V1_8_0__public_identity.sql",
        "V1_9_0__tenant_archive_confirmation.sql");

    private static byte[] readSnapshot(Path file) throws Exception {
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return input.readAllBytes();
        }
    }

    public static void main(String[] args) {
        try {
            if (args.length == 0) throw new IllegalArgumentException();
            Path source = Path.of(System.getProperty("jdk.launcher.sourcefile")).toRealPath();
            Path root = source.getParent().getParent().getParent();
            if (!source.equals(root.resolve("scripts/java/PublicMigrationChecksum.java").toRealPath()))
                throw new IllegalArgumentException();
            List<Path> paths = new ArrayList<>();
            Set<Path> unique = new HashSet<>();
            for (String argument : args) {
                Path requested = Path.of(argument).toAbsolutePath().normalize();
                if (!requested.startsWith(root) || !SOURCES.contains(requested.getFileName().toString()))
                    throw new IllegalArgumentException();
                if (Files.isSymbolicLink(requested)) throw new IllegalArgumentException();
                Path file = requested.toRealPath();
                if (!requested.equals(file) || !file.startsWith(root) || !SOURCES.contains(file.getFileName().toString())
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !unique.add(file))
                    throw new IllegalArgumentException();
                String relative = root.relativize(file).toString();
                if (relative.chars().anyMatch(c -> c < 32 || c == 127)) throw new IllegalArgumentException();
                paths.add(file);
            }
            List<String> output = new ArrayList<>();
            for (Path file : paths) {
                byte[] bytes = readSnapshot(file);
                String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
                int checksum = ChecksumCalculator.calculate(new StringResource(text));
                String sha256 = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                if (!Arrays.equals(bytes, readSnapshot(file))) throw new IllegalStateException();
                output.add(root.relativize(file).toString().replace('\\', '/') + "\t" + sha256 + "\t" + checksum);
            }
            // 整批成功才输出，不能把前半批摘要当成完整冻结依据。
            System.out.println(String.join(System.lineSeparator(), output));
        } catch (Exception | LinkageError failure) {
            System.err.println("PUBLIC_MIGRATION_CHECKSUM_FAILED");
            System.exit(1);
        }
    }
}
