package com.fms.tenant;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.ObjectTypeHandler;

/** 仅校验初始化查询两标识列的物理表示；保留原生值给读取器严格核验，不转换旧文本。 */
public final class InitializationIdentifierTypeHandler extends ObjectTypeHandler {
    @Override
    public Object getNullableResult(ResultSet result, String column) throws SQLException {
        requireBinaryColumn(result, result.findColumn(column));
        return super.getNullableResult(result, column);
    }

    @Override
    public Object getNullableResult(ResultSet result, int column) throws SQLException {
        requireBinaryColumn(result, column);
        return super.getNullableResult(result, column);
    }

    @Override
    public Object getNullableResult(CallableStatement statement, int column) throws SQLException {
        throw new SQLException("初始化标识映射仅用于只读查询结果");
    }

    @Override
    public void setParameter(PreparedStatement statement, int column, Object value, JdbcType type) throws SQLException {
        throw new SQLException("初始化标识映射不提供写入能力");
    }

    @Override
    public void setNonNullParameter(PreparedStatement statement, int column, Object value, JdbcType type) throws SQLException {
        throw new SQLException("初始化标识映射不提供写入能力");
    }

    private static void requireBinaryColumn(ResultSet result, int column) throws SQLException {
        var metadata = result.getMetaData();
        if (metadata == null) throw new SQLException("初始化标识字段物理表示不可核");
        String label = metadata.getColumnLabel(column);
        if (label == null) throw new SQLException("初始化标识字段物理表示不可核");
        int capacity = switch (label) {
            case "operation_id" -> 256;
            case "component_code" -> 192;
            default -> 0;
        };
        if (capacity == 0 || metadata.getColumnType(column) != Types.VARBINARY
            || metadata.getPrecision(column) != capacity) {
            throw new SQLException("初始化标识字段物理表示不符合合同");
        }
    }
}
