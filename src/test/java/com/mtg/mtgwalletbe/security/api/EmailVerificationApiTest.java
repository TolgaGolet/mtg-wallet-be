package com.mtg.mtgwalletbe.security.api;

import com.mtg.mtgwalletbe.security.service.EmailChangeService;
import com.mtg.mtgwalletbe.security.service.EmailVerificationService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;

import static com.mtg.mtgwalletbe.WebLayerTestSupport.mvcFor;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EmailVerificationApiTest {
    private final EmailVerificationService verification = mock(EmailVerificationService.class);
    private final EmailChangeService change = mock(EmailChangeService.class);
    private final MockMvc mvc = mvcFor(new EmailVerificationApi(verification, change));

    @Test
    void resend_passesTheUsername() throws Exception {
        mvc.perform(post("/email-verification/resend/alice")).andExpect(status().isOk());
        verify(verification).resend("alice");
    }

    @Test
    void cancelChange_passesTheToken() throws Exception {
        mvc.perform(post("/email-verification/cancel-change/tok")).andExpect(status().isOk());
        verify(change).cancel("tok");
    }
}
