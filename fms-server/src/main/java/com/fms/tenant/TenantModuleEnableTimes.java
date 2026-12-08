package com.fms.tenant;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

/** 只记录本次已知开启事实，旧时刻不是可重造的默认值。 */
final class TenantModuleEnableTimes {
    private TenantModuleEnableTimes() {}

    static Map<String, String> initial(Map<String, Boolean> modules, LocalDateTime createdAt) {
        var result = new LinkedHashMap<String, String>();
        String time = createdAt.atOffset(ZoneOffset.ofHours(8)).toString();
        modules.forEach((key, enabled) -> { if (Boolean.TRUE.equals(enabled)) result.put(key, time); });
        return result;
    }

    static Map<String, Object> merge(Map<String, Object> current, Map<String, Boolean> next, OffsetDateTime now) {
        var result = new LinkedHashMap<String, Object>();
        Object raw = current.get("moduleEnabledAt");
        if (raw != null) {
            if (!(raw instanceof Map<?, ?> map)) throw new IllegalStateException("企业模块开启时刻暂不可核");
            map.forEach((key, value) -> {
                if (!(key instanceof String name)) throw new IllegalStateException("企业模块开启时刻暂不可核");
                result.put(name, value);
            });
        }
        Object old = current.get("modules");
        Map<?, ?> previous = old instanceof Map<?, ?> map ? map : Map.of();
        String time = now.withOffsetSameInstant(ZoneOffset.ofHours(8)).toString();
        next.forEach((key, enabled) -> {
            if (Boolean.FALSE.equals(enabled)) result.remove(key);
            else if (Boolean.TRUE.equals(enabled) && Boolean.FALSE.equals(previous.get(key))) result.put(key, time);
        });
        return result;
    }
}
