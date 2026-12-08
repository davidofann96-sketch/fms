package com.fms.notice;

import java.util.regex.Pattern;

/** 站内可见性和延迟投递共用原回执，避免把同企其他补初始化或重试的成功当作本次完成。 */
record InitializationNoticeSource(long actorId, String requestKey, String operationId) {
    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    static boolean valid(Long actorId, String requestKey, String operationId) {
        return actorId != null && actorId > 0 && requestKey != null && UUID.matcher(requestKey).matches()
            && operationId != null && UUID.matcher(operationId).matches();
    }

    InitializationNoticeSource {
        if (!valid(actorId, requestKey, operationId)) throw new IllegalArgumentException("初始化通知来源无效");
    }

    public String getReceiptPath() {
        return "$.manualOperations.\"" + actorId + "\".\"" + requestKey + "\"";
    }

    static final String COMPLETED = """
        SELECT JSON_EXTRACT(initialization_json,
                   CONCAT(#{proof.receiptPath}, '.actorId'), CONCAT(#{proof.receiptPath}, '.requestKey'),
                   CONCAT(#{proof.receiptPath}, '.operationId'),
                   CONCAT(#{proof.receiptPath}, '.status'), CONCAT(#{proof.receiptPath}, '.initializationCompleted'))
               = JSON_ARRAY(CAST(#{proof.actorId} AS CHAR), #{proof.requestKey}, #{proof.operationId},
                            'SUCCEEDED', CAST('true' AS JSON))
           AND CAST(JSON_UNQUOTE(JSON_EXTRACT(initialization_json, CONCAT(#{proof.receiptPath}, '.action'))) AS BINARY)
               IN (BINARY 'MANUAL', BINARY 'RETRY')
        """;
}
