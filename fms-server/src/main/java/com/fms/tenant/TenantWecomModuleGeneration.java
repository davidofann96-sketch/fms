package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import java.math.BigInteger;
import java.util.Objects;
import org.springframework.http.HttpStatus;

/** 普通配置中的企微启用代际；不是身份或模块授权证明。 */
public final class TenantWecomModuleGeneration {
    static final String KEY = "wecom_module_generation";
    private TenantWecomModuleGeneration() {}

    /** 仅由持有配置行排他锁的原写入口调用；请求中的内部代际永不作为来源。 */
    static String forLockedUpdate(String lockedJson, String requestedJson) {
        var locked = TenantQuerySourceReader.readRoot(lockedJson);
        var requested = (ObjectNode) TenantQuerySourceReader.readRoot(requestedJson);
        JsonNode before = wecom(locked), after = wecom(requested);
        JsonNode oldGeneration = locked.get(KEY);
        BigInteger generation = positive(oldGeneration);
        if (!Objects.equals(before, after)) {
            if (after == null || !after.isBoolean()) throw unavailable();
            if (after.booleanValue()) {
                // 开启必须从已知关闭与合法代际推进，不能给旧未知配置补造历史。
                if (before == null || !before.isBoolean() || generation == null) throw unavailable();
                var modules = TenantQuerySourceReader.readModules(requested.get("modules"));
                if (modules.state() != TenantQueryModels.SourceState.KNOWN) throw unavailable();
            }
            if (before != null && before.isBoolean() && generation != null) {
                oldGeneration = requested.textNode(generation.add(BigInteger.ONE).toString());
            }
        }
        if (oldGeneration == null) requested.remove(KEY);
        else requested.set(KEY, oldGeneration.deepCopy());
        return requested.toString();
    }

    /** 来源必须由调用方在当前主事务中读取；未知代际不能签发扫码资格。 */
    public static String requireCurrent(String configJson) {
        var root = TenantQuerySourceReader.readRoot(configJson);
        var modules = TenantQuerySourceReader.readModules(root.get("modules"));
        if (modules.state() != TenantQueryModels.SourceState.KNOWN || positive(root.get(KEY)) == null) throw unavailable();
        return root.get(KEY).textValue();
    }

    /** 当前主连接读回后的普通事实；不包含容量/折旧配置，也不是授权能力。 */
    public static ModuleFacts readModuleFacts(String configJson) {
        var root = TenantQuerySourceReader.readRoot(configJson);
        var modules = TenantQuerySourceReader.readModules(root.get("modules"));
        if (modules.state() != TenantQueryModels.SourceState.KNOWN) throw unavailable();
        if (!Boolean.TRUE.equals(modules.value().modules().get(TenantQueryModels.ModuleCode.wecom))) {
            return new ModuleFacts(false, null);
        }
        if (positive(root.get(KEY)) == null
            || TenantQuerySourceReader.readRevision(root.get("config_revision")).state() != TenantQueryModels.SourceState.KNOWN) {
            throw unavailable();
        }
        return new ModuleFacts(true, root.get(KEY).textValue());
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public record ModuleFacts(boolean enabled, String generation) {
        @Override public String toString() { return "ModuleFacts[内部企微模块事实]"; }
    }

    private static JsonNode wecom(JsonNode root) {
        var modules = root.get("modules");
        return modules != null && modules.isObject() ? modules.get("wecom") : null;
    }

    private static BigInteger positive(JsonNode value) {
        return value != null && value.isTextual() && value.textValue().matches("[1-9][0-9]*")
            ? new BigInteger(value.textValue()) : null;
    }

    private static BusinessException unavailable() {
        return new BusinessException(1090, "企业模块配置暂不可核，请稍后重试", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
