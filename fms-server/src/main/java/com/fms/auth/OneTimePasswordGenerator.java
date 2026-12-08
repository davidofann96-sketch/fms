package com.fms.auth;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/** 生成只在创建或重置响应中返回一次的随机初始密码。 */
@Component
public class OneTimePasswordGenerator {
    private static final char[] UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ".toCharArray();
    private static final char[] LOWER = "abcdefghijkmnopqrstuvwxyz".toCharArray();
    private static final char[] DIGITS = "23456789".toCharArray();
    private static final char[] ALL = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789".toCharArray();
    private static final int LENGTH = 8;

    private final SecureRandom random = new SecureRandom();

    public String generate() {
        char[] password = new char[LENGTH];
        password[0] = random(UPPER);
        password[1] = random(LOWER);
        password[2] = random(DIGITS);
        for (int index = 3; index < password.length; index += 1) {
            password[index] = random(ALL);
        }
        for (int index = password.length - 1; index > 0; index -= 1) {
            int swap = random.nextInt(index + 1);
            char current = password[index];
            password[index] = password[swap];
            password[swap] = current;
        }
        return new String(password);
    }

    private char random(char[] alphabet) {
        return alphabet[random.nextInt(alphabet.length)];
    }
}
