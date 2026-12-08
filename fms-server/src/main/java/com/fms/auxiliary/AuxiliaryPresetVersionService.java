package com.fms.auxiliary;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.LongFunction;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AuxiliaryPresetVersionService {
    private static final ObjectMapper JSON = new ObjectMapper(
        JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern VERSION = Pattern.compile("[1-9][0-9]*");
    private static final List<AuxiliaryTypeRecord> FIXED_TYPES = AuxiliaryTypeRecord.defaults(null);
    private final PlatformIdentityAuthorizationReader identities;
    private final DataSource primary;
    private final SqlSessionTemplate sessions;

    public AuxiliaryPresetVersionService(PlatformIdentityAuthorizationReader identities, DataSource primary,
        SqlSessionTemplate sessions) {
        this.identities = identities;
        this.primary = primary;
        this.sessions = sessions;
    }

    public record Item(String dimCode, String dimName, boolean enabledByDefault, boolean groupSupported,
                       boolean groupEnabledByDefault) {}
    public record Version(String version, List<Item> items) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Version get() {
        identities.requireCurrentAuxiliarySystemAdminActor();
        return current(mapper());
    }

    /** 仅供原01受理事务冻结来源；外部管理入口另行核验平台操作者。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Version currentForInitialization() {
        return current(mapper());
    }

    /** 初始化和重试严格读取受理事务已冻结的版本；缺失或损坏直接失败。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public Version readFrozenVersion(String version) {
        long number = versionNumber(version);
        return readExactVersion(number, mapper()::readDefaults);
    }

    /** 07发布试算在原主事务内重核平台操作者，证据只绑定确切公共维度版本。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public Version readForPlatformRuleTrial(String version) {
        var mapper = mapper();
        identities.requireCurrentVoucherPresetActor();
        // 沿05更新入口先锁基线再读所选版，保证发布依据与本次受锁定义一致。
        return readExactVersion(versionNumber(version), mapper::lockDefaults);
    }

    private static long versionNumber(String version) {
        if (version == null || !VERSION.matcher(version).matches()) throw unavailable();
        try {
            return Long.parseLong(version);
        } catch (NumberFormatException invalid) {
            throw unavailable();
        }
    }

    private static Version readExactVersion(long number, LongFunction<String> defaults) {
        ObjectNode baseline = readDefaults(1, defaults.apply(1));
        return response(number, number == 1 ? baseline : readDefaults(number, defaults.apply(number)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Version update(String dimCode, byte[] body) {
        var actor = identities.requireCurrentAuxiliarySystemAdminActor();
        JsonNode request = readRequest(body);
        if (FIXED_TYPES.stream().noneMatch(type -> type.dimCode().equals(dimCode))) throw badRequest();
        var mapper = mapper();
        ObjectNode baseline = readDefaults(1, mapper.lockBaseline());
        long current = latest(mapper);
        ObjectNode defaults = current == 1 ? baseline : readDefaults(current, mapper.readDefaults(current));
        if (!String.valueOf(current).equals(request.get("expectedVersion").textValue())) {
            throw new BusinessException(52033, "平台预置维度版本已变化，请重新读取", HttpStatus.CONFLICT);
        }
        boolean before = defaults.get(dimCode).booleanValue();
        boolean after = request.get("enabledByDefault").booleanValue();
        if (before == after) return response(current, defaults);
        if (current == Long.MAX_VALUE) throw unavailable();
        long next = current + 1;
        defaults.put(dimCode, after);
        if (mapper.appendVersion(next, defaults.toString()) != 1) throw unavailable();
        if (!List.of(1).equals(mapper.lockAuditGuard())) throw unavailable();
        BigInteger id = mapper.allocateAuditId();
        if (id == null || id.signum() <= 0 || id.bitLength() > 63) throw unavailable();
        var audit = new AuxiliaryPresetVersionMapper.Audit(id.longValueExact(), actor.userId(),
            actor.username().getBytes(StandardCharsets.UTF_8), actor.realName(), actor.clientIp(),
            dimCode.getBytes(StandardCharsets.US_ASCII), auditState(current, dimCode, before),
            auditState(next, dimCode, after));
        if (mapper.appendAudit(audit) != 1) throw unavailable();
        return response(next, defaults);
    }

    private Version current(AuxiliaryPresetVersionMapper mapper) {
        ObjectNode baseline = readDefaults(1, mapper.readDefaults(1));
        long current = latest(mapper);
        return response(current, current == 1 ? baseline : readDefaults(current, mapper.readDefaults(current)));
    }

    private static long latest(AuxiliaryPresetVersionMapper mapper) {
        Long version = mapper.latestVersion();
        if (version == null || version < 1) throw unavailable();
        return version;
    }

    private static JsonNode readRequest(byte[] bytes) {
        if (bytes == null) throw badRequest();
        try {
            JsonNode value = JSON.readTree(bytes);
            if (value == null || !value.isObject() || value.size() != 2
                || !value.path("expectedVersion").isTextual()
                || !VERSION.matcher(value.get("expectedVersion").textValue()).matches()
                || !value.path("enabledByDefault").isBoolean()) throw badRequest();
            return value;
        } catch (IOException invalid) {
            throw badRequest();
        }
    }

    private static ObjectNode readDefaults(long number, String stored) {
        if (stored == null) throw unavailable();
        try {
            JsonNode parsed = JSON.readTree(stored);
            if (!(parsed instanceof ObjectNode object) || object.size() != FIXED_TYPES.size()) throw unavailable();
            for (var type : FIXED_TYPES) {
                JsonNode enabled = object.path(type.dimCode());
                if (!enabled.isBoolean() || number == 1 && !enabled.booleanValue()) throw unavailable();
            }
            return object;
        } catch (JsonProcessingException invalid) {
            throw unavailable();
        }
    }

    private static Version response(long version, ObjectNode defaults) {
        return new Version(String.valueOf(version), FIXED_TYPES.stream().map(type ->
            new Item(type.dimCode(), type.dimName(), defaults.get(type.dimCode()).booleanValue(),
                type.groupSupported(), type.groupEnabled())).toList());
    }

    private static String auditState(long version, String dimCode, boolean enabled) {
        return JSON.createObjectNode().put("version", String.valueOf(version)).put("dimCode", dimCode)
            .put("enabledByDefault", enabled).toString();
    }

    private AuxiliaryPresetVersionMapper mapper() {
        if (!hasPrimaryTransaction(primary, sessions)) throw unavailable();
        return sessions.getMapper(AuxiliaryPresetVersionMapper.class);
    }

    static boolean hasPrimaryTransaction(DataSource primary, SqlSessionTemplate sessions) {
        var env = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        return TransactionSynchronizationManager.isActualTransactionActive()
            && TransactionSynchronizationManager.getResource(primary) instanceof ConnectionHolder holder
            && env != null && env.getDataSource() == primary
            && env.getTransactionFactory() instanceof SpringManagedTransactionFactory
            && sessions.getExecutorType() == ExecutorType.SIMPLE && sessions.getConnection() == holder.getConnection();
    }

    private static BusinessException badRequest() {
        return new BusinessException(4002, "平台预置维度编码或请求字段无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "平台预置维度版本或审计不可用", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
