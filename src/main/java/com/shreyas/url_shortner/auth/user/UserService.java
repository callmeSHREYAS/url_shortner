package com.shreyas.url_shortner.auth.user;

import java.util.Locale;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.shreyas.url_shortner.ha.SqlReadinessService;

@Service
public class UserService {
    private final UserRepository userRepository;
    private final SqlReadinessService sqlReadinessService;

    public UserService(UserRepository userRepository, SqlReadinessService sqlReadinessService) {
        this.userRepository = userRepository;
        this.sqlReadinessService = sqlReadinessService;
    }

    @Transactional(readOnly = true)
    public Optional<User> findByEmail(String email) {
        sqlReadinessService.requireReadyForRequest();
        return userRepository.findByEmail(normalizeEmail(email));
    }

    @Transactional(readOnly = true)
    public boolean existsByEmail(String email) {
        sqlReadinessService.requireReadyForRequest();
        return userRepository.existsByEmail(normalizeEmail(email));
    }

    @Transactional(readOnly = true)
    public boolean existsByRole(Role role) {
        sqlReadinessService.requireReadyForRequest();
        return userRepository.existsByRole(role);
    }

    @Transactional
    public User save(User user) {
        sqlReadinessService.requireReadyForRequest();
        user.setEmail(normalizeEmail(user.getEmail()));
        return userRepository.save(user);
    }

    @Transactional(readOnly = true)
    public Optional<User> findById(Long id) {
        sqlReadinessService.requireReadyForRequest();
        return userRepository.findById(id);
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
