package com.fms.asset;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import java.security.MessageDigest;
import java.util.Objects;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.springframework.http.HttpStatus;

@Mapper
interface AssetLabelCalibrationMapper {
    String COLUMNS = "SELECT id,template_id AS templateId,template_version_id AS templateVersionId,"
        + " calibration_key_sha256 AS configurationDigest,calibration_revision AS calibrationRevision,"
        + " content_json AS content FROM " + AssetLabelTemplateMapper.TABLE;

    @Select(AssetLabelTemplateMapper.SELECT + COLUMNS + " WHERE record_kind='CALIBRATION'"
        + " AND template_version_id=#{versionId} AND calibration_key_sha256=#{digest}"
        + " ORDER BY calibration_revision DESC LIMIT 1</script>")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    Raw selectLatest(@Param("scope") AssetBusinessScope scope, @Param("versionId") long versionId, @Param("digest") byte[] digest);

    @Select(AssetLabelTemplateMapper.SELECT + COLUMNS
        + " WHERE record_kind='CALIBRATION' AND id=#{id} AND template_id=#{templateId} AND template_version_id=#{versionId}</script>")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    Raw selectExact(@Param("scope") AssetBusinessScope scope, @Param("templateId") long templateId,
        @Param("versionId") long versionId, @Param("id") long id);

    @Insert(AssetLabelTemplateMapper.INSERT + "INSERT INTO " + AssetLabelTemplateMapper.TABLE
        + " (record_kind,template_id,template_version_id,calibration_key_sha256,calibration_revision,content_json)"
        + " VALUES('CALIBRATION',#{templateId},#{versionId},#{digest},#{revision},#{content})</script>")
    int insertRevision(@Param("scope") AssetBusinessScope scope, @Param("templateId") long templateId,
        @Param("versionId") long versionId, @Param("digest") byte[] digest, @Param("revision") long revision,
        @Param("content") String content);

    default Row latest(AssetBusinessScope scope, long templateId, long versionId, AssetLabelCalibration.Configuration config) {
        var raw = AssetLabelTemplateService.sql(scope, () -> selectLatest(scope, versionId, config.digest()));
        if (raw == null) return null;
        Row row = raw.checked(templateId, versionId);
        if (!row.calibration().configuration().equals(config)) throw AssetLabelCalibration.unavailable();
        return row;
    }

    default Row exact(AssetBusinessScope scope, long templateId, long versionId, long calibrationId) {
        var raw = AssetLabelTemplateService.sql(scope, () -> selectExact(scope, templateId, versionId, calibrationId));
        if (raw == null) return null;
        if (raw.id() != calibrationId) throw AssetLabelCalibration.unavailable();
        return raw.checked(templateId, versionId);
    }

    /** 调用方持有同企模板主档锁，首次保存和后续修订共用该锁校验所见设备组合的前序。 */
    default Row append(AssetBusinessScope scope, long templateId, long versionId, AssetLabelCalibration calibration) {
        var config = calibration.configuration();
        var prior = latest(scope, templateId, versionId, config);
        Long current = prior == null ? null : prior.calibrationRevision();
        if (!Objects.equals(calibration.expectedCalibrationRevision(), current)) {
            throw new BusinessException(409105, "当前设备组合的校准修订已变化，请重新读取后提交", HttpStatus.CONFLICT);
        }
        if (current != null && current == Long.MAX_VALUE) throw AssetLabelCalibration.unavailable();
        long revision = current == null ? 1 : current + 1;
        var content = calibration.content();
        int count = AssetLabelTemplateService.sql(scope, () ->
            insertRevision(scope, templateId, versionId, config.digest(), revision, content.toString()));
        if (count != 1) throw AssetLabelCalibration.unavailable();
        var saved = latest(scope, templateId, versionId, config);
        if (saved == null || saved.calibrationRevision() != revision
            || !content.equals(saved.calibration().content())) throw AssetLabelCalibration.unavailable();
        return saved;
    }

    record Raw(long id, long templateId, long templateVersionId, byte[] configurationDigest, long calibrationRevision,
        String content) {
        Row checked(long expectedTemplateId, long expectedVersionId) {
            if (id <= 0 || templateId != expectedTemplateId || templateVersionId != expectedVersionId
                || calibrationRevision <= 0 || configurationDigest == null || configurationDigest.length != 32) {
                throw AssetLabelCalibration.unavailable();
            }
            var parsed = AssetLabelCalibration.stored(content);
            if (!MessageDigest.isEqual(configurationDigest, parsed.configuration().digest())) throw AssetLabelCalibration.unavailable();
            return new Row(id, templateId, templateVersionId, calibrationRevision, parsed);
        }
    }

    record Row(long id, long templateId, long templateVersionId, long calibrationRevision, AssetLabelCalibration calibration) { }
}
