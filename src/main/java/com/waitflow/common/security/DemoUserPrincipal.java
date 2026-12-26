package com.waitflow.common.security;

import java.util.Collection;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

public record DemoUserPrincipal(
    long userId,
    String displayName,
    String username,
    String password
) implements UserDetails {

    private static final List<GrantedAuthority> AUTHORITIES =
        List.of(new SimpleGrantedAuthority("ROLE_USER"));

    /** Session에 비밀번호 해시를 남기지 않기 위한 사본을 만든다. */
    DemoUserPrincipal withoutPassword() {
        return new DemoUserPrincipal(userId, displayName, username, null);
    }

    @Override
    public String toString() {
        return "DemoUserPrincipal[userId=" + userId + "]";
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return AUTHORITIES;
    }

    @Override
    public String getPassword() {
        return password;
    }

    @Override
    public String getUsername() {
        return username;
    }
}
