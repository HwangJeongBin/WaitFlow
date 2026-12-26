package com.waitflow.user.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "login_id", length = 30)
    private String loginId;

    @Column(name = "password_hash")
    private String passwordHash;

    protected User() {
    }

    public User(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("User name must not be blank");
        }
        this.name = name;
    }

    public static User register(String name, String loginId, String passwordHash) {
        User user = new User(name);
        user.assignCredentials(loginId, passwordHash);
        return user;
    }

    public void assignCredentials(String loginId, String passwordHash) {
        if (loginId == null || loginId.isBlank()
            || passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("User credentials must not be blank");
        }
        this.loginId = loginId;
        this.passwordHash = passwordHash;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getLoginId() {
        return loginId;
    }

    public String getPasswordHash() {
        return passwordHash;
    }
}
