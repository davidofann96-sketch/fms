package com.fms.period;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLDataException;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** 期间标识按原UTF8字节绑定及读回；拒绝替换字符，不改变业务标识或查询归属。 */
public final class PeriodIdentifierTypeHandler extends BaseTypeHandler<String> {
    private static final int MAXIMUM_BYTES = 256;

    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, String parameter, JdbcType jdbcType)
            throws SQLException {
        if (parameter.length() > MAXIMUM_BYTES) { throw capacityFailure(); }
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(parameter));
            if (encoded.remaining() > MAXIMUM_BYTES) { throw capacityFailure(); }
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            statement.setBytes(index, bytes);
        } catch (CharacterCodingException invalid) {
            throw new SQLDataException("期间标识无法无损编码为UTF-8", "22021");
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
        if (bytes == null) { return null; }
        if (bytes.length > MAXIMUM_BYTES) { throw capacityFailure(); }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new SQLDataException("期间标识包含非法UTF-8字节", "22021");
        }
    }

    private static SQLDataException capacityFailure() {
        return new SQLDataException("期间标识超出已核定的物理字节容量", "22001");
    }
}
