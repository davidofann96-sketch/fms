package com.fms.fund;

record SettlementMethodPersistenceRow(
    Long id,
    byte[] methodCodeBytes,
    String methodName,
    Integer systemPreset,
    Integer enabled,
    String createdAtText,
    String updatedAtText,
    Long revision
) {
    SettlementMethodPersistenceRow(Long id, byte[] methodCodeBytes, String methodName, Integer systemPreset,
        Integer enabled, String createdAtText, String updatedAtText) {
        this(id, methodCodeBytes, methodName, systemPreset, enabled, createdAtText, updatedAtText, 1L);
    }

    SettlementMethodPersistenceRow {
        methodCodeBytes = FundCodeBytes.copy(methodCodeBytes);
    }

    @Override public byte[] methodCodeBytes() { return FundCodeBytes.copy(methodCodeBytes); }

    SettlementMethodPersistenceRow checked() {
        if ((id != null && id <= 0) || revision == null || revision <= 0
            || !FundCodeBytes.flag(systemPreset) || !FundCodeBytes.flag(enabled)) throw invalid();
        if (methodCodeBytes != null && (methodCodeBytes.length > 256 || FundCodeBytes.decode(methodCodeBytes) == null)) throw invalid();
        FundCodeBytes.text(methodName, 0);
        FundCodeBytes.text(createdAtText, 40);
        FundCodeBytes.text(updatedAtText, 40);
        FundCodeBytes.parseTime(createdAtText);
        FundCodeBytes.parseTime(updatedAtText);
        return this;
    }

    SettlementMethod toMethod(String tenantCode) {
        checked();
        if (id == null || id <= 0) throw invalid();
        return new SettlementMethod(id, tenantCode, decodeMethodCode(methodCodeBytes), methodName,
            systemPreset == 1, enabled == 1, FundCodeBytes.parseTime(createdAtText), FundCodeBytes.parseTime(updatedAtText),
            revision);
    }

    static SettlementMethodPersistenceRow fromMethod(SettlementMethod method) {
        if (method == null) throw invalid();
        return new SettlementMethodPersistenceRow(method.methodId() > 0 ? method.methodId() : null,
            encodeMethodCode(method.methodCode()), method.methodName(), method.systemPreset() ? 1 : 0,
            method.enabled() ? 1 : 0, FundCodeBytes.timeText(method.createdAt()), FundCodeBytes.timeText(method.updatedAt()),
            method.revision()).checked();
    }

    SettlementMethodPersistenceRow withId(long nextId) {
        return new SettlementMethodPersistenceRow(nextId, methodCodeBytes, methodName, systemPreset, enabled,
            createdAtText, updatedAtText, revision).checked();
    }

    static byte[] encodeMethodCode(String value) { return FundCodeBytes.encode(value, 256); }
    static String decodeMethodCode(byte[] value) { return FundCodeBytes.decode(value); }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业结算方式存储事实不符合字节容量或完整性约束");
    }
}
