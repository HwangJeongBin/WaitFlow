package com.waitflow.user.repository;

import com.waitflow.user.domain.User;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, Long> {

    List<User> findFirst10ByOrderByIdAsc();
}

