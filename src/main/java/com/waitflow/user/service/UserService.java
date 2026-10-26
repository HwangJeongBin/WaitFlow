package com.waitflow.user.service;

import com.waitflow.user.dto.UserResponse;
import com.waitflow.user.repository.UserRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class UserService {

    private final UserRepository userRepository;

    public UserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    public List<UserResponse> getUsers() {
        return userRepository.findFirst10ByOrderByIdAsc()
            .stream()
            .map(UserResponse::from)
            .toList();
    }
}
