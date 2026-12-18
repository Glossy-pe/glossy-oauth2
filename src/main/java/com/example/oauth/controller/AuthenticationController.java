package com.example.oauth.controller;

import com.example.oauth.dto.LoginRequest;
import com.example.oauth.dto.LoginResponse;
import com.example.oauth.dto.TokenResponse;
import com.example.oauth.entity.UserEntity;
import com.example.oauth.service.UserService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.web.client.RestClient;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Set;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * API REST para login personalizado
 * Permite que tu frontend envíe credenciales directamente sin usar el form de Spring Security
 */
@RestController
@RequestMapping("/api/auth")
@CrossOrigin(origins = "*") // Ajusta esto en producción
@RequiredArgsConstructor
public class AuthenticationController {

    private final AuthenticationManager authenticationManager;
    private final UserService userService;
    private final JwtEncoder jwtEncoder;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    @Value("${google.client-id:}")
    private String googleClientId;

    @Value("${app.security.manager-emails:ricardoyalico26@gmail.com,rominagamarra615@gmail.com}")
    private String managerEmails;

    /**
     * Endpoint de login personalizado
     * POST /api/auth/login
     * Body: { "username": "user", "password": "password" }
     */
    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest loginRequest) {
        try {
            // Autenticar usuario
            Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(
                    loginRequest.getUsername(),
                    loginRequest.getPassword()
                )
            );

            // Extraer roles
            String roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.joining(","));

            // Crear respuesta
            UserEntity user = userService.findByUsername(authentication.getName());
            if (!isAllowedManagerEmail(user.getEmail())) {
                throw new BadCredentialsException("Este correo no está autorizado para ingresar al manager");
            }
            if (user.getRoles().contains("CUSTOMER") && !user.getRoles().contains("MANAGER")) {
                throw new BadCredentialsException("Las cuentas de cliente no pueden ingresar como manager");
            }
            return ResponseEntity.ok(loginResponse(user, roles, "Login exitoso"));

        } catch (BadCredentialsException e) {
            Map<String, String> error = new HashMap<>();
            error.put("error", "Credenciales inválidas");
            error.put("message", "Usuario o contraseña incorrectos");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error);
        }
    }

    @PostMapping("/google")
    public ResponseEntity<?> googleLogin(@RequestBody Map<String, String> request) {
        try {
            if (googleClientId.isBlank()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("message", "Google Login no está configurado"));
            String credential = request.get("credential");
            if (credential == null || credential.isBlank()) throw new IllegalArgumentException("Token de Google faltante");

            Map<?, ?> claims = RestClient.create().get()
                    .uri("https://oauth2.googleapis.com/tokeninfo?id_token={token}", credential)
                    .retrieve().body(Map.class);
            if (claims == null || !googleClientId.equals(claims.get("aud"))
                    || !"true".equals(String.valueOf(claims.get("email_verified")))) {
                throw new BadCredentialsException("La cuenta de Google no pudo verificarse");
            }

            String email = String.valueOf(claims.get("email")).trim().toLowerCase();
            if (!isAllowedManagerEmail(email)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "Este correo no está autorizado para ingresar al manager"));
            }
            String name = claims.get("name") == null ? email : String.valueOf(claims.get("name"));
            String googleSubject = String.valueOf(claims.get("sub"));
            UserEntity user = userService.findByGoogleSubject(googleSubject).or(() -> userService.findByEmail(email)).orElseGet(() -> {
                UserEntity created = userService.createUser(email, UUID.randomUUID().toString(), email, Set.of("USER", "MANAGER"));
                created.setPasswordSet(false);
                return created;
            });
            if (user.getRoles().contains("CUSTOMER") && !user.getRoles().contains("MANAGER")) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "Esta cuenta está registrada como cliente y no puede ingresar al manager"));
            }
            user.getRoles().add("MANAGER");
            user.setGoogleSubject(googleSubject);
            if (user.getName() == null || user.getName().isBlank() || user.getName().equals(user.getUsername())) user.setName(name);
            user = userService.save(user);
            String roles = user.getRoles().stream().map(role -> "ROLE_" + role).reduce((a, b) -> a + "," + b).orElse("");
            return ResponseEntity.ok(loginResponse(user, roles, "Login con Google exitoso"));
        } catch (Exception exception) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "No se pudo iniciar sesión con esa cuenta de Google"));
        }
    }

    @PostMapping("/guest/register")
    public ResponseEntity<?> registerGuest(@RequestBody Map<String, String> request) {
        try {
            String name = required(request, "name");
            String email = required(request, "email").toLowerCase();
            String password = required(request, "password");
            if (!email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) throw new IllegalArgumentException("Ingresa un correo válido");
            if (password.length() < 8) throw new IllegalArgumentException("La contraseña debe tener al menos 8 caracteres");

            UserEntity user = userService.createUser(email, password, email, Set.of("CUSTOMER"));
            user.setName(name);
            user.setPhone(trimToNull(request.get("phone")));
            user.setDni(trimToNull(request.get("dni")));
            user.setAddress(trimToNull(request.get("address")));
            user = userService.save(user);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(loginResponse(user, "ROLE_CUSTOMER", "Cuenta creada"));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("message", exception.getMessage()));
        } catch (RuntimeException exception) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", "Ese correo ya tiene una cuenta"));
        }
    }

    @PostMapping("/guest/login")
    public ResponseEntity<?> guestLogin(@RequestBody Map<String, String> request) {
        String email = request.getOrDefault("email", "").trim().toLowerCase();
        UserEntity user = userService.findByEmail(email).orElse(null);
        if (user == null || !user.getRoles().contains("CUSTOMER")
                || !passwordEncoder.matches(request.getOrDefault("password", ""), user.getPassword())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Correo o contraseña incorrectos"));
        }
        return ResponseEntity.ok(loginResponse(user, "ROLE_CUSTOMER", "Inicio de sesión exitoso"));
    }

    @PostMapping("/guest/google")
    public ResponseEntity<?> guestGoogleLogin(@RequestBody Map<String, String> request) {
        try {
            if (googleClientId.isBlank()) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("message", "Google Login no está configurado"));
            String credential = request.get("credential");
            if (credential == null || credential.isBlank()) throw new IllegalArgumentException("Token de Google faltante");

            Map<?, ?> claims = RestClient.create().get()
                    .uri("https://oauth2.googleapis.com/tokeninfo?id_token={token}", credential)
                    .retrieve().body(Map.class);
            if (claims == null || !googleClientId.equals(claims.get("aud"))
                    || !"true".equals(String.valueOf(claims.get("email_verified")))) {
                throw new BadCredentialsException("La cuenta de Google no pudo verificarse");
            }

            String email = String.valueOf(claims.get("email")).trim().toLowerCase();
            String googleSubject = String.valueOf(claims.get("sub"));
            String name = claims.get("name") == null ? email : String.valueOf(claims.get("name"));
            UserEntity user = userService.findByGoogleSubject(googleSubject)
                    .or(() -> userService.findByEmail(email)).orElse(null);
            if (user != null && !user.getRoles().contains("CUSTOMER")) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(Map.of("message", "Ese correo ya pertenece a una cuenta manager. Usa otro correo para tu cuenta cliente."));
            }
            if (user == null) {
                user = userService.createUser(email, UUID.randomUUID().toString(), email, Set.of("CUSTOMER"));
                user.setPasswordSet(false);
            }
            user.setGoogleSubject(googleSubject);
            if (user.getName() == null || user.getName().isBlank() || user.getName().equals(user.getUsername())) user.setName(name);
            user = userService.save(user);
            return ResponseEntity.ok(loginResponse(user, "ROLE_CUSTOMER", "Cuenta de cliente vinculada con Google"));
        } catch (Exception exception) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "No se pudo crear o iniciar la cuenta de cliente con Google"));
        }
    }

    @GetMapping("/guest/profile")
    public ResponseEntity<?> guestProfile(Authentication authentication) {
        UserEntity user = requireGuest(authentication.getName());
        return ResponseEntity.ok(guestProfilePayload(user));
    }

    @PutMapping("/guest/profile")
    public ResponseEntity<?> updateGuestProfile(Authentication authentication, @RequestBody Map<String, String> request) {
        try {
            UserEntity user = requireGuest(authentication.getName());
            user = userService.updateGuestProfile(user.getUsername(), request);
            return ResponseEntity.ok(guestProfilePayload(user));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("message", exception.getMessage()));
        }
    }

    @PutMapping("/guest/password")
    public ResponseEntity<?> changeGuestPassword(Authentication authentication, @RequestBody Map<String, String> request) {
        try {
            UserEntity user = requireGuest(authentication.getName());
            userService.updatePassword(user.getUsername(), request.get("currentPassword"), request.get("newPassword"));
            return ResponseEntity.ok(Map.of("message", "Contraseña actualizada"));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("message", exception.getMessage()));
        }
    }

    @GetMapping("/guest/cart")
    public ResponseEntity<?> getGuestCart(Authentication authentication) {
        UserEntity user = requireGuest(authentication.getName());
        return ResponseEntity.ok(readCart(user.getCartJson()));
    }

    @PutMapping("/guest/cart")
    public ResponseEntity<?> saveGuestCart(Authentication authentication, @RequestBody List<Map<String, Object>> lines) {
        UserEntity user = requireGuest(authentication.getName());
        if (lines == null || lines.size() > 100) {
            return ResponseEntity.badRequest().body(Map.of("message", "El carrito supera el límite permitido"));
        }
        List<Map<String, Object>> safeLines = new ArrayList<>();
        for (Map<String, Object> line : lines) {
            if (line == null) continue;
            Object productId = line.get("productId");
            Object variantId = line.get("variantId");
            Object quantity = line.get("quantity");
            Object audience = line.get("audience");
            if (!(productId instanceof Number) || !(variantId instanceof Number) || !(quantity instanceof Number)
                    || !("retail".equals(audience) || "wholesale".equals(audience))) continue;
            int safeQuantity = ((Number) quantity).intValue();
            if (safeQuantity < 1) continue;
            Map<String, Object> safeLine = new LinkedHashMap<>();
            for (String key : List.of("key", "productId", "productName", "productSlug", "variantId", "toneName",
                    "price", "quantity", "imageUrl", "audience")) {
                if (line.containsKey(key)) safeLine.put(key, line.get(key));
            }
            safeLine.put("quantity", safeQuantity);
            safeLines.add(safeLine);
        }
        try {
            user.setCartJson(objectMapper.writeValueAsString(safeLines));
            userService.save(user);
            return ResponseEntity.ok(safeLines);
        } catch (Exception exception) {
            return ResponseEntity.internalServerError().body(Map.of("message", "No se pudo guardar el carrito"));
        }
    }

    @GetMapping("/manager/guest-customers")
    public ResponseEntity<?> getRegisteredGuestCustomers(Authentication authentication) {
        UserEntity manager = userService.findByUsername(authentication.getName());
        if (!isAllowedManagerEmail(manager.getEmail())) {
            throw new AccessDeniedException("Este correo no está autorizado para ingresar al manager");
        }
        if (manager.getRoles().contains("CUSTOMER") && !manager.getRoles().contains("MANAGER")) {
            throw new AccessDeniedException("Se requiere una cuenta manager");
        }
        if (!manager.getRoles().contains("MANAGER") && !manager.getRoles().contains("USER")) {
            throw new AccessDeniedException("Se requiere una cuenta manager");
        }
        List<Map<String, Object>> customers = userService.findAll().stream()
                .filter(user -> user.getRoles().contains("CUSTOMER"))
                .map(user -> {
                    Map<String, Object> customer = new LinkedHashMap<>();
                    customer.put("username", user.getUsername());
                    customer.put("name", nullToEmpty(user.getName()));
                    customer.put("email", nullToEmpty(user.getEmail()));
                    customer.put("phone", nullToEmpty(user.getPhone()));
                    customer.put("dni", nullToEmpty(user.getDni()));
                    customer.put("address", nullToEmpty(user.getAddress()));
                    customer.put("cart", readCart(user.getCartJson()));
                    return customer;
                }).toList();
        return ResponseEntity.ok(customers);
    }

    @GetMapping("/profile")
    public ResponseEntity<?> profile(Authentication authentication) {
        UserEntity user = userService.findByUsername(authentication.getName());
        return ResponseEntity.ok(profilePayload(user));
    }

    @PutMapping("/profile")
    public ResponseEntity<?> updateProfile(Authentication authentication, @RequestBody Map<String, String> request) {
        try {
            UserEntity currentUser = userService.findByUsername(authentication.getName());
            if (isManagerAccount(currentUser) && !isAllowedManagerEmail(request.get("email"))) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "El correo del manager debe estar en la lista permitida"));
            }
            UserEntity user = userService.updateProfile(authentication.getName(), request.get("name"), request.get("email"));
            return ResponseEntity.ok(profilePayload(user));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("message", exception.getMessage()));
        }
    }

    @PutMapping("/password")
    public ResponseEntity<?> changePassword(Authentication authentication, @RequestBody Map<String, String> request) {
        try {
            UserEntity user = userService.updatePassword(authentication.getName(), request.get("currentPassword"), request.get("newPassword"));
            return ResponseEntity.ok(Map.of("message", "Contraseña actualizada"));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("message", exception.getMessage()));
        }
    }

    private LoginResponse loginResponse(UserEntity user, String roles, String message) {
        Instant now = Instant.now();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).build(),
                JwtClaimsSet.builder().subject(user.getUsername()).issuedAt(now).expiresAt(now.plusSeconds(3600))
                        .claim("scope", roles).claim("email", user.getEmail()).build())).getTokenValue();
        return LoginResponse.builder().username(user.getUsername()).email(user.getEmail())
                .roles(roles).message(message).authenticated(true).accessToken(token).build();
    }

    private Map<String, Object> profilePayload(UserEntity user) {
        return Map.of("username", user.getUsername(), "name", user.getName() == null ? "" : user.getName(), "email", user.getEmail());
    }

    private Map<String, Object> guestProfilePayload(UserEntity user) {
        return Map.of("username", user.getUsername(), "name", nullToEmpty(user.getName()),
                "email", nullToEmpty(user.getEmail()), "phone", nullToEmpty(user.getPhone()),
                "dni", nullToEmpty(user.getDni()), "address", nullToEmpty(user.getAddress()));
    }

    private UserEntity requireGuest(String username) {
        UserEntity user = userService.findByUsername(username);
        if (!user.getRoles().contains("CUSTOMER")) throw new BadCredentialsException("Se requiere una cuenta de cliente");
        return user;
    }

    private String required(Map<String, String> request, String key) {
        String value = request.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("El campo " + key + " es obligatorio");
        return value.trim();
    }

    private String trimToNull(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private String nullToEmpty(String value) { return value == null ? "" : value; }

    private boolean isAllowedManagerEmail(String email) {
        if (email == null || email.isBlank()) return false;
        String normalizedEmail = email.trim().toLowerCase();
        return java.util.Arrays.stream(managerEmails.split(","))
                .map(String::trim).map(String::toLowerCase)
                .anyMatch(normalizedEmail::equals);
    }

    private boolean isManagerAccount(UserEntity user) {
        return user.getRoles().contains("MANAGER")
                || (user.getRoles().contains("USER") && !user.getRoles().contains("CUSTOMER"));
    }

    private List<Map<String, Object>> readCart(String json) {
        try {
            return objectMapper.readValue(json == null || json.isBlank() ? "[]" : json,
                    new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception exception) {
            return List.of();
        }
    }

    /**
     * Endpoint para obtener token OAuth usando credenciales
     * POST /api/auth/token
     * Body: { "username": "user", "password": "password", "client_id": "public-client", "client_secret": "secret" }
     */
    @PostMapping("/token")
    public ResponseEntity<?> getToken(@RequestBody LoginRequest loginRequest) {
        try {
            // Autenticar usuario primero
            Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(
                    loginRequest.getUsername(),
                    loginRequest.getPassword()
                )
            );

            // Aquí deberías generar el token OAuth2 real
            // Por ahora retornamos información básica
            TokenResponse response = TokenResponse.builder()
                .username(authentication.getName())
                .authenticated(true)
                .message("Para obtener un access_token real, usa el endpoint /oauth2/token con client credentials")
                .build();

            return ResponseEntity.ok(response);

        } catch (BadCredentialsException e) {
            Map<String, String> error = new HashMap<>();
            error.put("error", "Credenciales inválidas");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error);
        }
    }

    /**
     * Endpoint para verificar si el usuario está autenticado
     * GET /api/auth/me
     */
    @GetMapping("/me")
    public ResponseEntity<?> getCurrentUser(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "No autenticado"));
        }

        Map<String, Object> user = new HashMap<>();
        user.put("username", authentication.getName());
        user.put("authorities", authentication.getAuthorities());
        user.put("authenticated", true);

        return ResponseEntity.ok(user);
    }

    /**
     * Endpoint de logout
     * POST /api/auth/logout
     */
    @PostMapping("/logout")
    public ResponseEntity<?> logout() {
        return ResponseEntity.ok(Map.of(
            "message", "Sesión cerrada exitosamente",
            "success", true
        ));
    }
}
