package com.mtg.mtgwalletbe.security.api;

import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.security.api.response.CancelLinkResponse;
import com.mtg.mtgwalletbe.security.service.EmailChangeService;
import com.mtg.mtgwalletbe.security.service.EmailVerificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Profile("!disabled-security")
@RestController
@RequestMapping("/email-verification")
@RequiredArgsConstructor
public class EmailVerificationApi {
    private final EmailVerificationService emailVerificationService;
    private final EmailChangeService emailChangeService;

    @PostMapping("/verify/{token}")
    public ResponseEntity<Void> verifyEmail(@PathVariable String token) throws MtgWalletGenericException {
        emailVerificationService.verifyEmail(token);
        return ResponseEntity.ok().build();
    }

    /** Always 200, whatever the username's state. */
    @PostMapping("/resend/{username}")
    public ResponseEntity<Void> resendVerificationEmail(@PathVariable String username) {
        emailVerificationService.resend(username);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/cancel-change/{token}")
    public ResponseEntity<CancelLinkResponse> cancelEmailChange(@PathVariable String token) throws MtgWalletGenericException {
        return ResponseEntity.ok(new CancelLinkResponse(emailChangeService.cancel(token)));
    }
}
