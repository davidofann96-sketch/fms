package com.fms.auxiliary;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** 企业辅助值编码按完整 UTF-8 字节绑定，读写均拒绝有损转换。 */
public final class AuxiliaryValueCodeTypeHandler extends BaseTypeHandler<String> {
    private static final int MAXIMUM_BYTES = 256;

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, String value, JdbcType jdbcType)
        throws SQLException {
        requireCapacity(value.length());
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(value));
            requireCapacity(encoded.remaining());
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            statement.setBytes(index, bytes);
        } catch (CharacterCodingException invalid) {
            throw new SQLDataException("辅助值编码无法无损转换为UTF-8", "22021", invalid);
        }
    }

    @Override
    public String getNullableResult(ResultSet rows, String column) throws SQLException {
        return decode(rows.getBytes(column));
    }

    @Override
    public String getNullableResult(ResultSet rows, int column) throws SQLException {
        return decode(rows.getBytes(column));
    }

    @Override
    public String getNullableResult(CallableStatement statement, int column) throws SQLException {
        return decode(statement.getBytes(column));
    }

    private static String decode(byte[] bytes) throws SQLException {
        if (bytes == null) {
            return null;
        }
        requireCapacity(bytes.length);
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new SQLDataException("辅助值编码包含非法UTF-8字节", "22021", invalid);
        }
    }

    private static void requireCapacity(int length) throws SQLDataException {
        if (length > MAXIMUM_BYTES) {
            throw new SQLDataException("辅助值编码超出物理字节容量", "22001");
        }
    }
}
