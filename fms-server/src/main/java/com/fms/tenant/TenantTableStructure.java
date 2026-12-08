package com.fms.tenant;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 建表与维护入口共用物理名及自增水位规范化；保留字段、索引和注释差异。 */
final class TenantTableStructure {
    private static final Pattern SHOW_CREATE_HEADER = Pattern.compile(
        "(?is)^(\\s*CREATE\\s+)(?:TEMPORARY\\s+)?(TABLE\\s+)`([^`]+)`(?=\\s*\\()");
    private static final String NORMALIZED_TABLE_NAME = "`<table>`";

    private TenantTableStructure() {}

    static String canonicalShowCreate(String showSql, String expectedName) {
        Matcher header = SHOW_CREATE_HEADER.matcher(showSql);
        if (!header.find() || !expectedName.equals(header.group(3))) {
            throw new TenantLifecycleFenceException("企业表组结构读取失败");
        }
        String canonical = header.group(1) + header.group(2) + NORMALIZED_TABLE_NAME
            + showSql.substring(header.end());
        int definitionEnd = tableDefinitionEnd(canonical);
        String definition = canonical.substring(0, definitionEnd + 1);
        String options = canonical.substring(definitionEnd + 1);
        return definition + withoutAutoIncrementWatermark(options);
    }

    private static int tableDefinitionEnd(String sql) {
        int open = sql.indexOf('(');
        if (open < 0) throw new TenantLifecycleFenceException("企业表组结构读取失败");
        int depth = 0;
        char quote = 0;
        boolean escaped = false;
        for (int index = open; index < sql.length(); index++) {
            char value = sql.charAt(index);
            if (quote != 0) {
                if (escaped) escaped = false;
                else if (value == '\\' && quote != '`') escaped = true;
                else if (value == quote) {
                    if (index + 1 < sql.length() && sql.charAt(index + 1) == quote) index++;
                    else quote = 0;
                } else if (value == '`' && quote == '`' && index + 1 < sql.length()
                    && sql.charAt(index + 1) == '`') {
                    index++;
                }
                continue;
            }
            if (value == '\'' || value == '"' || value == '`') {
                quote = value;
            } else if (value == '(') {
                depth++;
            } else if (value == ')' && --depth == 0) {
                return index;
            }
        }
        throw new TenantLifecycleFenceException("企业表组结构读取失败");
    }

    private static String withoutAutoIncrementWatermark(String options) {
        StringBuilder result = new StringBuilder(options.length());
        char quote = 0;
        boolean escaped = false;
        for (int index = 0; index < options.length();) {
            char value = options.charAt(index);
            if (quote != 0) {
                result.append(value);
                index++;
                if (escaped) escaped = false;
                else if (value == '\\' && quote != '`') escaped = true;
                else if (value == quote) {
                    if (index < options.length() && options.charAt(index) == quote) {
                        result.append(options.charAt(index++));
                    } else {
                        quote = 0;
                    }
                } else if (value == '`' && quote == '`' && index < options.length()
                    && options.charAt(index) == '`') {
                    result.append(options.charAt(index++));
                }
                continue;
            }
            if (value == '\'' || value == '"' || value == '`') {
                quote = value;
                result.append(value);
                index++;
                continue;
            }
            int optionEnd = autoIncrementOptionEnd(options, index);
            if (optionEnd >= 0) {
                if (result.length() > 0 && Character.isWhitespace(result.charAt(result.length() - 1))) {
                    result.setLength(result.length() - 1);
                }
                index = optionEnd;
            } else {
                result.append(value);
                index++;
            }
        }
        return result.toString();
    }

    private static int autoIncrementOptionEnd(String options, int start) {
        String token = "AUTO_INCREMENT";
        int end = start + token.length();
        if (end > options.length() || !options.regionMatches(true, start, token, 0, token.length())
            || (start > 0 && isIdentifierPart(options.charAt(start - 1)))
            || (end < options.length() && isIdentifierPart(options.charAt(end)))) return -1;
        int cursor = end;
        while (cursor < options.length() && Character.isWhitespace(options.charAt(cursor))) cursor++;
        if (cursor >= options.length() || options.charAt(cursor++) != '=') return -1;
        while (cursor < options.length() && Character.isWhitespace(options.charAt(cursor))) cursor++;
        int digitsStart = cursor;
        while (cursor < options.length() && Character.isDigit(options.charAt(cursor))) cursor++;
        if (digitsStart == cursor || (cursor < options.length() && isIdentifierPart(options.charAt(cursor)))) return -1;
        return cursor;
    }

    private static boolean isIdentifierPart(char value) {
        return Character.isLetterOrDigit(value) || value == '_';
    }

}
