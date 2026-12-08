package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import java.math.BigInteger;
import org.springframework.http.HttpStatus;

/** 普通配置修订生成；未知旧修订不因一次写入被伪造为有效值。 */
final class TenantConfigurationRevision {
    private static final String KEY = "config_revision";
    private TenantConfigurationRevision() {}

    static String requireExpected(String lockedJson, String expectedRevision) {
        if (expectedRevision == null || !expectedRevision.matches("[1-9][0-9]*")) {
            throw new BusinessException(4001, "预期企业配置修订无效", HttpStatus.BAD_REQUEST);
        }
        var revision = TenantQuerySourceReader.readRevision(TenantQuerySourceReader.readRoot(lockedJson).get(KEY));
        if (revision.state() != TenantQueryModels.SourceState.KNOWN) {
            throw new BusinessException(1090, "企业配置修订暂不可核，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (!revision.value().equals(expectedRevision)) {
            throw new BusinessException(1092, "企业配置已变化，请重新读取后保存", HttpStatus.CONFLICT);
        }
        return revision.value();
    }

    static String forLockedUpdate(String lockedJson, String effectiveJson) {
        var locked = (ObjectNode) TenantQuerySourceReader.readRoot(lockedJson);
        var effective = (ObjectNode) TenantQuerySourceReader.readRoot(effectiveJson);
        var revision = TenantQuerySourceReader.readRevision(locked.get(KEY));
        JsonNode value = locked.get(KEY);
        var before = locked.deepCopy();
        var after = effective.deepCopy();
        before.remove(KEY); before.remove(TenantWecomModuleGeneration.KEY);
        after.remove(KEY); after.remove(TenantWecomModuleGeneration.KEY);
        if (revision.state() == TenantQueryModels.SourceState.KNOWN && !before.equals(after)) {
            value = effective.textNode(new BigInteger(revision.value()).add(BigInteger.ONE).toString());
        }
        if (value == null) effective.remove(KEY); else effective.set(KEY, value.deepCopy());
        return effective.toString();
    }

    /** 仅识别原配置写入实际推进的修订，供同事务审计引用。 */
    static String advancedAuditRevision(JsonNode lockedConfig, JsonNode writtenConfig) {
        var previous = TenantQuerySourceReader.readRevision(lockedConfig.get(KEY));
        var current = TenantQuerySourceReader.readRevision(writtenConfig.get(KEY));
        if (previous.state() != TenantQueryModels.SourceState.KNOWN
            || current.state() != TenantQueryModels.SourceState.KNOWN || previous.value().equals(current.value())) return null;
        if (!new BigInteger(previous.value()).add(BigInteger.ONE).equals(new BigInteger(current.value()))) {
            throw new TenantLifecycleFenceException("企业配置审计修订与原写入不一致");
        }
        return current.value();
    }
}
