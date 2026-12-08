package com.fms.asset;

import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
interface AssetLabelPreviewMapper {
    @Select(AssetLabelTemplateMapper.SELECT
        + "SELECT id, template_id AS templateId, template_version_id AS templateVersionId, calibration_id AS calibrationId,"
        + " actor_user_id AS actorUserId, actor_member_tenant_id AS actorMemberTenantId, content_json AS content FROM "
        + AssetLabelTemplateMapper.TABLE
        + " WHERE record_kind='PREVIEW' AND id=#{id} AND actor_user_id=#{actor} AND actor_member_tenant_id=#{memberTenant}</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Row find(@Param("scope") AssetBusinessScope scope, @Param("id") long id,
        @Param("actor") long actor, @Param("memberTenant") long memberTenant);

    @Insert(AssetLabelTemplateMapper.INSERT + "INSERT INTO " + AssetLabelTemplateMapper.TABLE
        + " (record_kind,template_id,template_version_id,calibration_id,actor_user_id,actor_member_tenant_id,content_json,created_at_utc)"
        + " VALUES ('PREVIEW',#{templateId},#{templateVersionId},#{calibrationId},#{actor},#{memberTenant},#{content},UTC_TIMESTAMP(6))</script>")
    @Options(useGeneratedKeys = true, keyProperty = "generated.id")
    int insert(@Param("scope") AssetBusinessScope scope, @Param("generated") Generated generated,
        @Param("templateId") long templateId, @Param("templateVersionId") long templateVersionId,
        @Param("calibrationId") long calibrationId, @Param("actor") long actor, @Param("memberTenant") long memberTenant,
        @Param("content") String content);

    record Row(long id, long templateId, long templateVersionId, long calibrationId, long actorUserId,
        long actorMemberTenantId, String content) { }

    final class Generated {
        private long id;

        public long getId() { return id; }
        public void setId(long id) { this.id = id; }
    }
}
