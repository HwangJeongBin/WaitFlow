package com.waitflow.incident.change;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * diff의 각 줄에 번호를 붙인다. AI가 줄을 정확히 가리키게 하고, 답한 줄이 실제로 보낸 줄인지 확인하는
 * 데 쓴다. 삭제된 줄은 변경 전 번호를 쓴다.
 */
public record NumberedDiff(String text, Set<Integer> lines) {

    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)");

    public static NumberedDiff of(String patch) {
        StringBuilder text = new StringBuilder();
        Set<Integer> lines = new HashSet<>();
        int before = 0;
        int after = 0;
        for (String line : patch.split("\n")) {
            Matcher hunk = HUNK.matcher(line);
            if (hunk.find()) {
                before = Integer.parseInt(hunk.group(1));
                after = Integer.parseInt(hunk.group(2));
                text.append(line).append('\n');
                continue;
            }
            if (line.startsWith("\\")) {
                continue; // "\ No newline at end of file"
            }
            char kind = line.isEmpty() ? ' ' : line.charAt(0);
            int number = kind == '-' ? before : after;
            if (kind != '+') {
                before++;
            }
            if (kind != '-') {
                after++;
            }
            lines.add(number);
            text.append(kind).append(number).append(": ")
                .append(line.isEmpty() ? "" : line.substring(1)).append('\n');
        }
        return new NumberedDiff(text.toString(), Set.copyOf(lines));
    }
}
