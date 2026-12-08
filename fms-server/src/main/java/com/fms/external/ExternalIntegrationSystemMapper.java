package com.fms.external;

import com.fms.tenant.TenantTableRouteService.ExternalSystemScope;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ExternalIntegrationSystemMapper {
    String ACCESS = "@com.fms.tenant.TenantTableRouteService$BusinessTableAccess@";
    String CLAIM = "<bind name='checked' value='@com.fms.tenant.TenantTableRouteService$ExternalSystemScope@requireForSql(scope,access)'/>"
        + "<bind name='table' value='checked.getTable(access)'/>";
    String READ = "<script><bind name=\"access\" value=\"" + ACCESS + "select('external_system')\"/>" + CLAIM;
    String INSERT = "<script><bind name=\"access\" value=\"" + ACCESS + "insert('external_system')\"/>" + CLAIM;
    String UPDATE = "<script><bind name=\"access\" value=\"" + ACCESS + "update('external_system')\"/>" + CLAIM;
    String COLUMNS = "id, source_code AS sourceCode, name, status, CAST(scopes AS CHAR) AS scopes, "
        + "row_version AS rowVersion, create_time AS createdAt, update_time AS updatedAt";
    String FILTER = """
        <where>
          <if test="sourceCode != null">AND source_code=#{sourceCode}</if>
          <if test="name != null">AND name=#{name}</if>
          <if test="status != null">AND status=#{status}</if>
        </where>
        """;
    String ORDER = """
        ORDER BY <choose><when test="sort == 'sourceCode'">sourceCode</when>
        <when test="sort == 'name'">name</when><when test="sort == 'status'">status</when>
        <when test="sort == 'createdAt'">createdAt</when><otherwise>id</otherwise></choose>
        <if test="descending">DESC</if>, id <if test="descending">DESC</if>
        """;

    final class Row {
        public Long id;
        public byte[] name;
        public byte[] sourceCode;
        public byte[] status;
        public String scopes;
        public Long rowVersion;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public long total;
        public LocalDateTime asOf;
    }

    // 同条查询固定总数与本页。即使越过末页，左连接仍能返回该快照的计数和查询时刻。
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(READ + " SELECT p.*, c.total, CURRENT_TIMESTAMP(3) AS asOf FROM "
        + "(SELECT COUNT(*) AS total FROM `${table}` " + FILTER + ") c LEFT JOIN (SELECT "
        + COLUMNS + " FROM `${table}` " + FILTER + ORDER + " LIMIT #{limit} OFFSET #{offset}) p ON 1=1 " + ORDER + "</script>")
    List<Row> listSystems(@Param("scope") ExternalSystemScope scope, @Param("sourceCode") byte[] sourceCode,
        @Param("name") byte[] name, @Param("status") byte[] status, @Param("sort") String sort,
        @Param("descending") boolean descending, @Param("limit") int limit, @Param("offset") long offset);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(READ + " SELECT " + COLUMNS + " FROM `${table}` WHERE id=#{id}</script>")
    Row selectById(@Param("scope") ExternalSystemScope scope, @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select(READ + " SELECT " + COLUMNS + " FROM `${table}` WHERE id=#{id} FOR UPDATE</script>")
    Row selectByIdForUpdate(@Param("scope") ExternalSystemScope scope, @Param("id") long id);

    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    @Insert(INSERT + " INSERT INTO `${table}` (source_code,name,status,scopes,notification_categories,row_version)"
        + " VALUES (#{row.sourceCode},#{row.name},#{row.status},#{row.scopes},JSON_ARRAY(),0)</script>")
    int insertSystem(@Param("scope") ExternalSystemScope scope, @Param("row") Row row);

    @Update(UPDATE + " UPDATE `${table}` SET <choose><when test='edit'>name=#{row.name},scopes=#{row.scopes},</when>"
        + "<otherwise>status=#{row.status},</otherwise></choose>"
        + "row_version=row_version+1 WHERE id=#{row.id} AND row_version=#{row.rowVersion}"
        + " AND row_version &lt; 9223372036854775807</script>")
    int updateMutableFields(@Param("scope") ExternalSystemScope scope, @Param("row") Row row, @Param("edit") boolean edit);
}
