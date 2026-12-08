package com.fms.importing;

import com.fms.importing.BusinessImportBatchStore.Table;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface BusinessImportBatchMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_sha256 FROM `${table.name}`
        WHERE BINARY template_code = BINARY 'V1_1_39__voucher_attachments_and_import_groups.sql'
        """)
    String installedVoucherGroups(@Param("table") Table table);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT request_key FROM `${table.name}`
        WHERE id = #{id} AND record_kind = 'BATCH' AND import_type = 'VOUCHER_IMPORT'
        FOR UPDATE
        """)
    String voucherRequestKey(@Param("table") Table table, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT import_group_no, import_group_key_sha256, status, result_json FROM `${table.name}`
        WHERE batch_id = #{id} AND record_kind = 'GROUP_RESULT'
          AND import_group_key_sha256 = #{digest,jdbcType=BINARY} ORDER BY id FOR UPDATE
        """)
    @ConstructorArgs({@Arg(column = "import_group_no", javaType = byte[].class),
        @Arg(column = "import_group_key_sha256", javaType = byte[].class),
        @Arg(column = "status", javaType = String.class), @Arg(column = "result_json", javaType = String.class)})
    List<BusinessImportBatchStore.GroupRow> voucherGroupCandidates(@Param("table") Table table,
        @Param("id") long batchId, @Param("digest") byte[] digest);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT import_group_no, import_group_key_sha256, status, result_json FROM `${table.name}`
        WHERE batch_id = #{id} AND record_kind = 'GROUP_RESULT' ORDER BY id
        """)
    @ConstructorArgs({@Arg(column = "import_group_no", javaType = byte[].class),
        @Arg(column = "import_group_key_sha256", javaType = byte[].class),
        @Arg(column = "status", javaType = String.class), @Arg(column = "result_json", javaType = String.class)})
    List<BusinessImportBatchStore.GroupRow> voucherGroups(@Param("table") Table table, @Param("id") long batchId);

    @Insert("""
        INSERT INTO `${table.name}` (record_kind,batch_id,import_group_no,import_group_key_sha256,status,result_json)
        VALUES ('GROUP_RESULT',#{id},#{original,jdbcType=LONGVARBINARY},#{digest,jdbcType=BINARY},#{status},#{json})
        """)
    int insertVoucherGroup(@Param("table") Table table, @Param("id") long batchId,
        @Param("original") byte[] original, @Param("digest") byte[] digest,
        @Param("status") String status, @Param("json") String result);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_sha256 FROM `${table.name}`
        WHERE BINARY template_code = BINARY 'V1_1_28__business_import_batch.sql'
        """)
    String installedVersion(@Param("table") Table table);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id, actor_user_id, request_body, file_sha256, template_version, frozen_target, status, result_json
        FROM `${table.name}`
        WHERE import_type = #{type,jdbcType=VARBINARY} AND request_key = #{key,jdbcType=VARBINARY}
          AND record_kind = 'BATCH'
        FOR UPDATE
        """)
    @ConstructorArgs({@Arg(column = "id", javaType = long.class), @Arg(column = "actor_user_id", javaType = long.class),
        @Arg(column = "request_body", javaType = byte[].class), @Arg(column = "file_sha256", javaType = byte[].class),
        @Arg(column = "template_version", javaType = String.class), @Arg(column = "frozen_target", javaType = String.class),
        @Arg(column = "status", javaType = String.class), @Arg(column = "result_json", javaType = String.class)})
    BusinessImportBatchStore.Batch find(@Param("table") Table table, @Param("type") String type, @Param("key") String key);

    @Insert("""
        INSERT INTO `${table.name}` (record_kind, import_type, request_key, actor_user_id, request_body,
            file_sha256, template_version, frozen_target, status)
        VALUES ('BATCH', #{type}, #{key}, #{actor}, #{body,jdbcType=LONGVARBINARY}, #{fileSha256,jdbcType=BINARY},
            #{templateVersion}, #{target}, 'PROCESSING')
        """)
    int insertBatch(@Param("table") Table table, @Param("type") String type, @Param("key") String key,
        @Param("actor") long actor, @Param("body") byte[] body,
        @Param("fileSha256") byte[] fileSha256, @Param("templateVersion") String templateVersion, @Param("target") String target);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT source_row_key, status, result_json FROM `${table.name}`
        WHERE record_kind = 'ROW_RESULT' AND batch_id = #{batchId} AND source_row_key = #{rowKey}
        """)
    @ConstructorArgs({@Arg(column = "source_row_key", javaType = String.class),
        @Arg(column = "status", javaType = String.class), @Arg(column = "result_json", javaType = String.class)})
    BusinessImportBatchStore.RowResult findRow(@Param("table") Table table, @Param("batchId") long batchId,
        @Param("rowKey") String rowKey);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT source_row_key, status, result_json FROM `${table.name}`
        WHERE record_kind = 'ROW_RESULT' AND batch_id = #{batchId} ORDER BY source_row_key
        """)
    @ConstructorArgs({@Arg(column = "source_row_key", javaType = String.class),
        @Arg(column = "status", javaType = String.class), @Arg(column = "result_json", javaType = String.class)})
    List<BusinessImportBatchStore.RowResult> listRows(@Param("table") Table table, @Param("batchId") long batchId);

    @Insert("""
        INSERT INTO `${table.name}` (record_kind, batch_id, source_row_key, status, result_json)
        VALUES ('ROW_RESULT', #{batchId}, #{row.key}, #{row.status}, #{row.json})
        """)
    int insertRow(@Param("table") Table table, @Param("batchId") long batchId,
        @Param("row") BusinessImportBatchStore.RowResult row);

    @Insert("""
        INSERT INTO `${table.name}` (record_kind, batch_id, source_row_key, status, result_json)
        SELECT 'ROW_RESULT', id, #{row.key}, #{row.status}, #{row.json} FROM `${table.name}`
        WHERE id = #{batchId} AND actor_user_id = #{actor} AND record_kind = 'BATCH'
          AND import_type = 'AUXILIARY_VALUE' AND status = 'PROCESSING'
        """)
    int insertAuxiliaryRow(@Param("table") Table table, @Param("batchId") long batchId, @Param("actor") long actor,
        @Param("row") BusinessImportBatchStore.RowResult row);

    @Update("""
        UPDATE `${table.name}` SET status = #{status}, result_json = #{result,jdbcType=VARCHAR}
        WHERE id = #{batchId} AND actor_user_id = #{actor} AND record_kind = 'BATCH' AND status = 'PROCESSING'
        """)
    int finish(@Param("table") Table table, @Param("batchId") long batchId, @Param("actor") long actor,
        @Param("status") String status, @Param("result") String result);
}
