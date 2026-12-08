package com.fms.auth;

/** 正式字段权限稳定标识；不以枚举序号持久化。 */
public enum FieldAccessLevel {
    HIDDEN(0), MASKED(1), READ(2), EDIT(3);

    private final int priority;

    FieldAccessLevel(int priority) {
        this.priority = priority;
    }

    public static FieldAccessLevel parse(String value) {
        if (value == null) throw new IllegalArgumentException("字段权限级别无效");
        return switch (value) {
            case "HIDDEN" -> HIDDEN;
            case "MASKED" -> MASKED;
            case "READ" -> READ;
            case "EDIT" -> EDIT;
            default -> throw new IllegalArgumentException("字段权限级别无效");
        };
    }

    public FieldAccessLevel maximum(FieldAccessLevel other) {
        if (other == null) throw new IllegalArgumentException("字段权限级别缺失");
        return priority >= other.priority ? this : other;
    }

    public FieldAccessLevel minimum(FieldAccessLevel other) {
        return maximum(other) == this ? other : this;
    }

    public boolean canReadPlain() { return this == READ || this == EDIT; }

    public boolean canEdit() { return this == EDIT; }
}
