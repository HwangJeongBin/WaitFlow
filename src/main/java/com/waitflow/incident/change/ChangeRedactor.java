package com.waitflow.incident.change;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 외부로 보내기 전에 비밀값을 가린다. 형식이 뚜렷한 비밀값이 있으면 그 파일의 diff 전체를 빼고, 이름으로
 * 짐작되는 값은 값만 가린다. 줄 번호가 어긋나지 않도록 줄 수는 바꾸지 않는다.
 */
public final class ChangeRedactor {

    private static final String MASK = "***";
    private static final Pattern SENSITIVE_PATH = Pattern.compile(
        "(^|/)\\.env[^/]*$|\\.(pem|key|p12|pfx|jks|keystore)$|(^|/)[^/]*(secret|credential)[^/]*$"
            + "|(^|/)secrets/"
    );
    private static final Pattern SECRET = Pattern.compile(
        "-----BEGIN [A-Z ]*PRIVATE KEY"
            + "|\\bgh[pousr]_[A-Za-z0-9]{20,}|\\bgithub_pat_[A-Za-z0-9_]{20,}"
            + "|\\bsk-ant-[A-Za-z0-9_-]{10,}"
            + "|\\bxox[abeprs]-[A-Za-z0-9-]{10,}|hooks\\.slack\\.com/services/\\w+"
            + "|\\b(AKIA|ASIA)[0-9A-Z]{16}\\b"
            + "|\\bAIza[0-9A-Za-z_-]{35}"
            + "|\\beyJ[\\w-]{8,}\\.eyJ[\\w-]{8,}\\."
    );
    /** 단어 처음에서만 찾는다. 긴 한 줄짜리 파일에서 검사 시간이 길이의 제곱으로 늘지 않게 한다. */
    private static final String NAME =
        "(?<![\\w.-])[\\w.-]*(?:password|passwd|passphrase|secret|token|api[_-]?key|access[_-]?key"
            + "|private[_-]?key|credential)[\\w.-]*";
    private static final String QUOTED = "\"(?:\\\\.|[^\"\\\\\\n])*+\"|'(?:\\\\.|[^'\\\\\\n])*+'";
    private static final Pattern CONFIG_ASSIGNMENT = Pattern.compile(
        "(?i)(" + NAME + "[\"']?[ \\t]*[:=](?!=)[ \\t]*)([^\\n]+)"
    );
    private static final Pattern CODE_ASSIGNMENT = Pattern.compile(
        "(?i)(" + NAME + "[\"']?[ \\t]*[:=](?!=)[ \\t]*)(" + QUOTED + "|[^\\s,;]+)"
    );
    private static final Pattern ARGUMENT = Pattern.compile(
        "(?i)(" + NAME + "[\"']?[ \\t]*[(,][ \\t]*)(" + QUOTED + ")"
    );
    private static final Pattern XML = Pattern.compile("(?i)(<" + NAME + ">)[^<\\n]*");
    private static final Pattern URL_ACCOUNT = Pattern.compile("(://)[^/\\s:@\"']*:[^/\\s@\"']+@");
    private static final Pattern AUTHORIZATION = Pattern.compile(
        "(?i)\\b(bearer|basic)[ \\t]+[A-Za-z0-9._~+/-]{8,}=*"
    );
    private static final Pattern CONFIG_FILE = Pattern.compile(
        "\\.(ya?ml|properties|conf|cfg|ini|toml|env)$|(^|/)dockerfile[^/]*$"
    );
    /** 화면에 보이지 않거나 글의 방향을 바꾸는 문자. 줄바꿈과 탭은 남긴다. */
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cf}\\p{Cc}&&[^\\n\\t]]");

    private ChangeRedactor() {
    }

    public static boolean isSensitivePath(String path) {
        return SENSITIVE_PATH.matcher(path.toLowerCase(Locale.ROOT)).find();
    }

    public static boolean containsSecret(String text) {
        return SECRET.matcher(visible(text)).find();
    }

    public static String visible(String text) {
        return INVISIBLE.matcher(text).replaceAll("");
    }

    /** 제목처럼 한 줄인 문장. 비밀값 형식이 있으면 문장 전체를 가린다. */
    public static String title(String text) {
        return containsSecret(text) ? MASK : mask("", text);
    }

    public static String mask(String path, String text) {
        boolean config = CONFIG_FILE.matcher(path.toLowerCase(Locale.ROOT)).find();
        String masked = visible(text);
        masked = URL_ACCOUNT.matcher(masked).replaceAll("$1" + MASK + "@");
        masked = AUTHORIZATION.matcher(masked).replaceAll("$1 " + MASK);
        masked = XML.matcher(masked).replaceAll("$1" + MASK);
        masked = ARGUMENT.matcher(masked).replaceAll("$1" + MASK);
        return (config ? CONFIG_ASSIGNMENT : CODE_ASSIGNMENT)
            .matcher(masked).replaceAll("$1" + MASK);
    }
}
