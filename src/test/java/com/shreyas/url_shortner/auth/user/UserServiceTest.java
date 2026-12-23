package com.shreyas.url_shortner.auth.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.shreyas.url_shortner.ha.SqlReadinessService;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {
    @Mock
    private UserRepository userRepository;

    @Mock
    private SqlReadinessService sqlReadinessService;

    @InjectMocks
    private UserService userService;

    @Test
    void lookupNormalizesEmailBeforeQueryingRepository() {
        User user = new User();
        user.setEmail("person@example.com");
        when(userRepository.findByEmail("person@example.com")).thenReturn(Optional.of(user));

        Optional<User> result = userService.findByEmail(" Person@Example.com ");

        assertEquals(Optional.of(user), result);
        verify(userRepository).findByEmail("person@example.com");
    }

    @Test
    void saveNormalizesEmailBeforePersisting() {
        User user = new User();
        user.setEmail(" Person@Example.com ");
        when(userRepository.save(user)).thenReturn(user);

        userService.save(user);

        assertEquals("person@example.com", user.getEmail());
        verify(userRepository).save(user);
    }
}
