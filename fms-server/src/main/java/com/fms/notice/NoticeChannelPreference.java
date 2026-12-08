package com.fms.notice;

/** 缺持久行时返回正式默认值，并明确标识尚未保存。 */
record NoticeChannelPreference(boolean inAppEnabled,boolean wecomEnabled,boolean configured,Long revision) {
    static NoticeChannelPreference defaults(){return new NoticeChannelPreference(true,true,false,null);}
}

record NoticeChannelPreferenceRow(Long userId,Integer inAppEnabled,Integer wecomEnabled,Long revision) {
    NoticeChannelPreference toPreference(long expectedUser) {
        if(userId==null || userId!=expectedUser || revision==null || revision<=0
                || !(Integer.valueOf(0).equals(inAppEnabled)||Integer.valueOf(1).equals(inAppEnabled))
                || !(Integer.valueOf(0).equals(wecomEnabled)||Integer.valueOf(1).equals(wecomEnabled)))
            throw new IllegalStateException("本人通知渠道偏好事实不一致");
        return new NoticeChannelPreference(inAppEnabled==1,wecomEnabled==1,true,revision);
    }
}
