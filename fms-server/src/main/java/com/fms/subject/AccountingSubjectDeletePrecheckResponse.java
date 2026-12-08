package com.fms.subject;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.ALWAYS)
public record AccountingSubjectDeletePrecheckResponse(boolean canDelete, Reason reason, String message) {
    public enum Reason {
        TARGET_CHANGED("无法核实所选科目，请刷新后重试"),
        VERSION_READ_ONLY("该版本当前不可删除科目"),
        HAS_CHILDREN("存在下级科目"),
        HAS_REFERENCES("该科目已被引用"),
        REFERENCE_UNKNOWN("科目引用暂无法完整核实");

        private final String message;

        Reason(String message) { this.message = message; }
    }

    static AccountingSubjectDeletePrecheckResponse from(Reason reason) {
        return new AccountingSubjectDeletePrecheckResponse(reason == null, reason, reason == null ? null : reason.message);
    }
}
