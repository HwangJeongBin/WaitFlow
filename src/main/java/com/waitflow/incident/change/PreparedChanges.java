package com.waitflow.incident.change;

import java.util.Map;
import java.util.Set;

/** AI에 보낼 자료와, 답을 확인할 때 쓰는 Pull Request별 파일과 줄 번호 */
public record PreparedChanges(
    ChangeSet changes,
    ChangeEvidence evidence,
    Map<Integer, Map<String, Set<Integer>>> shownLines
) {

    public boolean showed(int pullRequest, String path, int line) {
        return shownLines.getOrDefault(pullRequest, Map.of())
            .getOrDefault(path, Set.of())
            .contains(line);
    }
}
