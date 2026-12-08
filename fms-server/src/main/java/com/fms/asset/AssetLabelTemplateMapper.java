package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface AssetLabelTemplateMapper {
    String SELECT = "<script><bind name=\"access\" value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@select('asset_label_record')\"/>"
        + "<bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, access)\"/>";
    String INSERT = "<script><bind name=\"access\" value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@insert('asset_label_record')\"/>"
        + "<bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, access)\"/>";
    String UPDATE = "<script><bind name=\"access\" value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@update('asset_label_record')\"/>"
        + "<bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, access)\"/>";
    String DELETE = "<script><bind name=\"access\" value=\"@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@delete('asset_label_record')\"/>"
        + "<bind name=\"checked\" value=\"@com.fms.tenant.TenantTableRouteService$AssetBusinessScope@requireForSql(scope, access)\"/>";
    String TABLE = "`${scope.getTable(access)}`";
    String MASTER_COLUMNS = "id, CAST(template_code AS CHAR) AS code, built_in AS builtIn, enabled,"
        + " revision, current_version_id AS currentVersionId, content_json AS content";
    String VERSION_COLUMNS = "id, template_id AS templateId, version_no AS versionNo, content_json AS content";

    @Select(SELECT + "SELECT " + MASTER_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='TEMPLATE' AND enabled=1 AND current_version_id IS NOT NULL ORDER BY id</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Master> active(@Param("scope") AssetBusinessScope scope);

    @Select(SELECT + "SELECT " + MASTER_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='TEMPLATE' ORDER BY id</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Master> all(@Param("scope") AssetBusinessScope scope);

    @Select(SELECT + "SELECT " + MASTER_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='TEMPLATE' AND id=#{id}</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Master master(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Select(SELECT + "SELECT " + MASTER_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='TEMPLATE' AND id=#{id} FOR UPDATE</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Master lockMaster(@Param("scope") AssetBusinessScope scope, @Param("id") long id);

    @Select(SELECT + "SELECT " + MASTER_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='TEMPLATE' AND template_code=#{code}</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Master byCode(@Param("scope") AssetBusinessScope scope, @Param("code") String code);

    @Select(SELECT + "SELECT " + VERSION_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='VERSION' AND template_id=#{templateId} AND id=#{id}</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Version version(@Param("scope") AssetBusinessScope scope, @Param("templateId") long templateId, @Param("id") long id);

    @Select(SELECT + "SELECT " + VERSION_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='VERSION' AND template_id=#{templateId} ORDER BY version_no DESC</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<Version> versions(@Param("scope") AssetBusinessScope scope, @Param("templateId") long templateId);

    @Select(SELECT + "SELECT COALESCE(MAX(version_no), 0) FROM " + TABLE
        + " WHERE record_kind='VERSION' AND template_id=#{templateId}</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    long greatestVersion(@Param("scope") AssetBusinessScope scope, @Param("templateId") long templateId);

    @Insert(INSERT + "INSERT INTO " + TABLE
        + " (record_kind, template_code, built_in, enabled, revision, content_json, created_at_utc)"
        + " VALUES ('TEMPLATE', #{code}, 0, 0, 1, #{draft}, UTC_TIMESTAMP(6))</script>")
    int create(@Param("scope") AssetBusinessScope scope, @Param("code") String code, @Param("draft") String draft);

    @Update(UPDATE + "UPDATE " + TABLE + " SET content_json=#{draft}, revision=revision+1"
        + " WHERE record_kind='TEMPLATE' AND id=#{id} AND revision=#{expected} AND built_in=0</script>")
    int saveDraft(@Param("scope") AssetBusinessScope scope, @Param("id") long id,
        @Param("expected") long expected, @Param("draft") String draft);

    @Insert(INSERT + "INSERT INTO " + TABLE + " (record_kind,template_id,version_no,content_json,created_at_utc)"
        + " VALUES ('VERSION',#{templateId},#{versionNo},#{content},UTC_TIMESTAMP(6))</script>")
    int publish(@Param("scope") AssetBusinessScope scope, @Param("templateId") long templateId,
        @Param("versionNo") long versionNo, @Param("content") String content);

    @Select(SELECT + "SELECT " + VERSION_COLUMNS + " FROM " + TABLE
        + " WHERE record_kind='VERSION' AND template_id=#{templateId} AND version_no=#{versionNo}</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Version versionByNumber(@Param("scope") AssetBusinessScope scope, @Param("templateId") long templateId,
        @Param("versionNo") long versionNo);

    @Update(UPDATE + "UPDATE " + TABLE + " SET revision=revision+1"
        + " WHERE record_kind='TEMPLATE' AND id=#{id} AND revision=#{expected} AND built_in=0</script>")
    int advanceDraftRevision(@Param("scope") AssetBusinessScope scope, @Param("id") long id,
        @Param("expected") long expected);

    @Update(UPDATE + "UPDATE " + TABLE + " SET enabled=1,current_version_id=#{versionId},revision=revision+1"
        + " WHERE record_kind='TEMPLATE' AND id=#{id} AND revision=#{expected}</script>")
    int activate(@Param("scope") AssetBusinessScope scope, @Param("id") long id, @Param("expected") long expected,
        @Param("versionId") long versionId);

    @Update(UPDATE + "UPDATE " + TABLE + " SET enabled=0,revision=revision+1"
        + " WHERE record_kind='TEMPLATE' AND id=#{id} AND revision=#{expected}</script>")
    int disable(@Param("scope") AssetBusinessScope scope, @Param("id") long id, @Param("expected") long expected);

    @Delete(DELETE + "DELETE FROM " + TABLE + " WHERE record_kind='TEMPLATE' AND id=#{id} AND revision=#{expected}"
        + " AND built_in=0 AND enabled=0 AND current_version_id IS NULL</script>")
    int deleteDraft(@Param("scope") AssetBusinessScope scope, @Param("id") long id, @Param("expected") long expected);

    record Master(long id, String code, boolean builtIn, boolean enabled, long revision, Long currentVersionId, String content) { }

    record Version(long id, long templateId, long versionNo, String content) { }
}
