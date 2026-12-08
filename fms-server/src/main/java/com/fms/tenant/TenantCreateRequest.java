package com.fms.tenant;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.YearMonth;

public record TenantCreateRequest(
    @NotBlank String tenantCode,
    @NotBlank String tenantName,
    String shortName,
    @NotNull AccountingStandard accountingStandard,
    @NotNull CarryForwardMethod carryForwardMethod,
    @NotNull InitializationMode initializationMode,
    String subjectPresetVersionCode,
    @NotBlank @JsonDeserialize(using = CapacityDeserializer.class) String maxUserCount,
    String remark,
    @NotNull @Min(1) @Max(9999) @JsonDeserialize(using = FiscalYearDeserializer.class) Integer bookStartFiscalYear,
    @NotBlank @JsonDeserialize(using = BookkeepingTextDeserializer.class) String bookStartPeriod,
    @NotBlank @JsonDeserialize(using = BookkeepingTextDeserializer.class) String migrationMode,
    @NotBlank @JsonDeserialize(using = BookkeepingTextDeserializer.class) String initializationPackage
) {
    private static final int DIRECTORY_NAME_LENGTH = 128;
    private static final int ADMINISTRATOR_NAME_LENGTH = 64;

    /** 仅保留旧源码构造签名；不推导新建账输入，实际创建仍必须通过完整校验。 */
    public TenantCreateRequest(String tenantCode, String tenantName, String shortName,
        AccountingStandard accountingStandard, CarryForwardMethod carryForwardMethod,
        InitializationMode initializationMode, String subjectPresetVersionCode, int maxUserCount, String remark) {
        this(tenantCode, tenantName, shortName, accountingStandard, carryForwardMethod, initializationMode,
            subjectPresetVersionCode, maxUserCount, remark, null, null, null, null);
    }

    public TenantCreateRequest(String tenantCode, String tenantName, String shortName,
        AccountingStandard accountingStandard, CarryForwardMethod carryForwardMethod,
        InitializationMode initializationMode, String subjectPresetVersionCode, int maxUserCount, String remark,
        Integer bookStartFiscalYear, String bookStartPeriod, String migrationMode, String initializationPackage) {
        this(tenantCode, tenantName, shortName, accountingStandard, carryForwardMethod, initializationMode,
            subjectPresetVersionCode, Integer.toString(maxUserCount), remark, bookStartFiscalYear, bookStartPeriod,
            migrationMode, initializationPackage);
    }

    @JsonIgnore
    @AssertTrue(message = "企业建账输入不完整或不合法")
    public boolean isBookkeepingInputValid() {
        return bookStartFiscalYear != null && bookStartFiscalYear > 0 && bookStartFiscalYear <= 9999
            && bookStartPeriod != null && bookStartPeriod.matches("\\A[1-9][0-9]{3}-(?:0[1-9]|1[0-2])\\z")
            && migrationMode != null && java.util.Set.of("FULL_HISTORY", "BALANCE_MIGRATION").contains(migrationMode)
            && initializationPackage != null && !initializationPackage.isBlank()
            && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(initializationPackage);
    }

    public void requireBookkeepingInputs() {
        if (!isBookkeepingInputValid()) throw new IllegalArgumentException("企业建账输入不完整或不合法");
    }

    void requireDirectoryNames() {
        if (tenantName == null || tenantName.isBlank() || !validDirectoryName(tenantName)) {
            throw new IllegalArgumentException("企业名称须为有效文本且不超过128字");
        }
        if (shortName != null && !validDirectoryName(shortName)) {
            throw new IllegalArgumentException("企业简称须为有效文本且不超过128字");
        }
    }

    void requireCapacity() {
        if (maxUserCount == null || !maxUserCount.matches("0|[1-9][0-9]*")) {
            throw new IllegalArgumentException("最大用户数须为非负整数，0表示不限");
        }
    }

    private static boolean validDirectoryName(String name) {
        return name.codePointCount(0, name.length()) <= DIRECTORY_NAME_LENGTH
            && java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(name);
    }

    @JsonIgnore
    public String initialAdministratorRealName() {
        String name = tenantName + "管理员";
        return name.codePointCount(0, name.length()) <= ADMINISTRATOR_NAME_LENGTH ? name : "公司管理员";
    }

    @JsonIgnore
    YearMonth bookStartMonth() {
        requireBookkeepingInputs();
        return YearMonth.parse(bookStartPeriod);
    }

    public static final class FiscalYearDeserializer extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws java.io.IOException {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                return context.reportInputMismatch(Integer.class, "建账财政年度必须使用整数");
            }
            return parser.getIntValue();
        }
    }

    public static final class BookkeepingTextDeserializer extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws java.io.IOException {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return context.reportInputMismatch(String.class, "建账文本字段必须使用字符串");
            }
            return parser.getText();
        }
    }

    public static final class CapacityDeserializer extends JsonDeserializer<String> {
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws java.io.IOException {
            if (parser.currentToken() != JsonToken.VALUE_STRING && parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                return context.reportInputMismatch(String.class, "最大用户数须为非负整数，0表示不限");
            }
            return parser.getText();
        }
    }
}
