package com.fms.wecom;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fms.wecom.WecomConfigurationCommands.Application;
import com.fms.wecom.WecomConfigurationCommands.Purpose;
import com.fms.wecom.WecomConfigurationCommands.Scope;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 配置专用不可变版本；不是配置提交记录。受控目录、专用密钥及真实耐久性须在装配前独立核实。 */
@JsonIgnoreType
final class WecomFileSecretVersions implements WecomConfigurationCommands.SecretVersions, JdbcWecomCurrentApplications.SecretReferences {
    private static final int FORMAT = 0x57535631;
    private static final int RECEIPT = 1, VERSION = 2, MAC_BYTES = 32;
    private final Path root;
    private final Object rootIdentity;
    private final FileTime rootCreated;
    private final KeySource keys;
    private final SecureRandom random;

    WecomFileSecretVersions(Path root, KeySource keys) { this(root, keys, new SecureRandom()); }

    WecomFileSecretVersions(Path root, KeySource keys, SecureRandom random) {
        try {
            this.root = root.toAbsolutePath().normalize();
            this.keys = Objects.requireNonNull(keys); this.random = Objects.requireNonNull(random);
            checkDirectories();
            var attributes = Files.readAttributes(this.root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            this.rootIdentity = attributes.fileKey(); this.rootCreated = attributes.creationTime();
        } catch (IOException | RuntimeException invalid) { throw unavailable(); }
    }

    @Override public String prepareReplacement(Scope scope, Application application, WecomConfigurationValues values,
                                               String operation, Purpose purpose, String material) {
        byte[] plain = null, encrypted = null;
        var preparation = new Preparation();
        try {
            outsideTransaction();
            var owner = WecomSecretVersionBinding.configuration(scope, application, values, purpose);
            operation(operation);
            require(material != null && !material.isEmpty() && StandardCharsets.UTF_8.newEncoder().canEncode(material));
            String keyId = keys.currentId(); keyId(keyId);
            SecretKey encryption = keys.encryption(keyId), integrity = keys.integrity(keyId);
            require(encryption != null && "AES".equals(encryption.getAlgorithm()) && keys.encryptionAvailable(keyId));
            mac(integrity);
            byte[] nonce = new byte[12]; random.nextBytes(nonce);
            String reference = "wsv1_" + HexFormat.of().formatHex(nonce);
            var receipt = header(RECEIPT, owner, keyId, operation, nonce, 0);
            try (var channel = create(receiptPath(operation, purpose), preparation)) {
                preparation.pending = true;
                write(channel, receipt, new byte[0], integrity);
            }
            verified(receiptPath(operation, purpose), RECEIPT, owner, reference);
            preparation.pending = false;
            // 占位成功后才加密；同一密钥域内旧文件和失败占位均不得删除后重用 nonce。
            try (var channel = create(versionPath(reference), preparation)) {
                plain = material.getBytes(StandardCharsets.UTF_8);
                var version = header(VERSION, owner, keyId, operation, nonce, Math.addExact((long) plain.length, 16));
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, encryption, new GCMParameterSpec(128, nonce));
                cipher.updateAAD(version);
                encrypted = cipher.doFinal(plain);
                preparation.pending = true;
                write(channel, version, encrypted, integrity);
            }
            Header confirmed = authenticatedPreparation(owner, reference);
            preparation.pending = false;
            require(keys.encryptionAvailable(confirmed.keyId()));
            return reference;
        } catch (IOException | GeneralSecurityException | RuntimeException failure) {
            throw new WecomConfigurationCommands.PreparationFailure(preparation.pending);
        }
        finally { clear(plain); clear(encrypted); }
    }

    @Override public boolean available(Scope scope, Application application, WecomConfigurationValues values, Purpose purpose, String reference) {
        try { return available(WecomSecretVersionBinding.configuration(scope, application, values, purpose), reference); }
        catch (RuntimeException invalid) { return false; }
    }

