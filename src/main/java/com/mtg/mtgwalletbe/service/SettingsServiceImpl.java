package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.service.dto.TrustedDeviceDto;
import com.mtg.mtgwalletbe.security.service.TrustedDeviceService;
import com.mtg.mtgwalletbe.security.service.OneTimeTokenService;
import com.mtg.mtgwalletbe.security.service.BackupCodeService;
import com.mtg.mtgwalletbe.security.service.TwoFactorService;
import com.mtg.mtgwalletbe.security.service.CredentialGuard;
import com.mtg.mtgwalletbe.security.service.EmailChangeService;
import com.mtg.mtgwalletbe.security.audit.SecurityEventType;
import com.mtg.mtgwalletbe.security.audit.SecurityAuditService;
import com.mtg.mtgwalletbe.repository.OneTimeTokenRepository;
import com.mtg.mtgwalletbe.exception.CredentialsRejectedException;
import com.mtg.mtgwalletbe.api.request.DeleteAccountRequest;
import com.mtg.mtgwalletbe.api.request.UpdateSettingsRequest;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.service.dto.SettingsDto;
import com.mtg.mtgwalletbe.service.dto.WalletUserBasicDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class SettingsServiceImpl implements SettingsService {
    private final UserService userService;
    private final EmailChangeService emailChangeService;
    private final CredentialGuard credentialGuard;
    private final TwoFactorService twoFactorService;
    private final BackupCodeService backupCodeService;
    private final TrustedDeviceService trustedDeviceService;
    private final OneTimeTokenService oneTimeTokenService;
    private final List<OneTimeTokenRepository<?>> oneTimeTokenRepositories; // every kind of emailed token
    private final SecurityAuditService audit;

    @Override
    @Transactional(readOnly = true)
    public SettingsDto getUserSettings() {
        WalletUserBasicDto user = userService.getCurrentLoggedInUser();
        return settingsDto(user.getEmail(), user.getName(), user.getSurname(), user.getTotpEnabled(), user.getPendingEmail());
    }

    @Override
    @Transactional(noRollbackFor = CredentialsRejectedException.class)
    public SettingsDto updateSettings(UpdateSettingsRequest request) throws MtgWalletGenericException {
        WalletUser user = userService.getCurrentUserEntity();
        boolean emailChanged = !Objects.equals(request.getEmail(), user.getEmail());
        if (emailChanged) { // before any write: a rejection commits (CredentialsRejectedException)
            reauthenticate(user, request.getCurrentPassword(), request.getVerificationCode());
            emailChangeService.request(user, request.getEmail());
        }
        userService.updateProfile(request.getName(), request.getSurname());
        return settingsDto(user.getEmail(), user.getName(), user.getSurname(), user.getTotpEnabled(), user.getPendingEmail());
    }

    @Override
    @Transactional(noRollbackFor = CredentialsRejectedException.class)
    public void deleteAccount(DeleteAccountRequest request) throws MtgWalletGenericException {
        WalletUser user = userService.getCurrentUserEntity();
        reauthenticate(user, request.getPassword(), request.getVerificationCode());
        backupCodeService.deleteAll(user);
        trustedDeviceService.revokeAll(user);
        for (OneTimeTokenRepository<?> repository : oneTimeTokenRepositories) {
            oneTimeTokenService.deleteAllOf(repository, user); // no emailed link outlives the account
        }
        userService.anonymizeCurrentUser();
        audit.success(SecurityEventType.ACCOUNT_DELETED, user.getId());
    }

    @Override
    @Transactional(readOnly = true)
    public List<TrustedDeviceDto> getTrustedDevices(String accessToken) {
        return trustedDeviceService.list(userService.getCurrentUserId(), accessToken);
    }

    @Override
    @Transactional
    public void removeTrustedDevice(Long deviceId) throws MtgWalletGenericException {
        trustedDeviceService.remove(userService.getCurrentUserId(), deviceId);
    }

    @Override
    @Transactional
    public void removeOtherTrustedDevices(String accessToken) {
        trustedDeviceService.removeOthers(userService.getCurrentUserId(), accessToken);
    }

    private void reauthenticate(WalletUser user, String password, String verificationCode) throws MtgWalletGenericException {
        credentialGuard.requirePassword(user, password);
        if (twoFactorService.isRequired(user)) {
            credentialGuard.requireSecondFactor(user, verificationCode);
        }
    }

    private static SettingsDto settingsDto(String email, String name, String surname, Boolean totpEnabled, String pendingEmail) {
        return SettingsDto.builder().email(email).name(name).surname(surname).totpEnabled(totpEnabled).pendingEmail(pendingEmail).build();
    }
}
