package com.mtg.mtgwalletbe.security.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.mockito.Mockito.*;

// What a logout ends is covered end to end by AuthFlowIntegrationTest
class LogoutServiceTest {
    private final TrustedDeviceService devices = mock(TrustedDeviceService.class);
    private final LogoutService logoutService = new LogoutService(devices);
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void logout_endsTheSessionOfTheBearerToken() {
        request.addHeader("Authorization", "Bearer access");
        logoutService.logout(request, new MockHttpServletResponse(), null);
        verify(devices).logout("access");
    }

    @Test
    void logout_withoutABearerToken_doesNothing() {
        logoutService.logout(request, new MockHttpServletResponse(), null);
        request.addHeader("Authorization", "Basic x");
        logoutService.logout(request, new MockHttpServletResponse(), null);
        verifyNoInteractions(devices);
    }
}
