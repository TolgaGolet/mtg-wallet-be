package com.mtg.mtgwalletbe.security.service;

import com.mtg.mtgwalletbe.repository.WalletUserRepository;
import com.mtg.mtgwalletbe.repository.UserTokenRepository;
import com.mtg.mtgwalletbe.entity.UserToken;
import com.mtg.mtgwalletbe.entity.TrustedDevice;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.repository.TrustedDeviceRepository;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import com.mtg.mtgwalletbe.service.dto.TrustedDeviceDto;
import com.mtg.mtgwalletbe.util.ClientRequest;
import com.mtg.mtgwalletbe.util.Sha256;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * The browsers a user has logged in from (see TrustedDevice). Each has its own session (UserToken.device), so deleting
 * a device signs it out. Everything that ends sessions locks the user row first (as refresh does), so a refresh running
 * at the same time can't bring the session back.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class TrustedDeviceService {
    public static final int MAX_DEVICES = 10;
    /** Length of a token: 256 random bits in hex. */
    public static final int TOKEN_LENGTH = 64;
    static final Duration MAX_IDLE = Duration.ofDays(90);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final TrustedDeviceRepository repository;
    private final UserTokenRepository userTokenRepository;
    private final WalletUserRepository userRepository;
    private final SecurityAuditService audit;

    /** The user's device with this token. Unknown, expired and other users' tokens are all just no device. */
    public Optional<TrustedDevice> find(Long userId, String token) {
        return token == null ? Optional.empty()
                : repository.findByUserIdAndTokenHash(userId, Sha256.hex(token)).filter(TrustedDeviceService::isUsable);
    }

    /** A trusted device, and its token when it is new (the only time it is readable). */
    public record Trusted(TrustedDevice device, String newToken) {
        @Override
        public String toString() {
            return "Trusted[device=" + device + "]"; // never the token
        }
    }

    /**
     * Call only once the user is fully authenticated. Beyond MAX_DEVICES the least recently used ones are removed.
     */
    public Trusted trust(WalletUser user, String token) {
        lockUser(user.getId());
        Optional<TrustedDevice> known = find(user.getId(), token);
        if (known.isPresent()) {
            markUsed(known.get());
            return new Trusted(known.get(), null);
        }
        List<TrustedDevice> devices = devicesOf(user.getId());
        for (int i = 0; i < devices.size(); i++) { // most recently used first
            if (i >= MAX_DEVICES - 1 || !isUsable(devices.get(i))) {
                delete(devices.get(i));
            }
        }
        byte[] random = new byte[TOKEN_LENGTH / 2];
        RANDOM.nextBytes(random);
        String newToken = HexFormat.of().formatHex(random);
        TrustedDevice device = new TrustedDevice();
        device.setUser(user);
        device.setTokenHash(Sha256.hex(newToken));
        markUsed(device);
        return new Trusted(repository.save(device), newToken);
    }

    /** Ends the session of one device; without a device, the one of tokens from before sessions had one. */
    public void endSession(Long userId, TrustedDevice device) {
        if (device == null) {
            userTokenRepository.deleteWithoutDevice(userId);
        } else {
            userTokenRepository.deleteByDevice(userId, device.getId());
        }
    }

    /** Logout: ends only the session this access or refresh token belongs to. */
    public void logout(String bearerToken) {
        userTokenRepository.findByToken(bearerToken).ifPresent(stored -> {
            Long userId = stored.getUser().getId();
            lockUser(userId);
            endSession(userId, stored.getDevice());
            audit.success(SecurityEventType.LOGOUT, userId);
        });
    }

    /** Removes every device, which signs all of them out. */
    public void revokeAll(WalletUser user) {
        lockUser(user.getId());
        devicesOf(user.getId()).forEach(this::delete);
    }

    /** @param accessToken the caller's own, whose session marks the current device */
    public List<TrustedDeviceDto> list(Long userId, String accessToken) {
        Long currentId = deviceIdOf(currentSession(userId, accessToken));
        return devicesOf(userId).stream()
                .filter(TrustedDeviceService::isUsable)
                .map(device -> new TrustedDeviceDto(device.getId(), device.getUserAgent(),
                        toInstant(device.getCreatedDate()), toInstant(device.getLastUsedAt()), device.getId().equals(currentId)))
                .toList();
    }

    public void remove(Long userId, Long deviceId) throws MtgWalletGenericException {
        lockUser(userId);
        delete(repository.findByIdAndUserId(deviceId, userId)
                .orElseThrow(() -> new MtgWalletGenericException(GenericExceptionMessages.TRUSTED_DEVICE_NOT_FOUND)));
        audit.success(SecurityEventType.TRUSTED_DEVICE_REMOVED, userId);
    }

    /** Removes and signs out everything except the session of this access token. */
    public void removeOthers(Long userId, String accessToken) {
        lockUser(userId);
        Long currentId = deviceIdOf(currentSession(userId, accessToken));
        devicesOf(userId).stream()
                .filter(device -> !device.getId().equals(currentId))
                .forEach(this::delete);
        if (currentId != null) { // null: the current session is the one without a device
            userTokenRepository.deleteWithoutDevice(userId);
        }
        audit.success(SecurityEventType.TRUSTED_DEVICE_REMOVED, userId);
    }

    /** The only way a device is deleted: its tokens go first, so none of them outlives it. */
    private void delete(TrustedDevice device) {
        endSession(device.getUser().getId(), device);
        repository.delete(device);
    }

    private void lockUser(Long userId) {
        userRepository.findByIdForUpdate(userId);
    }

    private List<TrustedDevice> devicesOf(Long userId) {
        return repository.findAllByUserIdOrderByLastUsedAtDescIdDesc(userId);
    }

    private Optional<UserToken> currentSession(Long userId, String accessToken) {
        return accessToken == null ? Optional.empty()
                : userTokenRepository.findByToken(accessToken).filter(token -> token.getUser().getId().equals(userId));
    }

    private static Long deviceIdOf(Optional<UserToken> session) {
        return session.map(UserToken::getDevice).map(TrustedDevice::getId).orElse(null);
    }

    /** On login and on every refresh, so a device in use is neither evicted nor expires. */
    void markUsed(TrustedDevice device) {
        device.setLastUsedAt(LocalDateTime.now());
        device.setUserAgent(ClientRequest.userAgent());
    }

    private static boolean isUsable(TrustedDevice device) {
        return device.getLastUsedAt().isAfter(LocalDateTime.now().minus(MAX_IDLE));
    }

    private static Instant toInstant(LocalDateTime serverTime) {
        return serverTime.atZone(ZoneId.systemDefault()).toInstant();
    }
}
