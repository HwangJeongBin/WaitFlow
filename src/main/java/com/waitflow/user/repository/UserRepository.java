package com.waitflow.user.repository;

import com.waitflow.user.domain.User;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByLoginId(String loginId);

    boolean existsByLoginId(String loginId);

    @Query("""
        select user
        from User user
        where user.loginId is null
            or user.loginId = concat('user', cast(user.id as string))
        order by user.id
        """)
    List<User> findDemoAccounts();
}
