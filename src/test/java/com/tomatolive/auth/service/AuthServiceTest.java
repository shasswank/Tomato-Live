package com.tomatolive.auth.service;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.LoginRequest;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.user.entity.Role;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtService jwtService;

    @InjectMocks
    private AuthService authService;

    @Test
    void register_hashesPasswordNormalizesEmailAndIssuesToken() {
        RegisterRequest request = new RegisterRequest("Anshul", "  Anshul@Example.com ", "password123", Role.CUSTOMER);
        when(userRepository.existsByEmail("anshul@example.com")).thenReturn(false);
        when(passwordEncoder.encode("password123")).thenReturn("$2a$hashed");
        when(userRepository.saveAndFlush(any(User.class))).thenAnswer(invocation -> {
            User u = invocation.getArgument(0);
            ReflectionTestUtils.setField(u, "id", 10L);
            return u;
        });
        when(jwtService.generateToken(any(User.class))).thenReturn("jwt-token");
        when(jwtService.getExpirationSeconds()).thenReturn(86400L);

        AuthResponse response = authService.register(request);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(captor.capture());
        assertEquals("Anshul", captor.getValue().getName());
        assertEquals("anshul@example.com", captor.getValue().getEmail());
        assertEquals("$2a$hashed", captor.getValue().getPasswordHash());
        assertEquals(Role.CUSTOMER, captor.getValue().getRole());

        assertEquals("jwt-token", response.token());
        assertEquals("Bearer", response.tokenType());
        assertEquals(10L, response.userId());
        assertEquals("anshul@example.com", response.email());
        assertEquals(Role.CUSTOMER, response.role());
        assertEquals(86400L, response.expiresInSeconds());
    }

    @Test
    void register_rejectsAdminSelfRegistration() {
        RegisterRequest request = new RegisterRequest("Hacker", "admin@example.com", "password123", Role.ADMIN);

        assertThrows(IllegalArgumentException.class, () -> authService.register(request));
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    void register_rejectsDuplicateEmail() {
        RegisterRequest request = new RegisterRequest("Anshul", "dup@example.com", "password123", Role.RIDER);
        when(userRepository.existsByEmail("dup@example.com")).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> authService.register(request));
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    void register_convertsUniqueConstraintRaceToConflict() {
        RegisterRequest request = new RegisterRequest("Anshul", "race@example.com", "password123", Role.CUSTOMER);
        when(userRepository.existsByEmail("race@example.com")).thenReturn(false);
        when(passwordEncoder.encode("password123")).thenReturn("$2a$hashed");
        when(userRepository.saveAndFlush(any(User.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate email"));

        assertThrows(IllegalStateException.class, () -> authService.register(request));
    }

    @Test
    void login_returnsAuthResponseOnValidCredentials() {
        User user = new User("Anshul", "anshul@example.com", "$2a$hashed", Role.RESTAURANT);
        ReflectionTestUtils.setField(user, "id", 3L);
        when(userRepository.findByEmail("anshul@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("password123", "$2a$hashed")).thenReturn(true);
        when(jwtService.generateToken(user)).thenReturn("signed-jwt");
        when(jwtService.getExpirationSeconds()).thenReturn(86400L);

        AuthResponse response = authService.login(new LoginRequest("  ANSHUL@Example.com ", "password123"));

        assertEquals("signed-jwt", response.token());
        assertEquals(3L, response.userId());
        assertEquals(Role.RESTAURANT, response.role());
    }

    @Test
    void login_rejectsUnknownEmailWithGenericMessage() {
        when(userRepository.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

        BadCredentialsException ex = assertThrows(
                BadCredentialsException.class,
                () -> authService.login(new LoginRequest("nobody@example.com", "password123"))
        );
        assertEquals("Invalid email or password", ex.getMessage());
    }

    @Test
    void login_rejectsWrongPasswordWithGenericMessage() {
        User user = new User("Anshul", "anshul@example.com", "$2a$hashed", Role.CUSTOMER);
        when(userRepository.findByEmail("anshul@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("wrongpass", "$2a$hashed")).thenReturn(false);

        BadCredentialsException ex = assertThrows(
                BadCredentialsException.class,
                () -> authService.login(new LoginRequest("anshul@example.com", "wrongpass"))
        );
        assertEquals("Invalid email or password", ex.getMessage());
    }
}
