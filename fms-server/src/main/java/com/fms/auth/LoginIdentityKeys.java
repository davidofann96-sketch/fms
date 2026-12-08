package com.fms.auth;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/** 新身份的用户名与手机号键规则；不解释企业联系方式或旧记录。 */
public final class LoginIdentityKeys {
    public static final String USERNAME_PHONE_VERSION = "U1P1";
    public static final String CURRENT_VERSION = "U1P1E1";

    private LoginIdentityKeys() { }

    public static byte[] username(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_]{1,64}")) {
            throw new IllegalArgumentException("全局用户名格式无效");
        }
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    public static byte[] phone(String value) {
        if (value == null || !value.matches("[0-9]{11}")) {
            throw new IllegalArgumentException("全局认证手机号格式无效");
        }
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    /** 调用方须先完成原单地址格式校验；仅域名ASCII大写转换。 */
    public static byte[] email(String value) {
        if (value == null || value.isEmpty() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException("全局认证邮箱格式无效");
        }
        int split = value.lastIndexOf('@');
        if (split <= 0 || split == value.length() - 1
            || Character.isWhitespace(value.codePointAt(0)) || Character.isSpaceChar(value.codePointAt(0))
            || Character.isWhitespace(value.codePointBefore(value.length())) || Character.isSpaceChar(value.codePointBefore(value.length()))) {
            throw new IllegalArgumentException("全局认证邮箱格式无效");
        }
        StringBuilder key = new StringBuilder(value.substring(0, split + 1));
        for (int i = split + 1; i < value.length(); i++) {
            char c = value.charAt(i);
            key.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
        }
        byte[] bytes = key.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > 256) throw new IllegalArgumentException("全局认证邮箱格式无效");
        return bytes;
    }

    /** 仅比较同一稳定身份已取得的原别名字节；缺失或不一致均不能映射。 */
    public static byte[] requireUnambiguousLegacyUsername(List<byte[]> aliases) {
        if (aliases == null || aliases.isEmpty()) throw new IllegalStateException("历史身份用户名来源缺失");
        byte[] result = null;
        for (byte[] alias : aliases) {
            if (alias == null || alias.length == 0 || alias.length > 256) {
                throw new IllegalStateException("历史身份用户名来源无效");
            }
            String value = new String(alias, StandardCharsets.US_ASCII);
            if (!Arrays.equals(alias, username(value))) throw new IllegalStateException("历史身份用户名无法无损映射");
            if (result != null && !Arrays.equals(result, alias)) {
                throw new IllegalStateException("历史身份用户名来源不一致");
            }
            result = alias.clone();
        }
        assert result != null && result.length <= 256 : "历史身份用户名必须来自完整原字节";
        return result;
    }
}
