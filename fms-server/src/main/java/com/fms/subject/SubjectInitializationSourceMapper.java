package com.fms.subject;

import com.fms.subject.AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 企业受理时只读当前选择的系统预置版本及其科目。 */
@Mapper
interface SubjectInitializationSourceMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, status, effective_years, auto_reuse, original_created_at_iso
        FROM platform_system_subject_version
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY version_code FOR SHARE
        """)
    List<SystemSubjectPresetVersionRow> lockVersion(@Param("year") int year,
        @Param("versionCode") String versionCode);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT year, version_code, subject_code, parent_code, subject_name, category, direction,
               level, enabled, source, leaf, remark, used_by_json
        FROM system_accounting_subject_template
        WHERE year=#{year} AND BINARY version_code=BINARY #{versionCode}
        ORDER BY BINARY subject_code FOR SHARE
        """)
    List<AccountingSubjectRow> lockSubjects(@Param("year") int year, @Param("versionCode") String versionCode);
}
