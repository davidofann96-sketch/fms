package com.fms.auth;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.regex.Pattern;

/** 对原时刻文本保守比较；不推断缺失时区或原来源未证明的更细精度。 */
final class CredentialVersionProof {
    private static final Pattern ISO = Pattern.compile(
        "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.(\\d{1,9}))?(?:Z|[+-]\\d{2}:\\d{2})$");
    private CredentialVersionProof() { }

    static boolean provesIssuedAfter(String raw, Instant issued) {
        if(raw==null || issued==null)return false;
        try {
            var match=ISO.matcher(raw);
            if(!match.matches())return false;
            Instant changed=OffsetDateTime.parse(raw).toInstant();
            int digits=match.group(1)==null?0:match.group(1).length();
            long unit=1;
            for(int i=digits;i<9;i++)unit=Math.multiplyExact(unit,10);
            return !issued.isBefore(changed.plusNanos(unit));
        }catch(RuntimeException invalid){return false;}
    }
}