    @Override public boolean available(JdbcWecomCurrentApplications.RegisteredEntry entry, String corpId, String agentId, String reference) {
        try { return available(WecomSecretVersionBinding.currentApplication(entry, corpId, agentId), reference); }
        catch (RuntimeException invalid) { return false; }
    }

    private boolean available(WecomSecretVersionBinding owner, String reference) {
        try {
            Header version = authenticatedPreparation(owner, reference);
            return keys.encryptionAvailable(version.keyId());
        } catch (IOException | GeneralSecurityException | RuntimeException invalid) { return false; }
    }

    private Header authenticatedPreparation(WecomSecretVersionBinding owner, String reference) throws IOException, GeneralSecurityException {
        Header version = verified(versionPath(reference), VERSION, owner, reference);
        Header receipt = verified(receiptPath(version.operation(), owner.purpose()), RECEIPT, owner, reference);
        require(version.samePreparation(receipt));
        return version;
    }

    /** 仅供锁外已授权协议消费者使用，回调结束即清除临时材料；不能经 metadata 或 HTTP 返回。 */
    <T> T use(Scope scope, Application application, WecomConfigurationValues values, Purpose purpose, String reference, Function<char[], T> consumer) {
        try { return use(WecomSecretVersionBinding.configuration(scope, application, values, purpose), reference, consumer); }
        catch (RuntimeException invalid) { throw unavailable(); }
    }

    /** 只消费本次已提交扫码记录的固定应用引用，不借配置权限或重读最新引用。 */
    <T> T useForExchange(WecomLoginAttempts.ExchangeClaim claim, Function<char[], T> consumer) {
        try {
            outsideTransaction(); require(claim != null && consumer != null);
            var application = claim.beginExchange();
            var owner = WecomSecretVersionBinding.currentApplication(application.entry(), application.corpId(), application.agentId());
            return use(owner, application.secretReference(), material -> {
                claim.assertExchangeCurrent();
                return consumer.apply(material);
            });
        } catch (RuntimeException invalid) { throw new IllegalStateException("本次扫码尝试不可用，请重新发起"); }
    }

