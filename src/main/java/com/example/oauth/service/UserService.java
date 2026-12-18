package com.example.oauth.service;

import com.example.oauth.entity.UserEntity;
import com.example.oauth.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.List;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public UserEntity createUser(String username, String password, String email, Set<String> roles) {
        if (userRepository.existsByUsername(username)) {
            throw new RuntimeException("Username already exists");
        }
        
        if (userRepository.findByEmailIgnoreCase(email).isPresent()) {
            throw new RuntimeException("Email already exists");
        }

        UserEntity user = new UserEntity();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(password));
        user.setEmail(email);
        user.setName(username);
        user.setEnabled(true);
        user.setRoles(roles != null ? new HashSet<>(roles) : new HashSet<>(Set.of("USER")));

        return userRepository.save(user);
    }

    public UserEntity findByUsername(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("User not found"));
    }

    public Optional<UserEntity> findByEmail(String email) {
        return userRepository.findByEmailIgnoreCase(email);
    }

    public Optional<UserEntity> findByGoogleSubject(String googleSubject) {
        return userRepository.findByGoogleSubject(googleSubject);
    }

    public List<UserEntity> findAll() {
        return userRepository.findAll();
    }

    @Transactional
    public UserEntity save(UserEntity user) {
        return userRepository.save(user);
    }

    @Transactional
    public UserEntity updateProfile(String username, String name, String email) {
        UserEntity user = findByUsername(username);
        String cleanEmail = email == null ? "" : email.trim().toLowerCase();
        if (cleanEmail.isBlank()) throw new IllegalArgumentException("El correo es obligatorio");
        if (userRepository.existsByEmailAndIdNot(cleanEmail, user.getId())) {
            throw new IllegalArgumentException("Ese correo ya está en uso");
        }
        user.setName(name == null || name.isBlank() ? user.getUsername() : name.trim());
        user.setEmail(cleanEmail);
        return userRepository.save(user);
    }

    @Transactional
    public UserEntity updatePassword(String username, String currentPassword, String newPassword) {
        UserEntity user = findByUsername(username);
        if (user.isPasswordSet() && !passwordEncoder.matches(currentPassword == null ? "" : currentPassword, user.getPassword())) {
            throw new IllegalArgumentException("La contraseña actual no es correcta");
        }
        if (newPassword == null || newPassword.length() < 8) {
            throw new IllegalArgumentException("La nueva contraseña debe tener al menos 8 caracteres");
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        user.setPasswordSet(true);
        return userRepository.save(user);
    }

    @Transactional
    public UserEntity updateGuestProfile(String username, java.util.Map<String, String> request) {
        UserEntity user = findByUsername(username);
        String name = request.get("name");
        String email = request.get("email") == null ? "" : request.get("email").trim().toLowerCase();
        if (name == null || name.isBlank()) throw new IllegalArgumentException("El nombre es obligatorio");
        if (!email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) throw new IllegalArgumentException("Ingresa un correo válido");
        if (userRepository.existsByEmailAndIdNot(email, user.getId())) throw new IllegalArgumentException("Ese correo ya está en uso");
        user.setName(name.trim());
        user.setEmail(email);
        user.setPhone(cleanOptional(request.get("phone")));
        user.setDni(cleanOptional(request.get("dni")));
        user.setAddress(cleanOptional(request.get("address")));
        return userRepository.save(user);
    }

    private String cleanOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
