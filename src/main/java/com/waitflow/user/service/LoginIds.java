package com.waitflow.user.service;

import java.util.Locale;
import java.util.regex.Pattern;

public final class LoginIds {

    private static final Pattern DEMO_ACCOUNT = Pattern.compile("user[0-9]+");

    private LoginIds() {
    }

    public static String normalize(String loginId) {
        return loginId.trim().toLowerCase(Locale.ROOT);
    }

    static String demoAccount(long userId) {
        return "user" + userId;
    }

    static boolean isReservedForDemo(String normalizedLoginId) {
        return DEMO_ACCOUNT.matcher(normalizedLoginId).matches();
    }
}
