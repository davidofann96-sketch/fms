package com.fms.wecom;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 当前配置的不可变会话时长；时间窗口不是身份、凭据或续签许可。 */
public record WecomSessionPolicy(int accessHours,int refreshDays,int idleHours) {
    public WecomSessionPolicy {WecomConfigurationValues.requireSessionOptions(accessHours,refreshDays,idleHours);}
    public Instant accessExpiresAt(Instant issuedAt) {return add(issuedAt,Duration.ofHours(accessHours));}
    public Instant refreshExpiresAt(Instant issuedAt) {
        requireStorageTime(issuedAt); return refreshDays==0?null:add(issuedAt,Duration.ofDays(refreshDays));
    }
    public boolean idleExpiredAt(Instant lastActivity,Instant now) {
        if(lastActivity==null || now==null)throw invalidTime();
        return idleHours!=0 && !now.isBefore(lastActivity.plus(Duration.ofHours(idleHours)));
    }
    private static Instant add(Instant base,Duration duration) {
        requireStorageTime(base);
        try {Instant result=base.plus(duration);requireStorageTime(result);return result;}
        catch(RuntimeException failure){throw invalidTime();}
    }
    /** 仅校验新会话事件的UTC微秒存储，不修补历史凭据时区或精度。 */
    public static void requireStorageTime(Instant time) {
        if(time==null || time.getNano()%1000!=0) throw invalidTime();
        try {int year=LocalDateTime.ofInstant(time,ZoneOffset.UTC).getYear();if(year<1000 || year>9999)throw invalidTime();}
        catch(RuntimeException failure){throw invalidTime();}
    }
    private static IllegalArgumentException invalidTime(){return new IllegalArgumentException("企微会话时间不可存储");}
    @Override public String toString(){return "企微会话时长[非权限事实]";}
}
