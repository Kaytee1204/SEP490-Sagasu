package com.example.base.service.auth;

import com.example.base.dto.account.AccountDto;
import com.example.base.dto.auth.*;
import com.example.base.entity.*;
import com.example.base.exception.AppException;
import com.example.base.exception.ErrorCode;
import com.example.base.mapper.AccountMapper;
import com.example.base.repository.AccountRepository;
import com.example.base.repository.LoginAuditLogRepository;
import com.example.base.repository.OtpChallengeRepository;
import com.example.base.repository.RefreshTokenRepository;
import com.example.base.security.CustomUserDetails;
import com.example.base.security.JwtTokenProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AuthService {

    @Value("${app.auth.test-login-enabled:true}")
    private boolean testLoginEnabled = true;

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final AccountRepository accountRepository;
    private final OtpChallengeRepository otpChallengeRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final LoginAuditLogRepository loginAuditLogRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final AccountMapper accountMapper;
    private final EmailService emailService;

    @Value("${app.jwt.refresh-token-expiration-ms:604800000}")
    private long refreshTokenExpirationMs;

    public AuthService(
            AccountRepository accountRepository,
            OtpChallengeRepository otpChallengeRepository,
            RefreshTokenRepository refreshTokenRepository,
            LoginAuditLogRepository loginAuditLogRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider,
            AccountMapper accountMapper,
            EmailService emailService
    ) {
        this.accountRepository = accountRepository;
        this.otpChallengeRepository = otpChallengeRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.loginAuditLogRepository = loginAuditLogRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.accountMapper = accountMapper;
        this.emailService = emailService;
    }

    @Transactional(noRollbackFor = AppException.class)
    public LoginResponse login(LoginRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();

        // ĐẶC CÁCH DÀNH RIÊNG CHO TÀI KHOẢN "user" / "123" ĐỂ ĐỘI TEST VÀO HỆ THỐNG
        boolean isUserBypass = "user".equalsIgnoreCase(normalizedEmail)
                || "user@gmail.com".equalsIgnoreCase(normalizedEmail)
                || "user@fpt.edu.vn".equalsIgnoreCase(normalizedEmail);

        if (testLoginEnabled && isUserBypass && "123".equals(request.getPassword())) {
            Account userAcc = accountRepository.findByEmailIgnoreCase("user")
                    .or(() -> accountRepository.findByRole(AccountRole.USER).stream().findFirst())
                    .orElseGet(() -> {
                        Account newAcc = new Account();
                        newAcc.setFullName("Người dùng Test (User)");
                        newAcc.setEmail("user");
                        newAcc.setPasswordHash(passwordEncoder.encode("123"));
                        newAcc.setRole(AccountRole.USER);
                        newAcc.setStatus(AccountStatus.ACTIVE);
                        newAcc.setMustChangePassword(false);
                        return accountRepository.save(newAcc);
                    });
            // DaiHV integration: the test-login shortcut must not undo a Manager suspension.
            validateAccountCanAuthenticate(userAcc);
            userAcc.setFailedLoginCount(0);
            userAcc.setLockedUntil(null);
            userAcc.setPasswordHash(passwordEncoder.encode("123"));
            accountRepository.save(userAcc);

            LoginResponse response = issueTokensForAccount(userAcc);
            recordAuditLog(userAcc, "LOGIN_SPECIAL_USER", true, Map.of("role", userAcc.getRole().name()));
            return response;
        }

        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .or(() -> "admin".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByRole(AccountRole.ADMIN).stream().findFirst()
                        : java.util.Optional.empty())
                .or(() -> "user".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByEmailIgnoreCase("user")
                        : java.util.Optional.empty())
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_CREDENTIALS));

        validateAccountCanAuthenticate(account);

        if (!passwordEncoder.matches(request.getPassword(), account.getPasswordHash())) {
            int fails = account.getFailedLoginCount() + 1;
            account.setFailedLoginCount(fails);
            if (fails >= 5) {
                account.setStatus(AccountStatus.SUSPENDED);
                account.setLockedUntil(OffsetDateTime.now().plusYears(100));
                accountRepository.save(account);

                recordAuditLog(account, "ACCOUNT_LOCKED_5_FAILS", false, Map.of("reason", "Failed 5 consecutive login attempts", "failedCount", fails));
                throw new AppException(
                        ErrorCode.ACCOUNT_LOCKED,
                        "Tài khoản đã bị khóa do nhập sai mật khẩu 5 lần liên tiếp."
                );
            }
            accountRepository.save(account);
            recordAuditLog(account, "LOGIN_PASSWORD", false, Map.of("reason", "Wrong password", "failedCount", fails));
            throw new AppException(
                    ErrorCode.INVALID_CREDENTIALS,
                    "Mật khẩu không chính xác. Bạn còn " + (5 - fails) + " lần thử trước khi tài khoản bị khóa."
            );
        }

        account.setFailedLoginCount(0);
        account.setLockedUntil(null);
        accountRepository.save(account);

        // Đăng nhập trực tiếp không cần mã OTP cho tất cả role (chỉ dùng OTP khi Đổi/Quên mật khẩu)

        LoginResponse response = issueTokensForAccount(account);
        recordAuditLog(account, "LOGIN_PASSWORD", true, Map.of("role", account.getRole().name()));
        return response;
    }

    private LoginResponse createOtpLoginResponse(Account account, String auditEvent) {
        SendOtpRequest otpRequest = new SendOtpRequest();
        otpRequest.setEmail(account.getEmail());
        otpRequest.setPurpose(OtpPurpose.LOGIN);
        Map<String, Object> otpResult = sendOtp(otpRequest);

        LoginResponse otpResponse = new LoginResponse();
        otpResponse.setRequiresOtp(true);
        otpResponse.setEmail(account.getEmail());
        otpResponse.setMessage(String.valueOf(
                otpResult.getOrDefault("note", "Mã OTP 6 số đã được gửi tới email " + account.getEmail())
        ));
        recordAuditLog(account, auditEvent, true, Map.of("role", account.getRole().name()));
        return otpResponse;
    }

    @Transactional(noRollbackFor = AppException.class)
    @SuppressWarnings("unchecked")
    public LoginResponse loginWithGoogle(GoogleLoginRequest request) {
        String resolvedEmail = request.getEmail();

        // Nếu FE truyền Google OAuth2 accessToken thật thì xác thực với Google UserInfo API
        if (StringUtils.hasText(request.getAccessToken())) {
            try {
                RestTemplate restTemplate = new RestTemplate();
                HttpHeaders headers = new HttpHeaders();
                headers.setBearerAuth(request.getAccessToken().trim());
                HttpEntity<Void> entity = new HttpEntity<>(headers);
                ResponseEntity<Map> googleRes = restTemplate.exchange(
                        "https://www.googleapis.com/oauth2/v3/userinfo",
                        HttpMethod.GET,
                        entity,
                        Map.class
                );
                Map<String, Object> body = googleRes.getBody();
                if (body != null && body.get("email") != null) {
                    resolvedEmail = String.valueOf(body.get("email"));
                }
            } catch (Exception ex) {
                throw new AppException(ErrorCode.UNAUTHORIZED, "Không thể xác thực phiên Google OAuth: " + ex.getMessage());
            }
        }

        if (!StringUtils.hasText(resolvedEmail)) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Vui lòng chọn hoặc nhập email tài khoản Google");
        }

        String normalizedEmail = resolvedEmail.trim().toLowerCase();
        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new AppException(
                        ErrorCode.ACCOUNT_NOT_FOUND,
                        "Tài khoản Google (" + normalizedEmail + ") chưa được hệ thống cung cấp. Vui lòng liên hệ Quản trị viên!"
                ));

        validateAccountCanAuthenticate(account);

        account.setFailedLoginCount(0);
        account.setLockedUntil(null);
        accountRepository.save(account);

        // Đăng nhập Google trực tiếp không cần mã OTP cho tất cả role

        LoginResponse response = issueTokensForAccount(account);
        recordAuditLog(account, "LOGIN_GOOGLE", true, Map.of("email", account.getEmail(), "role", account.getRole().name()));
        return response;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> getAvailableGoogleAccounts() {
        return accountRepository.findAll().stream()
                .filter(acc -> acc.getStatus() == AccountStatus.ACTIVE
                        && acc.getRole() == AccountRole.USER
                        && StringUtils.hasText(acc.getEmail())
                        && acc.getEmail().contains("@"))
                .map(acc -> Map.<String, Object>of(
                        "id", acc.getId(),
                        "email", acc.getEmail(),
                        "fullName", StringUtils.hasText(acc.getFullName()) ? acc.getFullName() : acc.getEmail(),
                        "role", acc.getRole().name()
                ))
                .toList();
    }

    @Transactional(noRollbackFor = AppException.class)
    public Map<String, Object> requestChangePasswordOtp(RequestChangePasswordOtpRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new AppException(ErrorCode.ACCOUNT_NOT_FOUND));

        validateAccountCanAuthenticate(account);

        if (!passwordEncoder.matches(request.getCurrentPassword(), account.getPasswordHash())) {
            recordAuditLog(account, "CHANGE_PASSWORD_OTP_FAILED", false, Map.of("reason", "Wrong current password"));
            throw new AppException(ErrorCode.INVALID_CREDENTIALS, "Mật khẩu hiện tại không chính xác");
        }

        SendOtpRequest otpRequest = new SendOtpRequest();
        otpRequest.setEmail(normalizedEmail);
        otpRequest.setPurpose(OtpPurpose.CHANGE_PASSWORD);
        return sendOtp(otpRequest);
    }

    @Transactional(noRollbackFor = AppException.class)
    public AccountDto confirmChangePassword(ChangePasswordConfirmRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new AppException(ErrorCode.ACCOUNT_NOT_FOUND));

        validateAccountObjectAndVerifyOtp(account, request.getOtp().trim(), OtpPurpose.CHANGE_PASSWORD);

        if (passwordEncoder.matches(request.getNewPassword(), account.getPasswordHash())) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Mật khẩu mới phải khác mật khẩu hiện tại");
        }

        OffsetDateTime now = OffsetDateTime.now();
        account.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        account.setMustChangePassword(false);
        account.setFailedLoginCount(0);
        account.setLockedUntil(null);
        account.setPasswordChangedAt(now);
        accountRepository.save(account);

        List<RefreshToken> activeTokens = refreshTokenRepository.findByAccount_IdAndRevokedAtIsNull(account.getId());
        for (RefreshToken token : activeTokens) {
            token.setRevokedAt(now);
        }
        refreshTokenRepository.saveAll(activeTokens);

        recordAuditLog(account, "CHANGE_PASSWORD_SUCCESS", true, Map.of("email", account.getEmail()));
        return accountMapper.toDto(account);
    }

    @Transactional(noRollbackFor = AppException.class)
    public Map<String, Object> sendOtp(SendOtpRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        OtpPurpose purpose = request.getPurpose() != null ? request.getPurpose() : OtpPurpose.CHANGE_PASSWORD;

        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .or(() -> "admin".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByRole(AccountRole.ADMIN).stream().findFirst()
                        : java.util.Optional.empty())
                .or(() -> "user".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByEmailIgnoreCase("user")
                        : java.util.Optional.empty())
                .orElseThrow(() -> new AppException(ErrorCode.ACCOUNT_NOT_FOUND));

        if (purpose != OtpPurpose.FORGOT_PASSWORD) {
            validateAccountCanAuthenticate(account);
        } else {
            if (account.getStatus() == AccountStatus.DELETED) {
                throw new AppException(ErrorCode.ACCOUNT_DELETED);
            }
        }

        List<OtpChallenge> openChallenges = otpChallengeRepository
                .findByAccount_IdAndPurposeAndUsedAtIsNullAndRevokedAtIsNull(account.getId(), purpose);
        OffsetDateTime now = OffsetDateTime.now();
        for (OtpChallenge existing : openChallenges) {
            existing.setRevokedAt(now);
        }
        if (!openChallenges.isEmpty()) {
            otpChallengeRepository.saveAllAndFlush(openChallenges);
        }

        String otpCode = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        String otpHash = sha256Hex(otpCode);

        OtpChallenge challenge = new OtpChallenge();
        challenge.setAccount(account);
        challenge.setPurpose(purpose);
        challenge.setOtpHash(otpHash);
        challenge.setCreatedAt(now);
        challenge.setExpiresAt(now.plusMinutes(5));
        challenge.setAttemptCount(0);
        challenge.setMaxAttempts(5);
        otpChallengeRepository.save(challenge);

        boolean emailSent = emailService.sendOtpEmail(account.getEmail(), otpCode, purpose);
        recordAuditLog(account, "OTP_REQUEST_" + purpose.name(), true, Map.of("emailSent", emailSent));

        return Map.of(
                "email", account.getEmail(),
                "purpose", purpose.name(),
                "expiresAt", challenge.getExpiresAt(),
                "emailSent", emailSent,
                "note", emailSent
                        ? "Đã gửi mã OTP 6 số tới Gmail: " + account.getEmail()
                        : "Chưa điền Gmail App Password trong application.yml nên in OTP tại đây để bạn test: " + otpCode
        );
    }

    @Transactional(noRollbackFor = AppException.class)
    public LoginResponse verifyOtp(VerifyOtpRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        OtpPurpose purpose = request.getPurpose() != null ? request.getPurpose() : OtpPurpose.LOGIN;

        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new AppException(ErrorCode.ACCOUNT_NOT_FOUND));

        // GBR-06: chỉ tài khoản được phép đăng nhập mới nhận token qua OTP
        validateAccountCanAuthenticate(account);
        validateAccountObjectAndVerifyOtp(account, request.getOtp().trim(), purpose);

        recordAuditLog(account, "OTP_VERIFY_" + purpose.name(), true, Map.of("purpose", purpose.name()));
        return issueTokensForAccount(account);
    }

    @Transactional(noRollbackFor = AppException.class)
    public Map<String, Object> verifyResetPasswordOtp(VerifyOtpRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .or(() -> "admin".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByRole(AccountRole.ADMIN).stream().findFirst()
                        : java.util.Optional.empty())
                .or(() -> "user".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByEmailIgnoreCase("user")
                        : java.util.Optional.empty())
                .orElseThrow(() -> new AppException(ErrorCode.ACCOUNT_NOT_FOUND));

        if (account.getStatus() == AccountStatus.DELETED) {
            throw new AppException(ErrorCode.ACCOUNT_DELETED);
        }

        OtpChallenge challenge = otpChallengeRepository
                .findFirstByAccount_IdAndPurposeAndUsedAtIsNullAndRevokedAtIsNullOrderByCreatedAtDesc(
                        account.getId(),
                        OtpPurpose.FORGOT_PASSWORD
                )
                .orElseThrow(() -> new AppException(ErrorCode.OTP_NOT_FOUND));

        OffsetDateTime now = OffsetDateTime.now();
        if (challenge.getExpiresAt().isBefore(now)) {
            challenge.setRevokedAt(now);
            otpChallengeRepository.save(challenge);
            throw new AppException(ErrorCode.OTP_EXPIRED);
        }

        if (challenge.getAttemptCount() >= challenge.getMaxAttempts()) {
            challenge.setRevokedAt(now);
            otpChallengeRepository.save(challenge);
            throw new AppException(ErrorCode.OTP_MAX_ATTEMPTS);
        }

        String inputHash = sha256Hex(request.getOtp().trim());
        if (!challenge.getOtpHash().equalsIgnoreCase(inputHash)) {
            int newAttempts = challenge.getAttemptCount() + 1;
            challenge.setAttemptCount(newAttempts);
            if (newAttempts >= challenge.getMaxAttempts()) {
                challenge.setRevokedAt(now);
            }
            otpChallengeRepository.save(challenge);
            recordAuditLog(account, "OTP_VERIFY_FAILED", false, Map.of("purpose", OtpPurpose.FORGOT_PASSWORD.name(), "attempts", newAttempts));
            throw new AppException(ErrorCode.OTP_INVALID);
        }

        recordAuditLog(account, "OTP_VERIFY_SUCCESS", true, Map.of("purpose", OtpPurpose.FORGOT_PASSWORD.name()));
        return Map.of(
                "valid", true,
                "email", account.getEmail(),
                "message", "Mã OTP hợp lệ. Vui lòng chuyển sang bước đặt mật khẩu mới."
        );
    }

    @Transactional(noRollbackFor = AppException.class)
    public Map<String, Object> forgotPassword(ForgotPasswordRequest request) {
        // SRS UC-04 E1: không cho biết email có được đăng ký hay không
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        Map<String, Object> generic = Map.of(
                "email", normalizedEmail,
                "purpose", OtpPurpose.FORGOT_PASSWORD.name(),
                "note", "Nếu email đã được đăng ký, mã OTP (hiệu lực 5 phút) đã được gửi tới email này. Vui lòng kiểm tra hộp thư."
        );
        boolean known = accountRepository.findByEmailIgnoreCase(normalizedEmail).isPresent()
                || "admin".equalsIgnoreCase(normalizedEmail)
                || "user".equalsIgnoreCase(normalizedEmail);
        if (!known) {
            return generic;
        }
        SendOtpRequest otpRequest = new SendOtpRequest();
        otpRequest.setEmail(request.getEmail());
        otpRequest.setPurpose(OtpPurpose.FORGOT_PASSWORD);
        Map<String, Object> result = sendOtp(otpRequest);
        // Chỉ khi chưa cấu hình SMTP (môi trường dev) mới trả ghi chú chứa OTP để test
        return Boolean.TRUE.equals(result.get("emailSent")) ? generic : result;
    }

    @Transactional(noRollbackFor = AppException.class)
    public AccountDto resetPassword(ResetPasswordRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();
        Account account = accountRepository.findByEmailIgnoreCase(normalizedEmail)
                .or(() -> "admin".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByRole(AccountRole.ADMIN).stream().findFirst()
                        : java.util.Optional.empty())
                .or(() -> "user".equalsIgnoreCase(normalizedEmail)
                        ? accountRepository.findByEmailIgnoreCase("user")
                        : java.util.Optional.empty())
                .orElseThrow(() -> new AppException(ErrorCode.ACCOUNT_NOT_FOUND));

        // Kiểm tra OTP nhưng chưa đánh dấu đã dùng: nhập trùng mật khẩu cũ thì vẫn dùng lại OTP được
        OtpChallenge challenge = verifyOtpChallenge(account, request.getOtp().trim(), OtpPurpose.FORGOT_PASSWORD);

        if (passwordEncoder.matches(request.getNewPassword(), account.getPasswordHash())) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Mật khẩu mới phải khác mật khẩu hiện tại");
        }
        challenge.setUsedAt(OffsetDateTime.now());
        otpChallengeRepository.save(challenge);

        // DaiHV integration: reset credentials only unlocks automatic password-failure locks,
        // not an administrative suspension imposed while resolving a report.
        OffsetDateTime now = OffsetDateTime.now();
        boolean passwordFailureLock=account.getFailedLoginCount()>=5 && account.getLockedUntil()!=null;
        account.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        account.setMustChangePassword(false);
        account.setFailedLoginCount(0);
        account.setLockedUntil(null);
        account.setPasswordChangedAt(now);
        if (account.getStatus() == AccountStatus.SUSPENDED && passwordFailureLock) {
            account.setStatus(AccountStatus.ACTIVE);
        }
        accountRepository.save(account);

        List<RefreshToken> activeTokens = refreshTokenRepository.findByAccount_IdAndRevokedAtIsNull(account.getId());
        for (RefreshToken token : activeTokens) {
            token.setRevokedAt(now);
        }
        refreshTokenRepository.saveAll(activeTokens);

        recordAuditLog(account, passwordFailureLock ? "RESET_PASSWORD_AND_UNLOCKED" : "RESET_PASSWORD", true, Map.of("email", account.getEmail()));
        return accountMapper.toDto(account);
    }

    private void validateAccountObjectAndVerifyOtp(Account account, String rawOtp, OtpPurpose purpose) {
        OtpChallenge challenge = verifyOtpChallenge(account, rawOtp, purpose);
        challenge.setUsedAt(OffsetDateTime.now());
        otpChallengeRepository.save(challenge);
    }

    private OtpChallenge verifyOtpChallenge(Account account, String rawOtp, OtpPurpose purpose) {
        OtpChallenge challenge = otpChallengeRepository
                .findFirstByAccount_IdAndPurposeAndUsedAtIsNullAndRevokedAtIsNullOrderByCreatedAtDesc(account.getId(), purpose)
                .orElseThrow(() -> new AppException(ErrorCode.OTP_NOT_FOUND));

        OffsetDateTime now = OffsetDateTime.now();
        if (challenge.getExpiresAt().isBefore(now)) {
            challenge.setRevokedAt(now);
            otpChallengeRepository.save(challenge);
            throw new AppException(ErrorCode.OTP_EXPIRED);
        }

        if (challenge.getAttemptCount() >= challenge.getMaxAttempts()) {
            challenge.setRevokedAt(now);
            otpChallengeRepository.save(challenge);
            throw new AppException(ErrorCode.OTP_MAX_ATTEMPTS);
        }

        String inputHash = sha256Hex(rawOtp);
        if (!challenge.getOtpHash().equalsIgnoreCase(inputHash)) {
            int newAttempts = challenge.getAttemptCount() + 1;
            challenge.setAttemptCount(newAttempts);
            if (newAttempts >= challenge.getMaxAttempts()) {
                challenge.setRevokedAt(now);
            }
            otpChallengeRepository.save(challenge);
            recordAuditLog(account, "OTP_VERIFY_FAILED", false, Map.of("purpose", purpose.name(), "attempts", newAttempts));
            throw new AppException(ErrorCode.OTP_INVALID);
        }
        return challenge;
    }

    private void validateAccountCanAuthenticate(Account account) {
        if (account.getStatus() == AccountStatus.DELETED) {
            throw new AppException(ErrorCode.ACCOUNT_DELETED);
        }
        if (account.getStatus() == AccountStatus.SUSPENDED) {
            throw new AppException(ErrorCode.ACCOUNT_LOCKED, account.getFailedLoginCount()>=5
                    ? "Tài khoản đã bị khóa do nhập sai mật khẩu 5 lần liên tiếp."
                    : "Tài khoản đang bị đình chỉ. Liên hệ văn phòng để được hỗ trợ.");
        }
        // GBR-06: tài khoản chờ kích hoạt chưa được đăng nhập
        if (account.getStatus() == AccountStatus.PENDING_ACTIVATION) {
            throw new AppException(ErrorCode.ACCOUNT_LOCKED, "Tài khoản chưa được kích hoạt. Liên hệ văn phòng để được hỗ trợ.");
        }
        OffsetDateTime now = OffsetDateTime.now();
        if (account.getLockedUntil() != null && account.getLockedUntil().isAfter(now)) {
            throw new AppException(ErrorCode.ACCOUNT_LOCKED, "Tài khoản đang bị khóa.");
        }
        if (account.getValidUntil() != null && account.getValidUntil().isBefore(now)) {
            throw new AppException(ErrorCode.ACCOUNT_EXPIRED);
        }
    }

    private LoginResponse issueTokensForAccount(Account account) {
        CustomUserDetails userDetails = new CustomUserDetails(account);
        String accessToken = jwtTokenProvider.generateAccessToken(userDetails);

        String rawRefreshToken = UUID.randomUUID() + "-" + UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();

        RefreshToken refreshToken = new RefreshToken();
        refreshToken.setAccount(account);
        refreshToken.setTokenHash(sha256Hex(rawRefreshToken));
        refreshToken.setFamilyId(UUID.randomUUID());
        refreshToken.setCreatedAt(now);
        refreshToken.setExpiresAt(now.plusSeconds(refreshTokenExpirationMs / 1000));
        refreshTokenRepository.save(refreshToken);

        return new LoginResponse(accessToken, rawRefreshToken, accountMapper.toDto(account));
    }

    private void recordAuditLog(Account account, String eventType, boolean success, Map<String, Object> details) {
        LoginAuditLog auditLog = new LoginAuditLog();
        auditLog.setAccount(account);
        auditLog.setEventType(eventType);
        auditLog.setSuccess(success);
        auditLog.setDetails(details);
        loginAuditLogRepository.save(auditLog);
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
