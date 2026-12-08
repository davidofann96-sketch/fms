package com.fms.notice;

/** 本人状态操作的业务时间；单条ID另作绑定，归属由本人能力限定。 */
public record NoticeStatusWrite(String changedAtIso) {
    public NoticeStatusWrite {
        NoticeRowValues.time(changedAtIso, "通知状态变更时间", false);
    }
}
