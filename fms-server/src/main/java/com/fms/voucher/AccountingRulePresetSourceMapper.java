package com.fms.voucher;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 固定平台来源。主档与所请求的正文必须同类型、同对象、同原编码。 */
@Mapper
interface AccountingRulePresetSourceMapper {
    String EXACT_SOURCE = """
        SELECT m.template_code AS code, m.revision AS sourceRevision, m.enabled + 0 AS enabled,
               JSON_UNQUOTE(JSON_EXTRACT(m.defaults_json, '$.currentVersionNo')) AS currentVersionNo,
               v.version_code AS versionCode, v.revision AS versionRevision, v.defaults_json AS content
        FROM system_auxiliary_type_preset_version m
        JOIN system_auxiliary_type_preset_version v
          ON v.record_type = m.record_type AND v.template_id = m.template_id
         AND v.template_code = m.template_code AND v.version_no = #{versionNo}
        WHERE m.record_type = #{recordType} AND m.template_id = #{presetId} AND m.version_no = 0
        """;

    record Source(byte[] code, Long sourceRevision, Integer enabled, String currentVersionNo,
                  String versionCode, Long versionRevision, String content) { }

    record RulePointer(Long presetId, String currentVersionNo) { }

    @Select("""
        SELECT template_id AS presetId,
               JSON_UNQUOTE(JSON_EXTRACT(defaults_json, '$.currentVersionNo')) AS currentVersionNo
        FROM system_auxiliary_type_preset_version
        WHERE record_type = 'ACCOUNTING_RULE_PRESET' AND version_no = 0 AND enabled = 1
          AND template_code = #{code}
        FOR SHARE
        """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    RulePointer lockCurrentRule(@Param("code") byte[] code);

    @Select(EXACT_SOURCE + " FOR SHARE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Source lockExact(@Param("recordType") String recordType, @Param("presetId") long presetId,
                     @Param("versionNo") long versionNo);
}
