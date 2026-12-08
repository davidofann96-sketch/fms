package com.fms.auxiliary;

/** 锁行使用原始整数标志；未知值必须拒绝，不能先转换为 boolean。 */
record AuxiliaryTypeWriteRow(
    String dimCode,
    String dimName,
    String displayName,
    String category,
    Integer preset,
    Integer enabled,
    Integer groupEnabled,
    Integer groupSupported,
    Integer sortOrder,
    String originalUpdatedAtIso
) { }
