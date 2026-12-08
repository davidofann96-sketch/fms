package com.fms.user;

import com.fms.tenant.TenantTableRouteService.UserManageScope;
import java.util.function.Supplier;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface UserExportMapper {
    default Receipt find(UserManageScope scope, String fileRef) {
        return withScope(scope, () -> findSql(scope, fileRef));
    }

    default int reserve(UserManageScope scope, Receipt receipt) {
        return withScope(scope, () -> reserveSql(scope, receipt));
    }

    default int publish(UserManageScope scope, String fileRef) {
        return withScope(scope, () -> publishSql(scope, fileRef));
    }

    private static <T> T withScope(UserManageScope scope, Supplier<T> sql) {
        scope.beforeSql();
        try {
            return sql.get();
        } finally {
            scope.afterSql();
        }
    }

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({
        @Arg(column = "file_ref", javaType = String.class), @Arg(column = "actor_user_id", javaType = long.class),
        @Arg(column = "request_sha256", javaType = String.class), @Arg(column = "file_format", javaType = String.class),
        @Arg(column = "user_ids_json", javaType = String.class), @Arg(column = "projection_sha256", javaType = String.class),
        @Arg(column = "file_sha256", javaType = String.class), @Arg(column = "file_size", javaType = int.class),
        @Arg(column = "expires_at_iso", javaType = String.class), @Arg(column = "published", javaType = boolean.class)
    })
    @Select("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForExportSql(scope)"/>
        SELECT file_ref, actor_user_id, request_sha256, file_format, user_ids_json, projection_sha256,
               file_sha256, file_size, expires_at_iso, published
        FROM `${checkedScope.userExportTable}` WHERE file_ref = #{fileRef} AND actor_user_id = #{checkedScope.userId}
        </script>
        """)
    Receipt findSql(@Param("scope") UserManageScope scope, @Param("fileRef") String fileRef);

    @Insert("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForExportSql(scope)"/>
        INSERT INTO `${checkedScope.userExportTable}` (file_ref, actor_user_id, request_sha256, file_format,
            user_ids_json, projection_sha256, file_sha256, file_size, expires_at_iso)
        VALUES (#{receipt.fileRef}, #{checkedScope.userId}, #{receipt.requestSha256}, #{receipt.fileFormat},
            #{receipt.userIdsJson}, #{receipt.projectionSha256}, #{receipt.fileSha256}, #{receipt.fileSize}, #{receipt.expiresAtIso})
        </script>
        """)
    int reserveSql(@Param("scope") UserManageScope scope, @Param("receipt") Receipt receipt);

    @Update("""
        <script>
        <bind name="checkedScope" value="@com.fms.tenant.TenantTableRouteService$UserManageScope@requireForExportSql(scope)"/>
        UPDATE `${checkedScope.userExportTable}` SET published = 1
        WHERE file_ref = #{fileRef} AND actor_user_id = #{checkedScope.userId} AND published = 0
        </script>
        """)
    int publishSql(@Param("scope") UserManageScope scope, @Param("fileRef") String fileRef);

    record Receipt(String fileRef, long actorUserId, String requestSha256, String fileFormat, String userIdsJson,
                   String projectionSha256, String fileSha256, int fileSize, String expiresAtIso, boolean published) {
    }
}
