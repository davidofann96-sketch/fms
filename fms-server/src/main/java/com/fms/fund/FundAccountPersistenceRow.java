package com.fms.fund;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;

record FundAccountPersistenceRow(
    Long id,
    byte[] accountCodeBytes,
    String accountName,
    byte[] accountTypeBytes,
    byte[] subjectCodeBytes,
    String subjectName,
    String bankName,
    byte[] bankAccountNoBytes,
    String branchInfo,
    byte[] currencyCodeBytes,
    Integer enabled,
    BigDecimal currentBalance,
    String createdAtText,
    String updatedAtText,
    Long revision
) {
    FundAccountPersistenceRow(Long id, byte[] accountCodeBytes, String accountName, byte[] accountTypeBytes,
        byte[] subjectCodeBytes, String subjectName, String bankName, byte[] bankAccountNoBytes,
        String branchInfo, byte[] currencyCodeBytes, Integer enabled, BigDecimal currentBalance,
        String createdAtText, String updatedAtText) {
        this(id, accountCodeBytes, accountName, accountTypeBytes, subjectCodeBytes, subjectName, bankName,
            bankAccountNoBytes, branchInfo, currencyCodeBytes, enabled, currentBalance, createdAtText, updatedAtText, 1L);
    }

    FundAccountPersistenceRow {
        accountCodeBytes = FundCodeBytes.copy(accountCodeBytes);
        accountTypeBytes = FundCodeBytes.copy(accountTypeBytes);
        subjectCodeBytes = FundCodeBytes.copy(subjectCodeBytes);
        bankAccountNoBytes = FundCodeBytes.copy(bankAccountNoBytes);
        currencyCodeBytes = FundCodeBytes.copy(currencyCodeBytes);
    }

    @Override public byte[] accountCodeBytes() { return FundCodeBytes.copy(accountCodeBytes); }
    @Override public byte[] accountTypeBytes() { return FundCodeBytes.copy(accountTypeBytes); }
    @Override public byte[] subjectCodeBytes() { return FundCodeBytes.copy(subjectCodeBytes); }
    @Override public byte[] bankAccountNoBytes() { return FundCodeBytes.copy(bankAccountNoBytes); }
    @Override public byte[] currencyCodeBytes() { return FundCodeBytes.copy(currencyCodeBytes); }

    FundAccountPersistenceRow checked() {
        if ((id != null && id <= 0) || revision == null || revision <= 0 || !FundCodeBytes.flag(enabled)) throw invalid();
        code(accountCodeBytes, 256);
        code(accountTypeBytes, 256);
        code(subjectCodeBytes, 256);
        if (bankAccountNoBytes != null && bankAccountNoBytes.length > 512) throw invalid();
        code(currencyCodeBytes, 256);
        FundCodeBytes.text(accountName, 0);
        FundCodeBytes.text(subjectName, 0);
        FundCodeBytes.text(bankName, 0);
        FundCodeBytes.text(branchInfo, 0);
        FundCodeBytes.text(createdAtText, 40);
        FundCodeBytes.text(updatedAtText, 40);
        FundCodeBytes.parseTime(createdAtText);
        FundCodeBytes.parseTime(updatedAtText);
        FundCodeBytes.decimal(currentBalance);
        return this;
    }

    FundAccount toAccount(String tenantCode) {
        return toAccount(tenantCode, FundCodeBytes.decode(bankAccountNoBytes));
    }

    FundAccount toAccount(String tenantCode, String verifiedAccountNo) {
        checked();
        if (id == null || id <= 0) throw invalid();
        return new FundAccount(id, tenantCode, decodeAccountCode(accountCodeBytes), accountName,
            FundCodeBytes.decode(accountTypeBytes), FundCodeBytes.decode(subjectCodeBytes), subjectName,
            bankName, verifiedAccountNo, branchInfo, FundCodeBytes.decode(currencyCodeBytes),
            enabled == 1, FundCodeBytes.decimal(currentBalance), FundCodeBytes.parseTime(createdAtText),
            FundCodeBytes.parseTime(updatedAtText), revision);
    }

    static FundAccountPersistenceRow fromAccount(FundAccount account) {
        if (account == null) throw invalid();
        return new FundAccountPersistenceRow(account.accountId() > 0 ? account.accountId() : null,
            encodeAccountCode(account.accountCode()), account.accountName(), FundCodeBytes.encode(account.accountType(), 256),
            FundCodeBytes.encode(account.subjectCode(), 256), account.subjectName(), account.bankName(),
            FundCodeBytes.encode(account.bankAccountNo(), 256), account.branchInfo(), FundCodeBytes.encode(account.currencyCode(), 256),
            account.enabled() ? 1 : 0, FundCodeBytes.decimal(account.currentBalance()),
            FundCodeBytes.timeText(account.createdAt()), FundCodeBytes.timeText(account.updatedAt()), account.revision()).checked();
    }

    FundAccountPersistenceRow withId(long nextId) {
        return new FundAccountPersistenceRow(nextId, accountCodeBytes, accountName, accountTypeBytes, subjectCodeBytes,
            subjectName, bankName, bankAccountNoBytes, branchInfo, currencyCodeBytes, enabled, currentBalance,
            createdAtText, updatedAtText, revision).checked();
    }

    static byte[] encodeAccountCode(String value) { return FundCodeBytes.encode(value, 256); }
    static String decodeAccountCode(byte[] value) { return FundCodeBytes.decode(value); }

    private static void code(byte[] value, int capacity) {
        if (value != null && (value.length > capacity || FundCodeBytes.decode(value) == null)) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金账户存储事实不符合字节容量或完整性约束");
    }
}

final class FundCodeBytes {
    private FundCodeBytes() { }

    static byte[] copy(byte[] value) { return value == null ? null : value.clone(); }

    static byte[] encode(String value, int capacity) {
        if (value == null) return null;
        ByteBuffer encoded = utf8(value);
        if (encoded.remaining() > capacity) throw invalid();
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        return bytes;
    }

    static String decode(byte[] value) {
        if (value == null) return null;
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(value)).toString();
        } catch (CharacterCodingException failure) {
            throw invalid();
        }
    }

    static void text(String value, int maximumCodePoints) {
        if (value == null) return;
        utf8(value);
        if (maximumCodePoints > 0 && value.codePointCount(0, value.length()) > maximumCodePoints) throw invalid();
    }

    static boolean flag(Integer value) { return value != null && (value == 0 || value == 1); }

    static BigDecimal decimal(BigDecimal value) {
        if (value == null) return null;
        try {
            BigDecimal normalized = value.setScale(6, java.math.RoundingMode.UNNECESSARY);
            if (normalized.precision() > 18) throw invalid();
            return normalized;
        } catch (ArithmeticException failure) {
            throw invalid();
        }
    }

    static String timeText(LocalDateTime value) { return value == null ? null : value.toString(); }

    static LocalDateTime parseTime(String value) {
        if (value == null) return null;
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException failure) {
            throw invalid();
        }
    }

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金存储事实不符合UTF-8、容量或字段完整性约束");
    }

    private static ByteBuffer utf8(String value) {
        try {
            return StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value));
        } catch (CharacterCodingException failure) {
            throw invalid();
        }
    }
}
