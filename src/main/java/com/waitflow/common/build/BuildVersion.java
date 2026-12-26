package com.waitflow.common.build;

import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 이미지에 기록된 git sha. 형식이 맞지 않으면 버전을 모르는 것으로 다루고 시작은 막지 않는다. */
@Component
public class BuildVersion {

    private static final Pattern FULL_SHA = Pattern.compile("[0-9a-f]{40}");

    private final String gitSha;

    public BuildVersion(@Value("${waitflow.build.git-sha:}") String gitSha) {
        String value = gitSha.trim();
        this.gitSha = FULL_SHA.matcher(value).matches() ? value : null;
    }

    public Optional<String> gitSha() {
        return Optional.ofNullable(gitSha);
    }
}
