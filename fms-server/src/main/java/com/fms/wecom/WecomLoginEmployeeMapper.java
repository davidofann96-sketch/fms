package com.fms.wecom;

import com.fms.wecom.WecomCurrentApplicationMapper.Value;
import com.fms.wecom.WecomCurrentApplicationMapper.ValueHandler;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 扫码完成窗的最小员工行锁读；普通谓词预筛，二进制条件与双投影保留原始标识。 */
@Mapper
public interface WecomLoginEmployeeMapper {
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT id,wx_user_id,BINARY wx_user_id AS wx_user_id_bytes,user_id,status
        FROM `${scope.employeeTable}`
        WHERE wx_user_id=CONVERT(#{scope.wxUserIdBytes,jdbcType=VARBINARY} USING utf8mb4)
          AND BINARY wx_user_id=#{scope.wxUserIdBytes,jdbcType=VARBINARY}
        ORDER BY id LIMIT 2 FOR UPDATE
        """)
    @ConstructorArgs({
        @Arg(column = "id", javaType = Value.class, typeHandler = ValueHandler.class),
        @Arg(column = "wx_user_id", javaType = Value.class, typeHandler = ValueHandler.class),
        @Arg(column = "wx_user_id_bytes", javaType = Value.class, typeHandler = ValueHandler.class),
        @Arg(column = "user_id", javaType = Value.class, typeHandler = ValueHandler.class),
        @Arg(column = "status", javaType = Value.class, typeHandler = ValueHandler.class)})
    List<Row> lockCurrent(@Param("scope") WecomLoginEmployeeReader.QueryScope scope);

    record Row(Value employeeId, Value wxUserId, Value wxUserIdBytes, Value userId, Value status) {
        @Override public String toString() { return "Row[员工绑定事实已隐藏]"; }
    }
}
