package com.mtg.mtgwalletbe.service;

import com.mtg.mtgwalletbe.security.service.OneTimeTokenService;
import com.mtg.mtgwalletbe.security.service.BackupCodeService;
import com.mtg.mtgwalletbe.security.service.TwoFactorService;
import com.mtg.mtgwalletbe.security.service.CredentialGuard;
import com.mtg.mtgwalletbe.security.service.EmailChangeService;
import com.mtg.mtgwalletbe.exception.CredentialsRejectedException;
import com.mtg.mtgwalletbe.api.request.DeleteAccountRequest;
import com.mtg.mtgwalletbe.api.request.UpdateSettingsRequest;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.exception.enums.GenericExceptionMessages;
import com.mtg.mtgwalletbe.service.dto.SettingsDto;
import com.mtg.mtgwalletbe.service.dto.WalletUserBasicDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SettingsServiceImplTest {

    @Mock private UserService userService;
    @Mock private EmailChangeService emailChangeService;
    @Mock private CredentialGuard credentialGuard;
    @Mock private TwoFactorService twoFactorService;
    @Mock private com.mtg.mtgwalletbe.security.service.TrustedDeviceService trustedDeviceService;
    @Mock private BackupCodeService backupCodeService;
    @Mock private OneTimeTokenService oneTimeTokenService;
    @org.mockito.Spy private java.util.List<com.mtg.mtgwalletbe.repository.OneTimeTokenRepository<?>> oneTimeTokenRepositories = new java.util.ArrayList<>();
    @Mock private com.mtg.mtgwalletbe.security.audit.SecurityAuditService audit;
    @InjectMocks private SettingsServiceImpl service;

    private static GenericExceptionMessages errorOf(Throwable e) {
        return ((MtgWalletGenericException) e).getError();
    }

    private WalletUser currentUser() {
        WalletUser user = WalletUser.builder().id(1L).email("old@email.com").name("John").surname("Doe").build();
        when(userService.getCurrentUserEntity()).thenReturn(user);
        return user;
    }

    private static UpdateSettingsRequest settings(String email) {
        return UpdateSettingsRequest.builder().email(email).name("John").surname("Doe").currentPassword("pw").verificationCode("123456").build();
    }

    // Regression for SEC-01: the email changed with nothing but a session
    @Test
    void updateSettings_withNewEmail_reauthenticates_beforeRequestingTheChange() throws Exception {
        WalletUser user = currentUser();
        when(twoFactorService.isRequired(user)).thenReturn(true);

        SettingsDto result = service.updateSettings(settings("new@email.com"));

        var order = inOrder(credentialGuard, emailChangeService, userService);
        order.verify(credentialGuard).requirePassword(user, "pw");
        order.verify(credentialGuard).requireSecondFactor(user, "123456");
        order.verify(emailChangeService).request(user, "new@email.com");
        order.verify(userService).updateProfile("John", "Doe");
        assertThat(result.getEmail()).isEqualTo("old@email.com");
    }

    @Test
    void updateSettings_withWrongPassword_changesNothing() throws Exception {
        WalletUser user = currentUser();
        doThrow(new CredentialsRejectedException(GenericExceptionMessages.WRONG_PASSWORD)).when(credentialGuard).requirePassword(user, "pw");

        assertThatThrownBy(() -> service.updateSettings(settings("new@email.com")))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.WRONG_PASSWORD));
        verifyNoInteractions(emailChangeService);
        verify(userService, never()).updateProfile(any(), any());
    }

    @Test
    void updateSettings_withoutEmailChange_needsNoPassword() throws Exception {
        currentUser();

        service.updateSettings(settings("old@email.com"));

        verifyNoInteractions(credentialGuard, emailChangeService);
        verify(userService).updateProfile("John", "Doe");
    }

    @Test
    void updateSettings_withoutAnEmail_keepsTheAddress_andNeedsNoPassword() throws Exception {
        currentUser();

        SettingsDto result = service.updateSettings(settings(null));

        verifyNoInteractions(credentialGuard, emailChangeService);
        verify(userService).updateProfile("John", "Doe");
        assertThat(result.getEmail()).isEqualTo("old@email.com");
    }

    @Test
    void deleteAccount_with2fa_validatesPasswordAndCode() throws Exception {
        WalletUser user = currentUser();
        when(twoFactorService.isRequired(user)).thenReturn(true);

        service.deleteAccount(DeleteAccountRequest.builder().password("password").verificationCode("123456").build());

        verify(credentialGuard).requirePassword(user, "password");
        verify(credentialGuard).requireSecondFactor(user, "123456");
        verify(backupCodeService).deleteAll(user);
        verify(userService).anonymizeCurrentUser();
    }

    @Test
    void deleteAccount_withWrongPassword_isRejectedAndKeepsTheAccount() throws Exception {
        WalletUser user = currentUser();
        doThrow(new CredentialsRejectedException(GenericExceptionMessages.WRONG_PASSWORD)).when(credentialGuard).requirePassword(user, "wrong");

        assertThatThrownBy(() -> service.deleteAccount(DeleteAccountRequest.builder().password("wrong").build()))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.WRONG_PASSWORD));
        verify(userService, never()).anonymizeCurrentUser();
    }

    @Test
    void deleteAccount_with2faAndWrongCode_isRejected() throws Exception {
        WalletUser user = currentUser();
        when(twoFactorService.isRequired(user)).thenReturn(true);
        doThrow(new CredentialsRejectedException(GenericExceptionMessages.INVALID_TOTP_CODE)).when(credentialGuard).requireSecondFactor(user, null);

        assertThatThrownBy(() -> service.deleteAccount(DeleteAccountRequest.builder().password("password").build()))
                .satisfies(e -> assertThat(errorOf(e)).isEqualTo(GenericExceptionMessages.INVALID_TOTP_CODE));
        verify(userService, never()).anonymizeCurrentUser();
    }

    @Test
    void getUserSettings_returnsCurrentUsersSettings() {
        WalletUserBasicDto user = new WalletUserBasicDto();
        user.setEmail("test@email.com");
        user.setName("John");
        user.setSurname("Doe");
        user.setTotpEnabled(true);
        when(userService.getCurrentLoggedInUser()).thenReturn(user);

        SettingsDto result = service.getUserSettings();

        assertThat(result.getEmail()).isEqualTo("test@email.com");
        assertThat(result.getName()).isEqualTo("John");
        assertThat(result.getSurname()).isEqualTo("Doe");
        assertThat(result.getTotpEnabled()).isTrue();
    }
}
