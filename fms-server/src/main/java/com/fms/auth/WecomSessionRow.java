package com.fms.auth;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.wecom.WecomSessionPolicy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** 服务端会话记录；本行的时间/状态判断不代替认证、成员、配置或可信凭据版本。 */
record WecomSessionRow(UUID id,UUID originAttemptId,long userId,long tenantId,String entryReference,String applicationReference,
        long configRevision,WecomSessionPolicy policy,String passwordChangedAtRaw,Instant issuedAt,Instant accessIssuedAt,
        Instant accessExpiresAt,Instant refreshExpiresAt,Instant lastActivityAt,State state,long revision,
        String sourceCorpId,String sourceAgentId,UUID sourceIdentityEpoch) {
    enum State {ACTIVE,REVOKED}
    WecomSessionRow(UUID id,UUID originAttemptId,long userId,long tenantId,String entryReference,String applicationReference,
            long configRevision,WecomSessionPolicy policy,String passwordChangedAtRaw,Instant issuedAt,Instant accessIssuedAt,
            Instant accessExpiresAt,Instant refreshExpiresAt,Instant lastActivityAt,State state,long revision) {
        this(id,originAttemptId,userId,tenantId,entryReference,applicationReference,configRevision,policy,passwordChangedAtRaw,
            issuedAt,accessIssuedAt,accessExpiresAt,refreshExpiresAt,lastActivityAt,state,revision,null,null,null);
    }
    WecomSessionRow {
        require(id!=null && !id.equals(new UUID(0,0)) && originAttemptId!=null && !originAttemptId.equals(new UUID(0,0)));
        require(userId>0 && tenantId>0 && configRevision>0 && policy!=null && state!=null && revision>=0);
        text(entryReference);text(applicationReference);
        require((sourceCorpId==null)==(sourceAgentId==null));
        if(sourceCorpId!=null){text(sourceCorpId);text(sourceAgentId);}
        if(sourceIdentityEpoch!=null)require(!sourceIdentityEpoch.equals(new UUID(0,0)) && sourceCorpId!=null);
        if(passwordChangedAtRaw!=null) require(StandardCharsets.UTF_8.newEncoder().canEncode(passwordChangedAtRaw)
            && passwordChangedAtRaw.getBytes(StandardCharsets.UTF_8).length<=256);
        WecomSessionPolicy.requireStorageTime(issuedAt);WecomSessionPolicy.requireStorageTime(accessIssuedAt);
        WecomSessionPolicy.requireStorageTime(accessExpiresAt);WecomSessionPolicy.requireStorageTime(lastActivityAt);
        if(refreshExpiresAt!=null)WecomSessionPolicy.requireStorageTime(refreshExpiresAt);
        require(!accessIssuedAt.isBefore(issuedAt) && !lastActivityAt.isBefore(issuedAt) && lastActivityAt.isBefore(accessExpiresAt));
        require(accessExpiresAt.equals(policy.accessExpiresAt(accessIssuedAt)) && Objects.equals(refreshExpiresAt,policy.refreshExpiresAt(issuedAt)));
        if(revision==0)require(state==State.ACTIVE && issuedAt.equals(accessIssuedAt) && issuedAt.equals(lastActivityAt));
    }
    static WecomSessionRow fresh(UUID id,UUID attempt,long user,long tenant,String entry,String application,long configuration,
            WecomSessionPolicy policy,String credentialRaw,Instant issuedAt) {
        return fresh(id,attempt,user,tenant,entry,application,configuration,policy,credentialRaw,issuedAt,null,null,null);
    }
    static WecomSessionRow fresh(UUID id,UUID attempt,long user,long tenant,String entry,String application,long configuration,
            WecomSessionPolicy policy,String credentialRaw,Instant issuedAt,String sourceCorpId,String sourceAgentId,UUID sourceIdentityEpoch) {
        return new WecomSessionRow(id,attempt,user,tenant,entry,application,configuration,policy,credentialRaw,issuedAt,issuedAt,
            policy.accessExpiresAt(issuedAt),policy.refreshExpiresAt(issuedAt),issuedAt,State.ACTIVE,0,sourceCorpId,sourceAgentId,sourceIdentityEpoch);
    }
    boolean accessTimeWindowContains(Instant now) {
        return forwardTime(now) && now.isBefore(accessExpiresAt) && !policy.idleExpiredAt(lastActivityAt,now);
    }
    boolean refreshTimeWindowContains(Instant now) {
        return forwardTime(now) && (refreshExpiresAt==null || now.isBefore(refreshExpiresAt)) && !policy.idleExpiredAt(lastActivityAt,now);
    }
    private boolean forwardTime(Instant now) {
        return state==State.ACTIVE && now!=null && !now.isBefore(lastActivityAt) && !now.isBefore(accessIssuedAt);
    }
    WecomSessionRow recordActivity(Instant now) {
        WecomSessionPolicy.requireStorageTime(now);require(accessTimeWindowContains(now));
        return now.equals(lastActivityAt)?this:next(accessIssuedAt,accessExpiresAt,now,State.ACTIVE);
    }
    WecomSessionRow renewAccess(Instant now) {
        WecomSessionPolicy.requireStorageTime(now);
        require(passwordChangedAtRaw!=null && !passwordChangedAtRaw.isBlank() && refreshTimeWindowContains(now));
        // 后台续签不冒充用户活动；refresh原截止也不随access续签延长。
        return now.equals(accessIssuedAt)?this:next(now,policy.accessExpiresAt(now),lastActivityAt,State.ACTIVE);
    }
    WecomSessionRow revoke() {return state==State.REVOKED?this:next(accessIssuedAt,accessExpiresAt,lastActivityAt,State.REVOKED);}
    private WecomSessionRow next(Instant accessIssued,Instant accessExpires,Instant activity,State target) {
        require(revision<Long.MAX_VALUE);
        return new WecomSessionRow(id,originAttemptId,userId,tenantId,entryReference,applicationReference,configRevision,policy,
            passwordChangedAtRaw,issuedAt,accessIssued,accessExpires,refreshExpiresAt,activity,target,revision+1,sourceCorpId,sourceAgentId,sourceIdentityEpoch);
    }
    boolean allowsReplacement(WecomSessionRow next) {
        if(next==null || state!=State.ACTIVE || revision==Long.MAX_VALUE || next.revision!=revision+1
            || !id.equals(next.id) || !originAttemptId.equals(next.originAttemptId) || userId!=next.userId || tenantId!=next.tenantId
            || !entryReference.equals(next.entryReference) || !applicationReference.equals(next.applicationReference)
            || configRevision!=next.configRevision || !policy.equals(next.policy) || !Objects.equals(passwordChangedAtRaw,next.passwordChangedAtRaw)
            || !Objects.equals(sourceCorpId,next.sourceCorpId) || !Objects.equals(sourceAgentId,next.sourceAgentId)
            || !Objects.equals(sourceIdentityEpoch,next.sourceIdentityEpoch)
            || !issuedAt.equals(next.issuedAt) || !Objects.equals(refreshExpiresAt,next.refreshExpiresAt))return false;
        if(next.equals(revoke()))return true;
        if(next.state!=State.ACTIVE)return false;
        if(accessTimeWindowContains(next.lastActivityAt) && next.lastActivityAt.isAfter(lastActivityAt)
            && next.equals(recordActivity(next.lastActivityAt)))return true;
        return passwordChangedAtRaw!=null && !passwordChangedAtRaw.isBlank()
            && refreshTimeWindowContains(next.accessIssuedAt) && next.accessIssuedAt.isAfter(accessIssuedAt)
            && next.equals(renewAccess(next.accessIssuedAt));
    }
    private static void text(String value){require(value!=null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value));}
    private static void require(boolean value){if(!value)throw new IllegalArgumentException("企微会话记录不可核");}
    @JsonValue @Override public String toString(){return "企微会话记录[受限元数据]";}
}
