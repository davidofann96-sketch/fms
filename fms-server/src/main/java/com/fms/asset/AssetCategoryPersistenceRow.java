package com.fms.asset;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** 资产分类的固定列映射，编码保留精确字节，业务时间保留纳秒。 */
public record AssetCategoryPersistenceRow(
    Long id, byte[] categoryCode, byte[] parentCode, String categoryName, Integer level,
    String sourceType, byte[] originalCategoryCode, byte[] assetSubjectCode,
    byte[] accumulatedDepreciationSubjectCode, byte[] impairmentSubjectCode,
    String defaultMethod, Integer defaultUsefulYears, BigDecimal residualRate,
    Integer status, String createdAt, String updatedAt
) {
    static AssetCategoryPersistenceRow from(AssetCategory value) {
        if (value == null) throw new IllegalArgumentException("资产分类不能为空");
        if (value.categoryId() != 0) AssetStateRowValues.positiveId(value.categoryId(), "资产分类编号", false);
        if (value.residualRate() != null) {
            BigDecimal rate = value.residualRate().setScale(6, RoundingMode.UNNECESSARY);
            if (rate.precision() > 18) throw new IllegalArgumentException("残值率超出字段精度");
        }
        return new AssetCategoryPersistenceRow(
            value.categoryId() == 0 ? null : value.categoryId(), code(value.categoryCode()), code(value.parentCode()),
            value.categoryName(), value.level(), value.sourceType(), code(value.originalCategoryCode()),
            code(value.assetSubjectCode()), code(value.accumulatedDepreciationSubjectCode()),
            code(value.impairmentSubjectCode()), value.defaultMethod(), value.defaultUsefulYears(),
            value.residualRate(), value.enabled() ? 1 : 0, AssetStateRowValues.encodeTime(value.createdAt()),
            AssetStateRowValues.encodeTime(value.updatedAt()));
    }

    AssetCategory category(String tenantCode) {
        AssetStateRowValues.positiveId(id, "资产分类编号", false);
        AssetStateRowValues.flag(status);
        if (categoryCode == null || level == null || defaultUsefulYears == null) {
            throw new IllegalArgumentException("资产分类必要字段缺失");
        }
        return new AssetCategory(id, tenantCode, text(categoryCode), text(parentCode), categoryName,
            level, defaultUsefulYears, residualRate, defaultMethod, text(assetSubjectCode),
            text(accumulatedDepreciationSubjectCode), text(impairmentSubjectCode), status == 1,
            sourceType, text(originalCategoryCode), AssetStateRowValues.time(createdAt),
            AssetStateRowValues.time(updatedAt));
    }

    static byte[] code(String value) {
        if (value == null) return null;
        AssetStateRowValues.text(value, "分类关联编码", false);
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 256) throw new IllegalArgumentException("分类关联编码超出字段容量");
        return bytes;
    }

    private static String text(byte[] value) {
        if (value == null) return null;
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("分类关联编码不是有效UTF-8", invalid);
        }
    }
}

