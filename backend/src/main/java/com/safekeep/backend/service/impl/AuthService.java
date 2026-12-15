package com.safekeep.backend.service.impl;

import com.safekeep.backend.dto.request.LoginRequest;
import com.safekeep.backend.dto.request.RegisterRequest;
import com.safekeep.backend.dto.response.AuthResponse;
import com.safekeep.backend.dto.response.UserProfileResponse;
import com.safekeep.backend.entity.User;
import com.safekeep.backend.enums.AuditEventType;
import com.safekeep.backend.exception.ResourceNotFoundException;
import com.safekeep.backend.repository.UserRepository;
import com.safekeep.backend.scheduler.EmailNotificationService;
import com.safekeep.backend.security.JwtUtil;
import com.safekeep.backend.service.AuditLogService;
import com.safekeep.backend.util.AesEncryptionUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final AuthenticationManager authenticationManager;
    private final UserDetailsService userDetailsService;
    private final AuditLogService auditLogService;
    private final AesEncryptionUtil aesEncryptionUtil;

    private final EmailNotificationService emailNotificationService;

    @org.springframework.beans.factory.annotation.Value("${app.upload.dir:uploads}")
    private String uploadDir = "uploads";

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        java.util.Optional<User> existingUserOpt = userRepository.findByEmail(request.getEmail());
        User user;

        byte[] salt = aesEncryptionUtil.generateSalt();
        // Cryptographically secure 6-digit OTP — full 0-999999 range
        java.security.SecureRandom secureRandom = new java.security.SecureRandom();
        String verificationCode = String.format("%06d", secureRandom.nextInt(1_000_000));
        LocalDateTime tokenExpiry = LocalDateTime.now().plusMinutes(15);

        if (existingUserOpt.isPresent()) {
            user = existingUserOpt.get();
            if (user.getEmailVerified()) {
                throw new IllegalArgumentException("Email already registered");
            }
            // Overwrite unverified user
            user.setFullName(request.getFullName());
            user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
            user.setEncryptedMasterKeySalt(aesEncryptionUtil.toBase64(salt));
            user.setEmailVerificationToken(verificationCode);
            user.setEmailVerificationTokenExpiry(tokenExpiry);
            user.setNextCheckinDeadline(LocalDateTime.now().plusDays(7));
            user.setLastCheckinAt(LocalDateTime.now());
        } else {
            user = User.builder()
                    .fullName(request.getFullName())
                    .email(request.getEmail())
                    .passwordHash(passwordEncoder.encode(request.getPassword()))
                    .encryptedMasterKeySalt(aesEncryptionUtil.toBase64(salt))
                    .nextCheckinDeadline(LocalDateTime.now().plusDays(7))
                    .lastCheckinAt(LocalDateTime.now())
                    .emailVerified(false)
                    .emailVerificationToken(verificationCode)
                    .emailVerificationTokenExpiry(tokenExpiry)
                    .build();
        }

        userRepository.save(user);

        auditLogService.log(user.getId(), AuditEventType.REGISTER, "SYSTEM", "New user registered, pending email verification");
        log.info("New user registered, pending verification: {}", user.getEmail());

        emailNotificationService.sendVerificationEmail(user, verificationCode);

        // We do not return tokens yet because the user cannot log in until they verify their email.
        return AuthResponse.builder()
                .user(mapToProfile(user))
                .build();
    }

    @Transactional
    public AuthResponse login(LoginRequest request, String ipAddress) {
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.getEmail(), request.getPassword()));

        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        if (!user.getEmailVerified()) {
            throw new org.springframework.security.authentication.DisabledException("Please check your email to verify your account before logging in.");
        }

        auditLogService.log(user.getId(), AuditEventType.LOGIN, null, null, "USER", "User logged in", ipAddress);

        UserDetails userDetails = userDetailsService.loadUserByUsername(user.getEmail());
        String accessToken = jwtUtil.generateToken(userDetails, user.getId());
        String refreshToken = jwtUtil.generateRefreshToken(userDetails);

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(86400L)
                .user(mapToProfile(user))
                .build();
    }

    @Transactional
    public AuthResponse verifyEmail(String email, String code) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        if (user.getEmailVerified()) {
            throw new IllegalArgumentException("Email is already verified");
        }

        if (user.getEmailVerificationToken() == null || !user.getEmailVerificationToken().equals(code)) {
            throw new IllegalArgumentException("Invalid verification code");
        }

        // Enforce 15-minute expiry
        if (user.getEmailVerificationTokenExpiry() == null
                || LocalDateTime.now().isAfter(user.getEmailVerificationTokenExpiry())) {
            user.setEmailVerificationToken(null);
            user.setEmailVerificationTokenExpiry(null);
            userRepository.save(user);
            throw new IllegalArgumentException("Verification code has expired. Please register again to receive a new code.");
        }

        user.setEmailVerified(true);
        user.setEmailVerificationToken(null);
        user.setEmailVerificationTokenExpiry(null);
        userRepository.save(user);

        // Send Welcome Email
        emailNotificationService.sendWelcomeEmail(user);
        
        auditLogService.log(user.getId(), AuditEventType.SETTINGS_UPDATED, "USER", "Email verified successfully");

        // Automatically log them in after verifying
        UserDetails userDetails = userDetailsService.loadUserByUsername(user.getEmail());
        String accessToken = jwtUtil.generateToken(userDetails, user.getId());
        String refreshToken = jwtUtil.generateRefreshToken(userDetails);

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(86400L)
                .user(mapToProfile(user))
                .build();
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getProfile(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        return mapToProfile(user);
    }

    @Transactional
    public void deleteUser(UUID userId, String password) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));
        
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new IllegalArgumentException("Incorrect password");
        }
        
        userRepository.deleteById(userId);
    }

    @Transactional
    public UserProfileResponse updateProfile(UUID userId, com.safekeep.backend.dto.request.UpdateProfileRequest request) {
        User user = userRepository.findById(userId).orElseThrow();
        user.setFullName(request.getFullName());
        userRepository.save(user);
        auditLogService.log(userId, AuditEventType.SETTINGS_UPDATED, "USER", "Profile updated");
        return mapToProfile(user);
    }

    @Transactional
    public UserProfileResponse uploadProfilePhoto(UUID userId, org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Please select an image file to upload");
        }
        if (file.getSize() > 5L * 1024 * 1024) {
            throw new IllegalArgumentException("Profile photo must be smaller than 5MB");
        }

        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "";
        String ext = originalName.contains(".")
                ? originalName.substring(originalName.lastIndexOf(".")).toLowerCase()
                : "";
        if (!java.util.Set.of(".jpg", ".jpeg", ".png", ".webp", ".gif").contains(ext)) {
            throw new IllegalArgumentException("Only JPG, PNG, WebP, or GIF images are allowed");
        }

        try {
            User user = userRepository.findById(userId).orElseThrow();
            java.nio.file.Path baseDir = java.nio.file.Paths.get(uploadDir, "profiles").toAbsolutePath().normalize();
            java.nio.file.Files.createDirectories(baseDir);

            // Clean up previous local photo if present
            String oldUrl = user.getProfilePhotoUrl();
            if (oldUrl != null && oldUrl.startsWith("/api/auth/photo/")) {
                String oldFilename = oldUrl.substring("/api/auth/photo/".length());
                java.nio.file.Path oldPath = baseDir.resolve(oldFilename).normalize();
                if (oldPath.startsWith(baseDir)) {
                    java.nio.file.Files.deleteIfExists(oldPath);
                }
            }

            String filename = UUID.randomUUID() + ext;
            java.nio.file.Path targetPath = baseDir.resolve(filename).normalize();
            if (!targetPath.startsWith(baseDir)) {
                throw new IllegalArgumentException("Invalid file path");
            }
            try (java.io.InputStream in = file.getInputStream()) {
                java.nio.file.Files.copy(in, targetPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }

            user.setProfilePhotoUrl("/api/auth/photo/" + filename);
            userRepository.save(user);
            auditLogService.log(userId, AuditEventType.SETTINGS_UPDATED, "USER", "Profile photo updated");
            return mapToProfile(user);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to save photo", e);
        }
    }

    public org.springframework.core.io.Resource getProfilePhoto(String filename) {
        if (filename == null || filename.isBlank() || filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
            throw new ResourceNotFoundException("Invalid photo filename");
        }
        try {
            java.nio.file.Path baseDir = java.nio.file.Paths.get(uploadDir, "profiles").toAbsolutePath().normalize();
            java.nio.file.Path path = baseDir.resolve(filename).normalize();
            if (!path.startsWith(baseDir)) {
                throw new ResourceNotFoundException("Photo not found");
            }
            org.springframework.core.io.Resource resource = new org.springframework.core.io.UrlResource(path.toUri());
            if (resource.exists() && resource.isReadable()) {
                return resource;
            } else {
                throw new ResourceNotFoundException("Photo not found");
            }
        } catch (ResourceNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to read profile photo", e);
        }
    }

    public UserProfileResponse mapToProfile(User user) {
        Long daysUntil = null;
        boolean isOverdue = false;
        
        LocalDateTime lastCheckin = user.getLastCheckinAt() != null ? user.getLastCheckinAt() : user.getCreatedAt();
        if (lastCheckin == null) lastCheckin = LocalDateTime.now();
        
        LocalDateTime nextDeadline = user.getNextCheckinDeadline() != null ? user.getNextCheckinDeadline() : lastCheckin.plusDays(user.getCheckinIntervalDays());

        if (nextDeadline != null) {
            daysUntil = ChronoUnit.DAYS.between(LocalDateTime.now(), nextDeadline);
            isOverdue = daysUntil < 0;
        }

        return UserProfileResponse.builder()
                .id(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .profilePhotoUrl(user.getProfilePhotoUrl())
                .status(user.getStatus())
                .checkinIntervalDays(user.getCheckinIntervalDays())
                .gracePeriodDays(user.getGracePeriodDays())
                .nextCheckinDeadline(nextDeadline)
                .lastCheckinAt(lastCheckin)
                .releasedAt(user.getReleasedAt())
                .emailNotificationsEnabled(user.getEmailNotificationsEnabled())
                .smsNotificationsEnabled(user.getSmsNotificationsEnabled())
                .phoneNumber(user.getPhoneNumber())
                .emailVerified(user.getEmailVerified())
                .daysUntilDeadline(daysUntil)
                .isOverdue(isOverdue)
                .checkinCount(user.getCheckinCount())
                .streakDays(user.getStreakDays())
                .build();
    }

    // ==================== Password Reset Flow ====================

    /**
     * Initiates a password reset. Always returns normally (anti-enumeration).
     * Generates a secure random UUID token, valid for 30 minutes, and emails a reset link.
     */
    @Transactional
    public void forgotPassword(String email) {
        userRepository.findByEmail(email).ifPresent(user -> {
            String token = java.util.UUID.randomUUID().toString();
            user.setPasswordResetToken(token);
            user.setPasswordResetTokenExpiry(LocalDateTime.now().plusMinutes(30));
            userRepository.save(user);
            emailNotificationService.sendPasswordResetEmail(user, token);
            log.info("Password reset token issued for user {}", user.getId());
        });
    }

    /**
     * Resets the password using a valid token sent by email.
     * Validates expiry, re-hashes with Argon2id, then clears the token atomically.
     */
    @Transactional
    public void resetPassword(String token, String newPassword) {
        User user = userRepository.findByPasswordResetToken(token)
                .orElseThrow(() -> new IllegalArgumentException("Invalid or expired password reset link."));

        if (user.getPasswordResetTokenExpiry() == null
                || LocalDateTime.now().isAfter(user.getPasswordResetTokenExpiry())) {
            user.setPasswordResetToken(null);
            user.setPasswordResetTokenExpiry(null);
            userRepository.save(user);
            throw new IllegalArgumentException("This password reset link has expired. Please request a new one.");
        }

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setPasswordResetToken(null);
        user.setPasswordResetTokenExpiry(null);
        userRepository.save(user);

        auditLogService.log(user.getId(), AuditEventType.SETTINGS_UPDATED, "USER", "Password reset via email link");
        log.info("Password successfully reset for user {}", user.getId());
    }
}