    /** 只读取原尝试已冻结的首次企业验证码版本；调用方必须持有已提交的限定预留。 */
    <T> T useForFirstVerification(WecomManualReview.Reservation reservation, Function<char[], T> consumer) {
        try {
            outsideTransaction(); require(reservation != null && consumer != null);
            var snapshot = reservation.snapshot();
            require(snapshot.firstScanMode() == WecomFirstScanMode.manual_review
                && snapshot.verifyMode() == WecomVerifyMode.enterprise_code && snapshot.verificationReference() != null);
            String corpId = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(snapshot.corpId())).toString();
            String agentId = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(snapshot.agentId())).toString();
            var owner = new WecomSecretVersionBinding(Long.toString(snapshot.tenantId()), snapshot.tenantCode(),
                snapshot.registeredApplicationReference(), corpId, agentId, Purpose.FIRST_VERIFICATION);
            return use(owner, snapshot.verificationReference(), consumer);
        } catch (java.nio.charset.CharacterCodingException | RuntimeException invalid) {
            throw new IllegalStateException("本次扫码尝试不可用，请重新发起");
        }
    }

    private <T> T use(WecomSecretVersionBinding owner, String reference, Function<char[], T> consumer) {
        byte[] encrypted = null, plain = null; char[] material = null;
        try {
            outsideTransaction();
            require(available(owner, reference));
            try (var channel = open(versionPath(reference))) {
                Header version = authenticate(channel, VERSION, owner, reference);
                require(version.length() <= Integer.MAX_VALUE);
                channel.position(version.bytes().length);
                encrypted = new byte[(int) version.length()]; read(channel, ByteBuffer.wrap(encrypted));
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, keys.encryption(version.keyId()), new GCMParameterSpec(128, version.nonce()));
                cipher.updateAAD(version.bytes()); plain = cipher.doFinal(encrypted);
                var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain));
                material = new char[decoded.remaining()]; decoded.get(material);
                if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
                outsideTransaction(); return consumer.apply(material);
            }
        } catch (IOException | GeneralSecurityException | RuntimeException invalid) { throw unavailable(); }
        finally { clear(encrypted); clear(plain); if (material != null) Arrays.fill(material, '\0'); }
    }

    private Header verified(Path path, int kind, WecomSecretVersionBinding owner, String reference) throws IOException, GeneralSecurityException {
        try (var channel = open(path)) { return authenticate(channel, kind, owner, reference); }
    }

    private Header authenticate(FileChannel channel, int kind, WecomSecretVersionBinding owner, String reference) throws IOException, GeneralSecurityException {
        byte[] expectedNonce = nonce(reference);
        long size = channel.size(); require(size >= 4 + 1 + 1 + 1 + 36 + 12 + 6 * 4 + 8 + MAC_BYTES);
        var input = new DataInputStream(Channels.newInputStream(channel));
        require(input.readInt() == FORMAT && input.readUnsignedByte() == kind);
        int keyLength = input.readUnsignedByte(); require(keyLength >= 1 && keyLength <= 64);
        byte[] keyBytes = input.readNBytes(keyLength); require(keyBytes.length == keyLength);
        String keyId = new String(keyBytes, StandardCharsets.US_ASCII); keyId(keyId);
        byte[] operationBytes = input.readNBytes(36); require(operationBytes.length == 36);
        String operation = new String(operationBytes, StandardCharsets.US_ASCII); operation(operation);
        byte[] nonce = input.readNBytes(12); require(MessageDigest.isEqual(nonce, expectedNonce));
        for (String value : fields(owner)) {
            byte[] expected = value.getBytes(StandardCharsets.UTF_8);
            require(input.readInt() == expected.length);
            // 只按已知归属长度比较；未知文件长度不能驱动数组分配。
            byte[] buffer = new byte[Math.min(expected.length, 4096)];
            for (int offset = 0; offset < expected.length;) {
                int count = Math.min(buffer.length, expected.length - offset); input.readFully(buffer, 0, count);
                for (int i = 0; i < count; i++) require(buffer[i] == expected[offset + i]); offset += count;
            }
        }
        long length = input.readLong();
        byte[] header = header(kind, owner, keyId, operation, nonce, length);
        require(channel.position() == header.length && (kind == RECEIPT ? length == 0 : length > 16));
        require(length == size - header.length - MAC_BYTES);
        Mac mac = mac(keys.integrity(keyId)); channel.position(0);
        ByteBuffer buffer = ByteBuffer.allocate(8192);
        for (long remaining = size - MAC_BYTES; remaining > 0;) {
            buffer.clear(); buffer.limit((int) Math.min(buffer.capacity(), remaining));
            int count = channel.read(buffer); require(count > 0); remaining -= count; buffer.flip(); mac.update(buffer);
        }
        byte[] tag = new byte[MAC_BYTES]; read(channel, ByteBuffer.wrap(tag));
        require(channel.size() == size && MessageDigest.isEqual(mac.doFinal(), tag));
        return new Header(keyId, operation, nonce, length, header);
    }

    private static byte[] header(int kind, WecomSecretVersionBinding owner, String keyId, String operation, byte[] nonce, long length) throws IOException {
        var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
        out.writeInt(FORMAT); out.writeByte(kind); out.writeByte(keyId.length()); out.write(keyId.getBytes(StandardCharsets.US_ASCII));
        out.write(operation.getBytes(StandardCharsets.US_ASCII)); out.write(nonce);
        for (String field : fields(owner)) { byte[] value = field.getBytes(StandardCharsets.UTF_8); out.writeInt(value.length); out.write(value); }
        out.writeLong(length); out.flush(); return bytes.toByteArray();
    }

    private static String[] fields(WecomSecretVersionBinding owner) {
        return new String[] {owner.tenantId(), owner.tenantCode(), owner.applicationReference(), owner.corpId(), owner.agentId(), owner.purpose().name()};
    }

    private static void write(FileChannel channel, byte[] header, byte[] payload, SecretKey integrity) throws IOException, GeneralSecurityException {
        Mac mac = mac(integrity); mac.update(header); mac.update(payload);
        write(channel, ByteBuffer.wrap(header)); write(channel, ByteBuffer.wrap(payload)); write(channel, ByteBuffer.wrap(mac.doFinal()));
        channel.force(true);
    }

    private FileChannel create(Path path, Preparation preparation) throws IOException {
        checkRoot();
        preparation.pending = true;
        try {
            FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            preparation.pending = false; // 本次空占位已确认；加密前失败不会留下半份版本。
            return channel;
        } catch (FileAlreadyExistsException rejected) { preparation.pending = false; throw rejected; }
    }

    private static final class Preparation { boolean pending; }

    private FileChannel open(Path path) throws IOException {
        checkRoot();
        require(Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isRegularFile());
        return FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    private void checkRoot() throws IOException {
        checkDirectories();
        var attributes = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        // Windows 的 fileKey 可缺失；创建时间仅辅助检测，不能替代受控目录禁止外部写入的装配条件。
        require((rootIdentity == null || Objects.equals(rootIdentity, attributes.fileKey())) && rootCreated.equals(attributes.creationTime()));
    }

    private void checkDirectories() throws IOException {
        for (Path directory = root; directory != null; directory = directory.getParent()) {
            var attributes = Files.readAttributes(directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            require(attributes.isDirectory() && !attributes.isSymbolicLink() && !attributes.isOther());
        }
        require(root.equals(root.toRealPath()));
    }

    private Path versionPath(String reference) { nonce(reference); return root.resolve(reference + ".version"); }
    private Path receiptPath(String operation, Purpose purpose) { operation(operation); require(purpose != null); return root.resolve(operation + "-" + purpose.name() + ".receipt"); }
    private static byte[] nonce(String reference) { require(reference != null && reference.matches("wsv1_[0-9a-f]{24}")); return HexFormat.of().parseHex(reference.substring(5)); }
    private static void operation(String operation) { require(operation != null && operation.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") && UUID.fromString(operation).toString().equals(operation)); }
    private static void keyId(String keyId) { require(keyId != null && keyId.matches("[A-Za-z0-9_-]{1,64}")); }
    private static Mac mac(SecretKey key) throws GeneralSecurityException { require(key != null && "HmacSHA256".equals(key.getAlgorithm())); Mac mac = Mac.getInstance("HmacSHA256"); mac.init(key); return mac; }
    private static void read(FileChannel channel, ByteBuffer buffer) throws IOException { while (buffer.hasRemaining()) require(channel.read(buffer) > 0); }
    private static void write(FileChannel channel, ByteBuffer buffer) throws IOException { while (buffer.hasRemaining()) require(channel.write(buffer) > 0); }
    private static void clear(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    private static void outsideTransaction() { require(!TransactionSynchronizationManager.isActualTransactionActive() && !TransactionSynchronizationManager.isSynchronizationActive()); }
    private static void require(boolean valid) { if (!valid) throw unavailable(); }
    private static IllegalStateException unavailable() { return new IllegalStateException("企微秘密版本不可用，准备结果须核实"); }
    @Override public String toString() { return "WecomFileSecretVersions[受控秘密存储]"; }

    /** 本地已核的专用AES-256/独立HMAC映射；含实际能力与原keyId恢复校验，metadata不得取AES句柄或远程加载。 */
    interface KeySource {
        String currentId();
        SecretKey encryption(String keyId);
        SecretKey integrity(String keyId);
        boolean encryptionAvailable(String keyId);
    }

    private record Header(String keyId, String operation, byte[] nonce, long length, byte[] bytes) {
        boolean samePreparation(Header other) { return keyId.equals(other.keyId) && operation.equals(other.operation) && MessageDigest.isEqual(nonce, other.nonce); }
    }
}
