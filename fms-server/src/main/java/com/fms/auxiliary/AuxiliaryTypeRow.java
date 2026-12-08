package com.fms.auxiliary;

import lombok.Getter;
import lombok.Setter;

/** 企业辅助维度目标行；所属企业由可信路由确定，原时刻保留纳秒文本。 */
@Getter
@Setter
public class AuxiliaryTypeRow {
    private String dimCode;
    private String dimName;
    private String displayName;
    private String category;
    private boolean preset;
    private boolean enabled;
    private boolean groupEnabled;
    private boolean groupSupported;
    private int sortOrder;
    private String originalUpdatedAtIso;
}
