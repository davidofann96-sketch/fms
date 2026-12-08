package com.fms.common.numbering;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** 统一登记业务编号。企业占用表保证企业内唯一、共享流水、永久不重置。 */
public enum BusinessNumberRule {
    VOUCHER("VOUCHER-", 1);

    static {
        Set<String> prefixes = new HashSet<>();
        for (BusinessNumberRule rule : values()) {
            if (!prefixes.add(rule.prefix)) throw new IllegalStateException("业务编号前缀重复");
        }
    }

    private final String prefix;
    private final int formatVersion;

    BusinessNumberRule(String prefix, int formatVersion) {
        this.prefix = prefix;
        this.formatVersion = formatVersion;
    }

    public int formatVersion() {
        return formatVersion;
    }

    public String format(long sequence) {
        if (sequence <= 0) throw new IllegalArgumentException("业务编号流水无效");
        return prefix + String.format(Locale.ROOT, "%019d", sequence);
    }
}
