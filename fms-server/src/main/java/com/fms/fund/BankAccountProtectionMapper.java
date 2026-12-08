package com.fms.fund;

import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface BankAccountProtectionMapper {
    record ProtectedAccount(long id, byte[] ciphertext, byte[] identity) { }
    record SearchAccount(long id, boolean bank, boolean textMatch, byte[] ciphertext, byte[] identity) { }

    @Select("""
        SELECT (SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=#{table,jdbcType=VARCHAR}
                  AND is_nullable='YES' AND COALESCE(generation_expression,'')=''
                  AND ((column_name='bank_account_no' AND data_type='varbinary' AND character_maximum_length=512)
                    OR (column_name='bank_account_identity' AND data_type='binary' AND character_maximum_length=32)))=2
           AND (SELECT COUNT(*) FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name=#{table,jdbcType=VARCHAR}
                  AND index_name='uk_bank_account_identity')=1
           AND EXISTS (SELECT 1 FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name=#{table,jdbcType=VARCHAR}
                  AND index_name='uk_bank_account_identity' AND column_name='bank_account_identity'
                  AND seq_in_index=1 AND non_unique=0 AND sub_part IS NULL AND is_visible='YES')
        """)
    boolean hasFinalShape(@Param("table") String table);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
        SELECT template_sha256 FROM `${scope.getTable(access)}`
        WHERE BINARY template_code=BINARY #{version,jdbcType=VARCHAR}
        """)
    String protectionVersionSha(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("version") String version);

    @Select("""
        SELECT (SELECT COUNT(*) FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=#{table,jdbcType=VARCHAR}
                  AND data_type='varbinary' AND character_maximum_length=256
                  AND ((column_name='bank_account_no' AND COALESCE(generation_expression,'')='')
                    OR (column_name='bank_account_identity' AND extra='STORED GENERATED')))=2
        """)
    boolean hasLegacyShape(@Param("table") String table);

    String BANK_ROWS = """
        SELECT id,bank_account_no AS ciphertext,bank_account_identity AS identity
        FROM `${scope.getTable(access)}` WHERE account_type=0x42414E4B
        """;

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Results(id = "bankAccountProtectedFacts")
    @ConstructorArgs({@Arg(column = "id", javaType = long.class), @Arg(column = "ciphertext", javaType = byte[].class),
        @Arg(column = "identity", javaType = byte[].class)})
    @Select(BANK_ROWS + " AND bank_account_identity=#{identity,jdbcType=BINARY} FOR UPDATE")
    ProtectedAccount findIdentity(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("identity") byte[] identity);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("bankAccountProtectedFacts")
    @Select(BANK_ROWS + " AND id=#{id,jdbcType=BIGINT}")
    ProtectedAccount findById(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("bankAccountProtectedFacts")
    @Select("<script>" + BANK_ROWS + " AND id IN "
        + "<foreach collection='ids' item='id' open='(' close=')' separator=','>#{id,jdbcType=BIGINT}</foreach></script>")
    List<ProtectedAccount> findByIds(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("ids") List<Long> ids);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ConstructorArgs({@Arg(column = "id", javaType = long.class), @Arg(column = "bank", javaType = boolean.class),
        @Arg(column = "text_match", javaType = boolean.class), @Arg(column = "ciphertext", javaType = byte[].class),
        @Arg(column = "identity", javaType = byte[].class)})
    @Select("""
        SELECT id,COALESCE(account_type=0x42414E4B,0) AS bank,
          (COALESCE(LOCATE(#{keyword,jdbcType=VARCHAR},account_name),0)>0
           OR COALESCE(LOCATE(#{keyword,jdbcType=VARCHAR},CONVERT(account_code USING utf8mb4)),0)>0) AS text_match,
          CASE WHEN account_type=0x42414E4B THEN bank_account_no END AS ciphertext,
          CASE WHEN account_type=0x42414E4B THEN bank_account_identity END AS identity
        FROM `${scope.getTable(access)}` WHERE id>#{afterId,jdbcType=BIGINT}
          AND (#{enabled,jdbcType=BOOLEAN} IS NULL OR enabled=#{enabled,jdbcType=BOOLEAN})
        ORDER BY id LIMIT #{limit,jdbcType=INTEGER}
        """)
    List<SearchAccount> searchWindow(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("afterId") long afterId, @Param("keyword") String keyword, @Param("enabled") Boolean enabled,
        @Param("limit") int limit);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @ResultMap("bankAccountProtectedFacts")
    @Select(BANK_ROWS + " AND id<>#{id,jdbcType=BIGINT} ORDER BY id LIMIT 1 FOR UPDATE")
    ProtectedAccount findFirstOther(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("id") long id);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Update("""
        UPDATE `${scope.getTable(access)}`
        SET bank_account_no=#{ciphertext,jdbcType=VARBINARY},bank_account_identity=#{identity,jdbcType=BINARY},
            update_time=update_time
        WHERE id=#{id,jdbcType=BIGINT} AND account_type=0x42414E4B AND revision=1
          AND bank_account_no IS NULL AND bank_account_identity IS NULL
        """)
    int initialize(@Param("scope") FundBusinessScope scope, @Param("access") BusinessTableAccess access,
        @Param("id") long id, @Param("ciphertext") byte[] ciphertext, @Param("identity") byte[] identity);
}
