package com.mtg.mtgwalletbe.security;

import com.jayway.jsonpath.JsonPath;
import com.mtg.mtgwalletbe.entity.AttemptCounter;
import com.mtg.mtgwalletbe.entity.SecurityEvent;
import com.mtg.mtgwalletbe.entity.UserToken;
import com.mtg.mtgwalletbe.entity.WalletUser;
import com.mtg.mtgwalletbe.enums.TokenType;
import com.mtg.mtgwalletbe.repository.*;
import com.mtg.mtgwalletbe.security.service.CredentialGuard;
import com.mtg.mtgwalletbe.security.service.JwtService;
import com.mtg.mtgwalletbe.security.service.MailThrottleService;
import com.mtg.mtgwalletbe.service.MailService;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.mtg.mtgwalletbe.security.SecurityParams.ERROR_CODE_HEADER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * SEC-01..06, 08, 19: the account flows end to end through the security filter chain and real commits (not
 * @Transactional: what a rejected attempt commits is the point). Emails are captured instead of sent. Each test has
 * its own users.
 */
@SpringBootTest
@ActiveProfiles("unittest")
class AuthFlowIntegrationTest {
    private static final AtomicInteger COUNTER = new AtomicInteger();
    private static final String PASSWORD = "Passw0rd!";
    private static final String WRONG = "Wr0ngPass!";

    record Mail(String to, String subject, String html) {
    }

    @Autowired private WebApplicationContext context;
    @Autowired @Qualifier("springSecurityFilterChain") private Filter springSecurityFilterChain;
    @Autowired private TransactionTemplate tx;
    @Autowired private WalletUserRepository users;
    @Autowired private EmailThrottleRepository throttles;
    @Autowired private TrustedDeviceRepository devices;
    @Autowired private BackupCodeRepository backupCodes;
    @Autowired private SecurityEventRepository events;
    @Autowired private JwtService jwtService;
    @Autowired private MailThrottleService mailThrottle;
    @MockitoBean private MailService mailService;
    @MockitoSpyBean private CredentialGuard credentialGuard;
    @Autowired private jakarta.persistence.EntityManagerFactory entityManagerFactory;
    @Autowired private TransactionRepository transactions;
    @Autowired private AccountRepository accounts;
    @Autowired private PayeeRepository payees;
    @Autowired private UserTokenRepository tokens;

    private final List<Mail> mails = new CopyOnWriteArrayList<>();
    private MockMvc mvc;
    private String name;
    private String email;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(springSecurityFilterChain).build();
        name = "auth" + COUNTER.incrementAndGet();
        email = name + "@example.com";
        doAnswer(inv -> mails.add(new Mail(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)))).when(mailService).send(any(), any(), any());
    }

    // ---- helpers ----

    private ResultActions send(MockHttpServletRequestBuilder request, String body, String bearer) throws Exception {
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        // MockMvc leaves servletPath empty; the JWT filter's whitelist reads it, as in production
        return mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(body.replace('\'', '"'))
                .with(r -> {
                    r.setServletPath(r.getRequestURI());
                    r.setPathInfo(null);
                    return r;
                }));
    }

    private ResultActions call(String path, String body) throws Exception {
        return send(post(path), body, null);
    }

    private static String json(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), path);
    }

    private static void rejected(ResultActions result, String code) throws Exception {
        result.andExpect(header().string(ERROR_CODE_HEADER, code));
    }

    private ResultActions register(String username, String address) throws Exception {
        return call("/auth/register", "{'username':'" + username + "','email':'" + address + "','name':'Name','password':'" + PASSWORD + "'}");
    }

    private ResultActions login(String password) throws Exception {
        return call("/auth/authenticate", "{'username':'" + name + "','password':'" + password + "'}");
    }

    private ResultActions login2fa(String code) throws Exception {
        return call("/auth/totp/verify", "{'username':'" + name + "','password':'" + PASSWORD + "','verificationCode':'" + code + "'}");
    }

    private ResultActions settings(String bearer, String newEmail, String extra) throws Exception {
        return send(post("/settings/update"), "{'email':'" + newEmail + "','name':'Name','surname':'S'" + extra + "}", bearer);
    }

    private ResultActions openSettings(String bearer) throws Exception {
        return send(get("/settings"), "", bearer);
    }

    /** Emails are sent after commit, so they are there when the response is. */
    private String link(String to, String path) {
        Pattern pattern = Pattern.compile("/" + path + "/([0-9a-f-]{36})");
        for (Mail mail : mails.reversed()) {
            Matcher matcher = pattern.matcher(mail.html());
            if (mail.to().equals(to) && matcher.find()) {
                return matcher.group(1);
            }
        }
        throw new AssertionError("no " + path + " link mailed to " + to + " in " + mails.stream().map(Mail::subject).toList());
    }

    private long mailsTo(String to, String subject) {
        return mails.stream().filter(m -> m.to().equals(to) && m.subject().equals(subject)).count();
    }

    private WalletUser user() {
        return users.findByUsername(name).orElseThrow();
    }

    private void change(Consumer<WalletUser> change) {
        tx.executeWithoutResult(status -> change.accept(user()));
    }

    private void forgetCooldowns() {
        throttles.deleteAll();
    }

    /** Registers, verifies and logs in through the API; returns the access token. */
    private String newUser() throws Exception {
        register(name, email).andExpect(status().isOk());
        call("/email-verification/verify/" + link(email, "verify-email"), "").andExpect(status().isOk());
        return json(login(PASSWORD), "$.accessToken");
    }

    private static String totp(String secret) throws Exception {
        return new DefaultCodeGenerator(HashingAlgorithm.SHA1).generate(secret, System.currentTimeMillis() / 1000 / 30);
    }

    private record TwoFactor(String secret, List<String> backupCodes, String bearer) {
    }

    private TwoFactor enable2fa(String bearer) throws Exception {
        String secret = json(send(post("/auth/totp/setup"), "", bearer), "$.secret");
        String body = send(post("/auth/totp/verify-setup"), "{'code':'" + totp(secret) + "','password':'" + PASSWORD + "'}", bearer)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return new TwoFactor(secret, JsonPath.read(body, "$.backupCodes"), JsonPath.read(body, "$.accessToken"));
    }

    private static String wrongCode(String secret) throws Exception {
        long step = System.currentTimeMillis() / 1000 / 30;
        List<String> valid = new ArrayList<>();
        for (long s = step - 3; s <= step + 3; s++) {
            valid.add(new DefaultCodeGenerator(HashingAlgorithm.SHA1).generate(secret, s));
        }
        for (int i = 0; ; i++) {
            String code = "%06d".formatted(i);
            if (!valid.contains(code)) {
                return code;
            }
        }
    }

    // ---- SEC-05 / SEC-08: registration ----

    @Test
    void registration_worksEndToEnd_withoutATokenBeforeVerification() throws Exception {
        register(name, email).andExpect(status().isOk())
                .andExpect(jsonPath("$.emailVerificationRequired").value(true))
                .andExpect(jsonPath("$.accessToken").doesNotExist());
        assertThat(tokens.findAllNotFullyRevokedTokensByUserId(user().getId())).isEmpty();

        rejected(login(PASSWORD), "NOT_VERIFIED_EMAIL");
        rejected(login(WRONG), "BAD_USERNAME_OR_PASSWORD");

        forgetCooldowns(); // a minute later
        String first = link(email, "verify-email");
        call("/email-verification/resend/" + name, "").andExpect(status().isOk());
        String second = link(email, "verify-email");
        assertThat(second).isNotEqualTo(first);
        rejected(call("/email-verification/verify/" + first, ""), "INVALID_EMAIL_VERIFICATION_TOKEN");
        call("/email-verification/verify/" + second, "").andExpect(status().isOk());

        String bearer = json(login(PASSWORD), "$.accessToken");
        openSettings(bearer).andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email));
    }

    @Test
    void tokenOfAnUnverifiedUser_fromBeforeTheFix_is401() throws Exception {
        register(name, email);
        String old = jwtService.generateToken(user());
        tokens.save(UserToken.builder().user(user()).token(old).tokenType(TokenType.BEARER).build());

        openSettings(old).andExpect(status().isUnauthorized());
        send(post("/auth/totp/setup"), "", old).andExpect(status().isUnauthorized());
    }

    @Test
    void resend_answersTheSame_whateverTheUsername() throws Exception {
        newUser();
        for (String username : List.of(name, "ghost" + name)) {
            call("/email-verification/resend/" + username, "").andExpect(status().isOk()).andExpect(content().string(""));
        }
        assertThat(mailsTo(email, "Verify Your Email Address")).isEqualTo(1); // the one from registering
    }

    @Test
    void registeringATakenEmail_answersLikeAFreeOne_andTellsTheOwner() throws Exception {
        newUser();
        String free = register(name + "x", "free" + email).andReturn().getResponse().getContentAsString();
        String taken = register(name + "y", email).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(taken).isEqualTo(free);
        assertThat(users.findByUsername(name + "y")).isEmpty();
        assertThat(mailsTo(email, "You Already Have an Account")).isEqualTo(1);
    }

    // ---- SEC-03: brute force ----

    @Test
    void fiveWrongPasswords_lockTheAccount_andTheCounterSurvivesTheException() throws Exception {
        newUser();
        rejected(login(WRONG), "BAD_USERNAME_OR_PASSWORD");
        assertThat(user().getLoginAttempts().getFailures()).isEqualTo(1);
        String wrongAnswer = "";
        for (int i = 1; i < AttemptCounter.MAX_FAILURES; i++) {
            wrongAnswer = login(WRONG).andReturn().getResponse().getContentAsString();
        }

        String lockedAnswer = login(PASSWORD).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        String unknownAnswer = call("/auth/authenticate", "{'username':'ghost99','password':'" + PASSWORD + "'}").andReturn().getResponse().getContentAsString();
        assertThat(lockedAnswer).isEqualTo(wrongAnswer).isEqualTo(unknownAnswer); // a lock reveals nothing
        assertThat(mailsTo(email, "Too Many Failed Attempts")).isEqualTo(1);

        change(u -> u.getLoginAttempts().setLockedUntil(LocalDateTime.now().minusSeconds(1)));
        login(PASSWORD).andExpect(status().isOk());
        assertThat(user().getLoginAttempts().getLockedUntil()).isNull();
    }

    @Test
    void failuresOutsideTheWindow_dontAddUp_andSuccessResets() throws Exception {
        newUser();
        for (int i = 0; i < 4; i++) {
            login(WRONG);
        }
        change(u -> u.getLoginAttempts().setFailuresSince(LocalDateTime.now().minusMinutes(16)));
        login(WRONG);
        assertThat(user().getLoginAttempts().getFailures()).isEqualTo(1);
        login(PASSWORD).andExpect(status().isOk());
        assertThat(user().getLoginAttempts().getFailures()).isNull();
    }

    @Test
    void parallelGuesses_cantOutrunTheCounter() throws Exception {
        newUser();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> guesses = new ArrayList<>();
            for (int i = 0; i < 24; i++) {
                guesses.add(() -> login(WRONG).andReturn().getResponse().getStatus());
            }
            for (Future<Integer> guess : pool.invokeAll(guesses)) {
                assertThat(guess.get()).isEqualTo(400);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(user().getLoginAttempts().getLockedUntil()).isNotNull();
        assertThat(mailsTo(email, "Too Many Failed Attempts")).isEqualTo(1);
    }

    private ResultActions changePassword(String bearer, String current) throws Exception {
        return send(post("/user/change-password"), "{'currentPassword':'" + current + "','newPassword':'N3wPass-word','confirmPassword':'N3wPass-word'}", bearer);
    }

    @Test
    void wrongPasswordsWhileLoggedIn_lockReauthentication_butNotTheLogin() throws Exception {
        String bearer = newUser();
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            rejected(settings(bearer, "new" + email, ",'currentPassword':'" + WRONG + "'"), "WRONG_PASSWORD");
        }
        settings(bearer, "new" + email, ",'currentPassword':'" + PASSWORD + "'").andExpect(status().isTooManyRequests());
        assertThat(user().getPendingEmail()).isNull();
        changePassword(bearer, PASSWORD).andExpect(status().isTooManyRequests()); // one limit for every such check
        login(PASSWORD).andExpect(status().isOk());
    }

    // Regression: locking the login also stopped a signed-in owner from reacting
    @Test
    void lockedLogin_doesntBlockASignedInOwner() throws Exception {
        String bearer = newUser();
        lockLogin();
        changePassword(bearer, PASSWORD).andExpect(status().isOk());
        login("N3wPass-word").andExpect(status().isOk()); // and the new password lifts the lock
    }

    @Test
    void changePassword_countsWrongPasswordsToo() throws Exception {
        String bearer = newUser();
        rejected(changePassword(bearer, WRONG), "WRONG_PASSWORD");
        assertThat(user().getReauthAttempts().getFailures()).isEqualTo(1);
        changePassword(bearer, PASSWORD).andExpect(status().isOk());
        login("N3wPass-word").andExpect(status().isOk());
    }

    // Regression: every lock sent an email, so five requests per 15 minutes flooded the owner
    @Test
    void repeatedLocks_sendOneEmailADay_butAnotherKindStillSendsItsOwn() throws Exception {
        String bearer = newUser();
        for (int i = 0; i < 3; i++) {
            lockLogin();
            change(u -> u.getLoginAttempts().reset());
        }
        assertThat(mailsTo(email, "Too Many Failed Attempts")).isEqualTo(1);
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            changePassword(bearer, WRONG);
        }
        assertThat(mailsTo(email, "Too Many Failed Attempts")).isEqualTo(2);

        tx.executeWithoutResult(status -> throttles.findByUserIdAndPurpose(user().getId(), "LOGIN_LOCKED").orElseThrow()
                .setLastSentAt(LocalDateTime.now().minusHours(25)));
        lockLogin();
        assertThat(mailsTo(email, "Too Many Failed Attempts")).isEqualTo(3);
    }

    // ---- trusted devices: nobody but the owner can lock the owner's browser ----

    private void lockLogin() throws Exception {
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            login(WRONG);
        }
        assertThat(user().getLoginAttempts().isLocked()).isTrue();
    }

    private ResultActions loginFrom(String device, String password) throws Exception {
        return call("/auth/authenticate", "{'username':'" + name + "','password':'" + password + "','deviceToken':'" + device + "'}");
    }

    /** A complete login in a new browser; returns its device token. */
    private String newDevice() throws Exception {
        return json(login(PASSWORD), "$.deviceToken");
    }

    private void expireDevices() {
        tx.executeWithoutResult(status -> devices.findAllByUserIdOrderByLastUsedAtDescIdDesc(user().getId())
                .forEach(d -> d.setLastUsedAt(LocalDateTime.now().minusDays(91))));
    }

    @Test
    void trustedDevice_logsInWhileAnAttackerLocksTheAccount_unknownOnesDont() throws Exception {
        newUser();
        String device = newDevice();
        lockLogin();

        rejected(login(PASSWORD), "BAD_USERNAME_OR_PASSWORD");
        loginFrom(device, PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.deviceToken").isEmpty()); // known: not reissued
        assertThat(user().getLoginAttempts().isLocked()).isTrue(); // the owner's login doesn't help the attacker
    }

    @Test
    void wrongGuessesFromADevice_lockOnlyThatDevice() throws Exception {
        newUser();
        String device = newDevice();
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            rejected(loginFrom(device, WRONG), "BAD_USERNAME_OR_PASSWORD");
        }
        rejected(loginFrom(device, PASSWORD), "BAD_USERNAME_OR_PASSWORD"); // a stolen token has a limit too
        String other = newDevice();
        loginFrom(other, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void deviceToken_neverReplacesThePasswordOrTheCode() throws Exception {
        String bearer = newUser();
        String device = newDevice();
        rejected(loginFrom(device, WRONG), "BAD_USERNAME_OR_PASSWORD");
        enable2fa(json(loginFrom(device, PASSWORD), "$.accessToken"));
        loginFrom(device, PASSWORD).andExpect(jsonPath("$.totpRequired").value(true)).andExpect(jsonPath("$.accessToken").isEmpty());
    }

    @Test
    void foreignMadeUpAndExpiredTokens_countAsUnknown_withTheSameAnswer() throws Exception {
        newUser();
        String foreign = newDevice();
        name = name + "b";
        email = "b" + email;
        newUser();
        String own = newDevice();
        lockLogin();
        String expected = login(PASSWORD).andReturn().getResponse().getContentAsString();
        for (String token : List.of(foreign, "f".repeat(64), "")) {
            assertThat(loginFrom(token, PASSWORD).andReturn().getResponse().getContentAsString()).isEqualTo(expected);
        }
        expireDevices();
        assertThat(loginFrom(own, PASSWORD).andReturn().getResponse().getContentAsString()).isEqualTo(expected);
        loginFrom("f".repeat(65), PASSWORD).andExpect(status().isBadRequest());
    }

    @Test
    void device_isTrustedOnlyAfterTheSecondFactor_andSurvivesLogoutAndPasswordChange() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        login(PASSWORD).andExpect(jsonPath("$.deviceToken").isEmpty());
        String body = login2fa(totp(twoFactor.secret())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String device = JsonPath.read(body, "$.deviceToken");
        String bearer = JsonPath.read(body, "$.accessToken");
        changePassword(bearer, PASSWORD).andExpect(status().isOk());
        send(post("/auth/logout"), "", bearer);
        lockLogin();
        loginFrom(device, "N3wPass-word").andExpect(jsonPath("$.totpRequired").value(true));
    }

    @Test
    void refresh_trustsNoDevice() throws Exception {
        newUser();
        String refresh = json(login(PASSWORD), "$.refreshToken");
        long before = devices.findAllByUserIdOrderByLastUsedAtDescIdDesc(user().getId()).size();
        send(post("/auth/refresh-token"), "", refresh).andExpect(status().isOk()).andExpect(jsonPath("$.deviceToken").isEmpty());
        assertThat(devices.findAllByUserIdOrderByLastUsedAtDescIdDesc(user().getId())).hasSize((int) before);
    }

    @Test
    void devices_areCapped_droppingTheLeastRecentlyUsed() throws Exception {
        newUser();
        String oldest = newDevice();
        tx.executeWithoutResult(status -> devices.findAllByUserIdOrderByLastUsedAtDescIdDesc(user().getId())
                .forEach(d -> d.setLastUsedAt(LocalDateTime.now().minusDays(2))));
        String newest = null;
        for (int i = 0; i < 10; i++) {
            newest = newDevice();
        }
        assertThat(devices.findAllByUserIdOrderByLastUsedAtDescIdDesc(user().getId())).hasSize(10);
        lockLogin();
        rejected(loginFrom(oldest, PASSWORD), "BAD_USERNAME_OR_PASSWORD");
        loginFrom(newest, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void passwordReset_revokesOldDevices_andLetsTheOwnerInDuringTheAttack() throws Exception {
        newUser();
        String old = newDevice();
        call("/auth/password-reset/request", "{'email':'" + email + "'}");
        String body = reset(link(email, "reset-password"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(name)).andReturn().getResponse().getContentAsString();
        lockLogin(); // the attacker locks it again at once

        rejected(loginFrom(old, "N3wPass-word"), "BAD_USERNAME_OR_PASSWORD");
        loginFrom(JsonPath.read(body, "$.deviceToken"), "N3wPass-word").andExpect(status().isOk());
    }

    private ResultActions listDevices(String bearer) throws Exception {
        return send(get("/settings/trusted-devices"), "", bearer);
    }

    private ResultActions removeOthers(String bearer) throws Exception {
        return send(post("/settings/trusted-devices/remove-others"), "", bearer);
    }

    private ResultActions removeDevice(String bearer, Object id) throws Exception {
        return send(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/settings/trusted-devices/" + id), "", bearer);
    }

    @Test
    void trustedDevices_canBeListedAndRemoved_onlyByTheirOwner() throws Exception {
        newUser();
        String login = login(PASSWORD).andReturn().getResponse().getContentAsString();
        String device = JsonPath.read(login, "$.deviceToken");
        String body = listDevices(JsonPath.read(login, "$.accessToken")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2)) // newUser() logged in once as well
                .andExpect(jsonPath("$[0].current").value(true))
                .andExpect(jsonPath("$[1].current").value(false))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(device).doesNotContainIgnoringCase("token");
        assertThat(JsonPath.<String>read(body, "$[0].lastUsedAt")).matches("\\d{4}-.*Z"); // an instant, not a local time or a number
        Number victimDevice = JsonPath.read(body, "$[0].id");
        String victim = name;

        name = name + "b";
        email = "b" + email;
        String strangersBearer = newUser();
        rejected(removeDevice(strangersBearer, victimDevice), "TRUSTED_DEVICE_NOT_FOUND");
        rejected(removeDevice(strangersBearer, 999999), "TRUSTED_DEVICE_NOT_FOUND");
        listDevices(strangersBearer).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].current").value(true));
        openSettings(JsonPath.read(login, "$.accessToken")).andExpect(status().isOk()); // the stranger signed nobody out
        listDevices(null).andExpect(status().isUnauthorized());

        name = victim;
        removeDevice(JsonPath.read(login, "$.accessToken"), victimDevice).andExpect(status().isNoContent());
        lockLogin();
        rejected(loginFrom(device, PASSWORD), "BAD_USERNAME_OR_PASSWORD");
    }

    @Test
    void removeOthers_keepsOnlyTheCurrentDevice() throws Exception {
        newUser();
        newDevice();
        String login = login(PASSWORD).andReturn().getResponse().getContentAsString();
        removeOthers(JsonPath.read(login, "$.accessToken"))
                .andExpect(status().isNoContent());
        listDevices(JsonPath.read(login, "$.accessToken"))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].current").value(true));
    }

    // ---- independent sessions per device ----

    private record Session(String access, String refresh, String device) {
    }

    private static Session session(ResultActions result, String device) throws Exception {
        String body = result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String newDevice = JsonPath.read(body, "$.deviceToken");
        return new Session(JsonPath.read(body, "$.accessToken"), JsonPath.read(body, "$.refreshToken"), newDevice == null ? device : newDevice);
    }

    /** A login in a browser that was never used before. */
    private Session loginOnNewDevice() throws Exception {
        return session(login(PASSWORD), null);
    }

    private ResultActions refresh(Session session) throws Exception {
        return send(post("/auth/refresh-token"), "", session.refresh());
    }

    private Session refreshed(Session session) throws Exception {
        return session(refresh(session), session.device());
    }

    private void isLoggedIn(Session session) throws Exception {
        openSettings(session.access()).andExpect(status().isOk());
    }

    /** Neither the access token nor the refresh token works any more. */
    private void isSignedOut(Session session) throws Exception {
        openSettings(session.access()).andExpect(status().isUnauthorized());
        refresh(session).andExpect(status().isUnauthorized());
    }

    private Number currentDeviceId(Session session) throws Exception {
        List<Number> ids = JsonPath.read(listDevices(session.access()).andReturn().getResponse().getContentAsString(), "$[?(@.current == true)].id");
        assertThat(ids).hasSize(1);
        return ids.getFirst();
    }

    private long tokenRows() {
        Long id = user().getId();
        return tokens.findAll().stream().filter(t -> t.getUser().getId().equals(id)).count();
    }

    // Regression: logging in on the laptop signed the phone out, and so did every token refresh
    @Test
    void phoneAndLaptop_stayLoggedIn_throughLoginsAndRefreshes() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        isLoggedIn(phone);
        isLoggedIn(laptop);

        long rows = tokenRows();
        for (int i = 0; i < 5; i++) {
            Session before = phone;
            phone = refreshed(phone);
            isSignedOut(before); // rotation ends the tokens it replaces
            isLoggedIn(laptop);
            laptop = refreshed(laptop);
            isLoggedIn(phone);
        }
        assertThat(tokenRows()).isEqualTo(rows); // and the table doesn't grow
        assertThat(currentDeviceId(phone)).isNotEqualTo(currentDeviceId(laptop));
    }

    @Test
    void loginAgainInTheSameBrowser_replacesOnlyItsOwnSession() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        Session phoneAgain = session(loginFrom(phone.device(), PASSWORD), phone.device());
        isSignedOut(phone);
        isLoggedIn(phoneAgain);
        isLoggedIn(laptop);
    }

    @Test
    void logout_endsOnlyThisDevicesSession_alsoWithTheRefreshToken() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session tablet = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        send(post("/auth/logout"), "", phone.access());
        send(post("/auth/logout"), "", tablet.refresh());
        isSignedOut(phone);
        isSignedOut(tablet);
        isLoggedIn(laptop);
    }

    // Regression: removing a device left it logged in
    @Test
    void removingADevice_signsItOutAtOnce_andNoOther() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        removeDevice(laptop.access(), currentDeviceId(phone)).andExpect(status().isNoContent());
        isSignedOut(phone);
        isLoggedIn(laptop);
        isLoggedIn(refreshed(laptop));
    }

    @Test
    void removingTheCurrentDevice_signsOutThisSession() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        removeDevice(laptop.access(), currentDeviceId(laptop)).andExpect(status().isNoContent());
        isSignedOut(laptop);
        isLoggedIn(phone);
    }

    private Session sessionWithoutDevice() {
        Session old = new Session(jwtService.generateToken(user()), jwtService.generateRefreshToken(user()), null);
        tokens.save(UserToken.builder().user(user()).token(old.access()).tokenType(TokenType.BEARER).build());
        tokens.save(UserToken.builder().user(user()).token(old.refresh()).tokenType(TokenType.REFRESH).build());
        return old;
    }

    @Test
    void removeOthers_signsOutEveryOtherDevice_andTokensWithoutOne() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session old = sessionWithoutDevice();
        Session laptop = loginOnNewDevice();
        removeOthers(laptop.access()).andExpect(status().isNoContent());
        isSignedOut(phone);
        isSignedOut(old);
        isLoggedIn(laptop);
    }

    @Test
    void sessionsFromBeforeDevices_keepWorking_refresh_andLogOut() throws Exception {
        newUser();
        Session old = sessionWithoutDevice();
        Session laptop = loginOnNewDevice();
        isLoggedIn(old);
        Session next = refreshed(old);
        isSignedOut(old);
        isLoggedIn(next);
        listDevices(next.access()).andExpect(status().isOk()).andExpect(jsonPath("$[?(@.current == true)]").isEmpty());
        removeOthers(next.access()).andExpect(status().isNoContent());
        isLoggedIn(next); // its own session stays
        isSignedOut(laptop);
        send(post("/auth/logout"), "", next.access());
        isSignedOut(next);
    }

    private void agedDevices(int days) {
        tx.executeWithoutResult(status -> devices.findAllByUserIdOrderByLastUsedAtDescIdDesc(user().getId())
                .forEach(d -> d.setLastUsedAt(LocalDateTime.now().minusDays(days))));
    }

    @Test
    void eleventhDevice_signsOutTheLeastRecentlyActive_notOneThatKeepsRefreshing() throws Exception {
        newUser();
        Session active = loginOnNewDevice(); // the older login: only refreshing keeps it ahead of the idle one
        Session idle = loginOnNewDevice();
        agedDevices(3);
        active = refreshed(active);
        for (int i = 0; i < 9; i++) {
            loginOnNewDevice();
        }
        isSignedOut(idle);
        isLoggedIn(active);
        assertThat(tokenRows()).isLessThanOrEqualTo(20);
    }

    @Test
    void refreshToken_worksOnce_alsoInParallel() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session next = refreshed(phone);
        refresh(phone).andExpect(status().isUnauthorized());
        isLoggedIn(next);

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            CyclicBarrier start = new CyclicBarrier(6);
            List<Callable<Integer>> uses = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                uses.add(() -> {
                    start.await();
                    return refresh(next).andReturn().getResponse().getStatus();
                });
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> use : pool.invokeAll(uses)) {
                statuses.add(use.get());
            }
            assertThat(statuses).containsOnlyOnce(200).containsOnly(200, 401);
        } finally {
            pool.shutdownNow();
        }
    }

    // A refresh that has read its token must not bring back a session that is being removed
    @Test
    void refreshDuringRemoval_neverLeavesASession() throws Exception {
        newUser();
        Session laptop = loginOnNewDevice();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 8; i++) {
                Session phone = loginOnNewDevice();
                Number id = currentDeviceId(phone);
                CyclicBarrier start = new CyclicBarrier(2);
                Future<String> refreshing = pool.submit(() -> {
                    start.await();
                    var response = refresh(phone).andReturn().getResponse();
                    return response.getStatus() == 200 ? JsonPath.<String>read(response.getContentAsString(), "$.accessToken") : null;
                });
                Future<Integer> removing = pool.submit(() -> {
                    start.await();
                    return removeDevice(laptop.access(), id).andReturn().getResponse().getStatus();
                });
                assertThat(removing.get()).isEqualTo(204);
                String access = refreshing.get();
                if (access != null) {
                    openSettings(access).andExpect(status().isUnauthorized());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void enabling2fa_signsOutTheOtherDevices_andKeepsThisOne() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        Number laptopId = currentDeviceId(laptop);
        TwoFactor twoFactor = enable2fa(laptop.access());
        isSignedOut(phone);
        isSignedOut(laptop); // replaced by the new tokens
        assertThat(currentDeviceId(new Session(twoFactor.bearer(), null, null))).isEqualTo(laptopId);
    }

    @Test
    void passwordChangeResetAndCancelLinks_signOutEveryDevice() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        requestChange(laptop.access(), "new" + email);
        call("/email-verification/cancel-change/" + link(email, "cancel-email-change"), "").andExpect(status().isOk());
        isSignedOut(phone);
        isSignedOut(laptop);

        phone = loginOnNewDevice();
        laptop = loginOnNewDevice();
        changePassword(laptop.access(), PASSWORD).andExpect(status().isOk());
        isSignedOut(phone);
        isSignedOut(laptop);

        phone = session(login("N3wPass-word"), null);
        call("/auth/password-reset/request", "{'email':'" + email + "'}");
        reset(link(email, "reset-password"), "").andExpect(status().isOk());
        isSignedOut(phone);
    }

    @Test
    void fiveWrongCodes_lockTheSecondFactor_andARightPasswordDoesntResetThem() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        String wrong = wrongCode(twoFactor.secret());
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            rejected(login2fa(wrong), "INVALID_TOTP_CODE"); // each carries the right password
        }
        login2fa(totp(twoFactor.secret())).andExpect(status().isTooManyRequests());
        login2fa(twoFactor.backupCodes().getFirst()).andExpect(status().isTooManyRequests());
    }

    // ---- SEC-04 / SEC-02: two-factor authentication ----

    @Test
    void twoFactor_enableLoginDisable() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        login(PASSWORD).andExpect(jsonPath("$.totpRequired").value(true)).andExpect(jsonPath("$.accessToken").isEmpty());
        String bearer = json(login2fa(totp(twoFactor.secret())), "$.accessToken");

        rejected(send(post("/auth/totp/setup"), "", bearer), "TOTP_ALREADY_ENABLED");
        rejected(send(post("/auth/totp/disable"), "{'code':'" + totp(twoFactor.secret()) + "','password':'" + WRONG + "'}", bearer), "WRONG_PASSWORD");
        assertThat(user().getTotpSecret()).isEqualTo(twoFactor.secret());

        send(post("/auth/totp/disable"), "{'code':'" + totp(twoFactor.secret()) + "','password':'" + PASSWORD + "'}", bearer).andExpect(status().isOk());
        assertThat(user().getTotpEnabled()).isFalse();
        assertThat(user().getTotpSecret()).isNull();
        assertThat(backupCodes.countByUserId(user().getId())).isZero();
        assertThat(mailsTo(email, "Two-Factor Authentication Enabled")).isEqualTo(1);
        assertThat(mailsTo(email, "Two-Factor Authentication Disabled")).isEqualTo(1);
        json(login(PASSWORD), "$.accessToken");
    }

    @Test
    void backupCode_worksOnce_andRegeneratingVoidsTheOthers() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        assertThat(twoFactor.backupCodes()).hasSize(10).doesNotHaveDuplicates();
        String code = twoFactor.backupCodes().getFirst();

        String bearer = json(login2fa(code.toLowerCase(java.util.Locale.ROOT).replace("-", "")), "$.accessToken");
        rejected(login2fa(code), "INVALID_TOTP_CODE");
        assertThat(backupCodes.countByUserId(user().getId())).isEqualTo(9);

        send(post("/auth/totp/backup-codes"), "{'code':'" + totp(twoFactor.secret()) + "','password':'" + PASSWORD + "'}", bearer)
                .andExpect(status().isOk()).andExpect(jsonPath("$.backupCodes.length()").value(10));
        rejected(login2fa(twoFactor.backupCodes().get(1)), "INVALID_TOTP_CODE");
    }

    // Regression: the endpoint accepted only 6 digits, although the second factor may be a backup code
    @Test
    void backupCode_canRequestNewBackupCodes() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        String code = twoFactor.backupCodes().getFirst();

        send(post("/auth/totp/backup-codes"), "{'code':'not-a-code','password':'" + PASSWORD + "'}", twoFactor.bearer()).andExpect(status().isBadRequest());
        List<String> fresh = JsonPath.read(send(post("/auth/totp/backup-codes"), "{'code':'" + code + "','password':'" + PASSWORD + "'}", twoFactor.bearer())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.backupCodes");

        rejected(login2fa(code), "INVALID_TOTP_CODE");
        rejected(login2fa(twoFactor.backupCodes().get(1)), "INVALID_TOTP_CODE");
        login2fa(fresh.getFirst()).andExpect(status().isOk());
    }

    private ResultActions reset(String token, String extra) throws Exception {
        return call("/auth/password-reset/reset/" + token, "{'password':'N3wPass-word'" + extra + "}");
    }

    @Test
    void passwordReset_with2fa_needsACode_andAWrongOneDoesntBurnTheLink() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        call("/auth/password-reset/request", "{'email':'" + email + "'}").andExpect(status().isOk());
        String token = link(email, "reset-password");

        rejected(reset(token, ""), "SECOND_FACTOR_REQUIRED");
        rejected(reset(token, ",'verificationCode':'" + wrongCode(twoFactor.secret()) + "'"), "INVALID_TOTP_CODE");
        assertThat(user().getResetTotpAttempts().getFailures()).isEqualTo(1); // guessing here counts as well
        reset(token, ",'verificationCode':'" + twoFactor.backupCodes().getFirst() + "'").andExpect(status().isOk());
        rejected(reset(token, ",'verificationCode':'" + twoFactor.backupCodes().get(1) + "'"), "INVALID_PASSWORD_RESET_TOKEN");
        openSettings(twoFactor.bearer()).andExpect(status().isUnauthorized());
    }

    @Test
    void passwordReset_liftsAPasswordLock() throws Exception {
        newUser();
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            login(WRONG);
        }
        call("/auth/password-reset/request", "{'email':'" + email + "'}");
        reset(link(email, "reset-password"), "").andExpect(status().isOk());
        login("N3wPass-word").andExpect(status().isOk());
    }

    private void scheduleRecovery() throws Exception {
        call("/auth/account-recovery/request", "{'username':'" + name + "','password':'" + PASSWORD + "'}").andExpect(status().isOk());
        call("/auth/account-recovery/recover/" + link(email, "recover-account"), "").andExpect(status().isOk());
    }

    @Test
    void recovery_removes2faOnlyAfterTheWaitingPeriod() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        scheduleRecovery();

        openSettings(twoFactor.bearer()).andExpect(status().isUnauthorized());
        login(PASSWORD).andExpect(jsonPath("$.totpRequired").value(true));
        assertThat(Duration.between(LocalDateTime.now(), user().getTwoFactorRemovalAt()).toHours()).isBetween(71L, 72L);

        change(u -> u.setTwoFactorRemovalAt(LocalDateTime.now().minusSeconds(1)));
        json(login(PASSWORD), "$.accessToken");
        assertThat(user().getTotpEnabled()).isFalse();
        assertThat(user().getTwoFactorRemovalAt()).isNull();
    }

    @Test
    void recovery_isCancelledByTheLink_orByASecondFactor() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        scheduleRecovery();
        call("/auth/account-recovery/cancel/" + link(email, "cancel-recovery"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(name));
        assertThat(user().getTwoFactorRemovalAt()).isNull();
        assertThat(user().getTotpEnabled()).isTrue();

        forgetCooldowns();
        scheduleRecovery();
        login2fa(totp(twoFactor.secret())).andExpect(status().isOk());
        assertThat(user().getTwoFactorRemovalAt()).isNull();
    }

    @Test
    void recovery_requestedAgain_doesntMoveTheDate() throws Exception {
        enable2fa(newUser());
        scheduleRecovery();
        LocalDateTime date = user().getTwoFactorRemovalAt();
        forgetCooldowns();
        call("/auth/account-recovery/request", "{'username':'" + name + "','password':'" + PASSWORD + "'}").andExpect(status().isOk());
        assertThat(mailsTo(email, "Account Recovery Request")).isEqualTo(1);
        assertThat(user().getTwoFactorRemovalAt()).isEqualTo(date);
    }

    // ---- SEC-01: email change ----

    private void requestChange(String bearer, String newEmail) throws Exception {
        settings(bearer, newEmail, ",'currentPassword':'" + PASSWORD + "'").andExpect(status().isOk());
    }

    @Test
    void emailChange_needsThePassword_andKeepsTheOldAddressUntilConfirmed() throws Exception {
        String bearer = newUser();
        String next = "new" + email;
        rejected(settings(bearer, next, ""), "WRONG_PASSWORD");
        rejected(settings(bearer, next, ",'currentPassword':'" + WRONG + "'"), "WRONG_PASSWORD");
        settings(bearer, next, ",'currentPassword':'" + PASSWORD + "'").andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email)).andExpect(jsonPath("$.pendingEmail").value(next));
        openSettings(bearer).andExpect(status().isOk()).andExpect(jsonPath("$.pendingEmail").value(next));

        call("/auth/password-reset/request", "{'email':'" + next + "'}").andExpect(status().isOk());
        assertThat(mailsTo(next, "Password Reset Request")).isZero();
        assertThat(mailsTo(email, "Your Email Address Is Being Changed")).isEqualTo(1);

        call("/email-verification/verify/" + link(next, "verify-email"), "").andExpect(status().isOk());
        assertThat(user().getEmail()).isEqualTo(next);
        assertThat(user().getPendingEmail()).isNull();
        json(login(PASSWORD), "$.accessToken");
    }

    @Test
    void nameChange_needsNoPassword() throws Exception {
        settings(newUser(), email, "").andExpect(status().isOk());
    }

    // Regression: a page opened before the new address was confirmed sent the old one, which counted as a change
    @Test
    void nameChange_afterThePendingEmailWasConfirmedElsewhere_needsNoEmailAndNoPassword() throws Exception {
        String bearer = newUser();
        String next = "new" + email;
        requestChange(bearer, next);
        call("/email-verification/verify/" + link(next, "verify-email"), "").andExpect(status().isOk());

        send(post("/settings/update"), "{'name':'Renamed','surname':'S'}", bearer).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(next)).andExpect(jsonPath("$.name").value("Renamed"));

        assertThat(user().getEmail()).isEqualTo(next);
        settings(bearer, "not-an-email", "").andExpect(status().isBadRequest());
    }

    @Test
    void emailChange_with2fa_needsASecondFactor() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        rejected(settings(twoFactor.bearer(), "new" + email, ",'currentPassword':'" + PASSWORD + "'"), "INVALID_TOTP_CODE");
        settings(twoFactor.bearer(), "new" + email, ",'currentPassword':'" + PASSWORD + "','verificationCode':'" + totp(twoFactor.secret()) + "'")
                .andExpect(status().isOk());
    }

    @Test
    void emailChange_cancelledBeforeConfirmation_voidsTheLink_andRevokesSessions() throws Exception {
        String bearer = newUser();
        requestChange(bearer, "new" + email);
        String confirm = link("new" + email, "verify-email");
        call("/email-verification/cancel-change/" + link(email, "cancel-email-change"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(name));

        rejected(call("/email-verification/verify/" + confirm, ""), "INVALID_EMAIL_VERIFICATION_TOKEN");
        assertThat(user().getEmail()).isEqualTo(email);
        assertThat(user().getPendingEmail()).isNull();
        openSettings(bearer).andExpect(status().isUnauthorized());
    }

    @Test
    void emailChangedTwiceByAnAttacker_isStillUndoneByTheOwnersFirstLink() throws Exception {
        String bearer = newUser();
        requestChange(bearer, "evil" + email);
        String ownersLink = link(email, "cancel-email-change");
        call("/email-verification/verify/" + link("evil" + email, "verify-email"), "").andExpect(status().isOk());
        forgetCooldowns();
        requestChange(bearer, "worse" + email);
        call("/email-verification/verify/" + link("worse" + email, "verify-email"), "").andExpect(status().isOk());

        // the old address stays reserved, so the undo can't be blocked by registering it
        register(name + "z", email).andExpect(status().isOk());
        assertThat(users.findByUsername(name + "z")).isEmpty();

        call("/email-verification/cancel-change/" + ownersLink, "").andExpect(status().isOk());
        assertThat(user().getEmail()).isEqualTo(email);
        assertThat(user().getIsEmailVerified()).isTrue();
        openSettings(bearer).andExpect(status().isUnauthorized());
    }

    @Test
    void linkMailedToAnEarlierPendingAddress_cantConfirmALaterOne() throws Exception {
        String bearer = newUser();
        requestChange(bearer, "one" + email);
        String first = link("one" + email, "verify-email");
        rejected(settings(bearer, "two" + email, ",'currentPassword':'" + PASSWORD + "'"), "TOO_MANY_ATTEMPTS");
        assertThat(user().getPendingEmail()).isEqualTo("one" + email);
        forgetCooldowns();
        requestChange(bearer, "two" + email);
        rejected(call("/email-verification/verify/" + first, ""), "INVALID_EMAIL_VERIFICATION_TOKEN");
        assertThat(user().getEmail()).isEqualTo(email);
    }

    @Test
    void changingToATakenEmail_answersLikeAFreeOne_andCanNeverBeConfirmed() throws Exception {
        newUser();
        String ownerEmail = email;
        name = name + "b";
        email = "b" + email;
        String bearer = newUser();
        settings(bearer, ownerEmail, ",'currentPassword':'" + PASSWORD + "'").andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingEmail").value(ownerEmail));
        assertThat(mailsTo(ownerEmail, "You Already Have an Account")).isEqualTo(1);
        assertThat(mailsTo(ownerEmail, "Verify Your Email Address")).isEqualTo(1); // only the owner's own
    }

    @Test
    void passwordReset_dropsAPendingEmailChange() throws Exception {
        String bearer = newUser();
        requestChange(bearer, "new" + email);
        call("/auth/password-reset/request", "{'email':'" + email + "'}");
        reset(link(email, "reset-password"), "").andExpect(status().isOk());
        assertThat(user().getPendingEmail()).isNull();
        rejected(call("/email-verification/verify/" + link("new" + email, "verify-email"), ""), "INVALID_EMAIL_VERIFICATION_TOKEN");
    }

    @Test
    void deletingTheAccount_removesItsCodesAndLinks() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        Long id = user().getId();
        call("/auth/password-reset/request", "{'email':'" + email + "'}");
        String resetLink = link(email, "reset-password");
        send(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/settings/account"),
                "{'password':'" + PASSWORD + "','verificationCode':'" + totp(twoFactor.secret()) + "'}", twoFactor.bearer()).andExpect(status().isNoContent());
        assertThat(backupCodes.countByUserId(id)).isZero();
        assertThat(devices.findAllByUserIdOrderByLastUsedAtDescIdDesc(id)).isEmpty();
        rejected(reset(resetLink, ""), "INVALID_PASSWORD_RESET_TOKEN");
        assertThat(users.findByUsername(name)).isEmpty();
    }

    // ---- links don't outlive a change of address or password ----

    // Regression: a reset link requested from the intruder's address survived the owner's undo
    @Test
    void undoingAnEmailChange_voidsAccessLinksMailedToTheIntrudersAddress() throws Exception {
        String bearer = newUser();
        String evil = "evil" + email;
        requestChange(bearer, evil);
        call("/email-verification/verify/" + link(evil, "verify-email"), "").andExpect(status().isOk());
        enable2fa(bearer);
        call("/auth/password-reset/request", "{'email':'" + evil + "'}").andExpect(status().isOk());
        call("/auth/account-recovery/request", "{'username':'" + name + "','password':'" + PASSWORD + "'}").andExpect(status().isOk());
        String resetLink = link(evil, "reset-password");
        String recoveryLink = link(evil, "recover-account");

        call("/email-verification/cancel-change/" + link(email, "cancel-email-change"), "").andExpect(status().isOk());

        rejected(reset(resetLink, ""), "INVALID_PASSWORD_RESET_TOKEN");
        rejected(call("/auth/account-recovery/recover/" + recoveryLink, ""), "INVALID_ACCOUNT_RECOVERY_TOKEN");
    }

    @Test
    void confirmingAnEmailChange_voidsAccessLinksMailedToTheOldAddress() throws Exception {
        String bearer = newUser();
        String next = "new" + email;
        requestChange(bearer, next);
        call("/auth/password-reset/request", "{'email':'" + email + "'}").andExpect(status().isOk());
        call("/email-verification/verify/" + link(next, "verify-email"), "").andExpect(status().isOk());
        rejected(reset(link(email, "reset-password"), ""), "INVALID_PASSWORD_RESET_TOKEN");
    }

    // Regression: only a password reset dropped the pending change, so its link still took the account over
    @Test
    void passwordChange_dropsAPendingEmailChange_andOutstandingLinks() throws Exception {
        String bearer = newUser();
        requestChange(bearer, "evil" + email);
        call("/auth/password-reset/request", "{'email':'" + email + "'}").andExpect(status().isOk());

        changePassword(bearer, PASSWORD).andExpect(status().isOk());

        assertThat(user().getPendingEmail()).isNull();
        rejected(call("/email-verification/verify/" + link("evil" + email, "verify-email"), ""), "INVALID_EMAIL_VERIFICATION_TOKEN");
        rejected(reset(link(email, "reset-password"), ""), "INVALID_PASSWORD_RESET_TOKEN");
        assertThat(user().getEmail()).isEqualTo(email);
    }

    // ---- a credential check reads the user, not everything they own ----

    // Regression: the refresh cascaded into accounts, payees, categories and tokens
    @Test
    void credentialCheck_loadsNoneOfTheUsersData() throws Exception {
        newUser(); // with default categories and payees, and session tokens
        Long id = user().getId();
        tx.executeWithoutResult(s -> accounts.save(com.mtg.mtgwalletbe.entity.Account.builder().user(user()).name("Cash")
                .type(com.mtg.mtgwalletbe.enums.AccountType.CASH).balance(java.math.BigDecimal.ONE)
                .currency(com.mtg.mtgwalletbe.enums.Currency.TRY).status(com.mtg.mtgwalletbe.enums.Status.ACTIVE).build()));
        assertThat(payees.countByUserIdAndStatus(id, com.mtg.mtgwalletbe.enums.Status.ACTIVE)).isPositive();
        var statistics = entityManagerFactory.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            rejected(login(WRONG), "BAD_USERNAME_OR_PASSWORD");
            for (Class<?> type : List.of(com.mtg.mtgwalletbe.entity.Account.class, com.mtg.mtgwalletbe.entity.Payee.class,
                    com.mtg.mtgwalletbe.entity.Category.class, UserToken.class)) {
                assertThat(statistics.getEntityStatistics(type.getName()).getLoadCount()).as(type.getSimpleName()).isZero();
            }
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    // ---- second-factor counters ----

    private ResultActions login2faFrom(String device, String code) throws Exception {
        return call("/auth/totp/verify", "{'username':'" + name + "','password':'" + PASSWORD + "','verificationCode':'" + code + "','deviceToken':'" + device + "'}");
    }

    private void lockSecondFactorAtLogin(TwoFactor twoFactor) throws Exception {
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            rejected(login2fa(wrongCode(twoFactor.secret())), "INVALID_TOTP_CODE");
        }
        assertThat(user().getTotpAttempts().isLocked()).isTrue();
    }

    // Regression: someone who knew only the password kept the owner out everywhere, password reset included
    @Test
    void wrongCodesAtLogin_dontLockTrustedDevices_settings_orPasswordReset() throws Exception {
        newUser();
        String login = login(PASSWORD).andReturn().getResponse().getContentAsString();
        String device = JsonPath.read(login, "$.deviceToken");
        TwoFactor twoFactor = enable2fa(JsonPath.read(login, "$.accessToken"));
        lockSecondFactorAtLogin(twoFactor);

        login2fa(totp(twoFactor.secret())).andExpect(status().isTooManyRequests()); // an unknown browser
        String bearer = json(login2faFrom(device, totp(twoFactor.secret())), "$.accessToken");
        assertThat(user().getTotpAttempts().isLocked()).isTrue(); // the owner's login doesn't help the attacker
        send(post("/auth/totp/backup-codes"), "{'code':'" + totp(twoFactor.secret()) + "','password':'" + PASSWORD + "'}", bearer).andExpect(status().isOk());

        call("/auth/password-reset/request", "{'email':'" + email + "'}").andExpect(status().isOk());
        reset(link(email, "reset-password"), ",'verificationCode':'" + totp(twoFactor.secret()) + "'").andExpect(status().isOk());
    }

    @Test
    void wrongCodesFromADevice_lockOnlyThatDevice() throws Exception {
        newUser();
        String login = login(PASSWORD).andReturn().getResponse().getContentAsString();
        String device = JsonPath.read(login, "$.deviceToken");
        TwoFactor twoFactor = enable2fa(JsonPath.read(login, "$.accessToken"));
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            rejected(login2faFrom(device, wrongCode(twoFactor.secret())), "INVALID_TOTP_CODE");
        }
        login2faFrom(device, totp(twoFactor.secret())).andExpect(status().isTooManyRequests());
        login2fa(totp(twoFactor.secret())).andExpect(status().isOk());
    }

    @Test
    void wrongCodesAtReset_orInSettings_lockOnlyTheirOwnCounter() throws Exception {
        TwoFactor twoFactor = enable2fa(newUser());
        String wrong = wrongCode(twoFactor.secret());
        call("/auth/password-reset/request", "{'email':'" + email + "'}").andExpect(status().isOk());
        String resetLink = link(email, "reset-password");
        for (int i = 0; i < AttemptCounter.MAX_FAILURES; i++) {
            rejected(reset(resetLink, ",'verificationCode':'" + wrong + "'"), "INVALID_TOTP_CODE");
            rejected(send(post("/auth/totp/disable"), "{'code':'" + wrong + "','password':'" + PASSWORD + "'}", twoFactor.bearer()), "INVALID_TOTP_CODE");
        }
        reset(resetLink, ",'verificationCode':'" + totp(twoFactor.secret()) + "'").andExpect(status().isTooManyRequests());
        rejected(send(post("/auth/totp/disable"), "{'code':'" + totp(twoFactor.secret()) + "','password':'" + PASSWORD + "'}", twoFactor.bearer()), "TOO_MANY_ATTEMPTS");
        login2fa(totp(twoFactor.secret())).andExpect(status().isOk());
    }

    // ---- enabling 2FA on a session that just ended ----

    private interface Action {
        void run() throws Exception;
    }

    /** Sends the request that enables 2FA and runs the action after its session was resolved, before the row lock. */
    private ResultActions enable2faWhile(Session session, Action action) throws Exception {
        String secret = json(send(post("/auth/totp/setup"), "", session.access()), "$.secret");
        doAnswer(invocation -> {
            ExecutorService other = Executors.newSingleThreadExecutor();
            try {
                other.submit(() -> {
                    action.run();
                    return null;
                }).get(20, TimeUnit.SECONDS);
            } finally {
                other.shutdownNow();
            }
            return invocation.callRealMethod();
        }).when(credentialGuard).requirePassword(any(), any());
        return send(post("/auth/totp/verify-setup"), "{'code':'" + totp(secret) + "','password':'" + PASSWORD + "'}", session.access());
    }

    // Regression: the request issued new tokens for the session that had just been logged out
    @Test
    void enabling2fa_afterALogoutInBetween_issuesNoTokens() throws Exception {
        newUser();
        Session laptop = loginOnNewDevice();
        rejected(enable2faWhile(laptop, () -> send(post("/auth/logout"), "", laptop.access()))
                .andExpect(status().isUnauthorized()), "JWT_NOT_VALID");
        assertThat(user().getTotpEnabled()).isFalse();
        isSignedOut(laptop);
    }

    // Regression: the tokens referred to a deleted device, so the request failed with a 500
    @Test
    void enabling2fa_afterTheDeviceWasRemoved_isRejectedCleanly() throws Exception {
        newUser();
        Session phone = loginOnNewDevice();
        Session laptop = loginOnNewDevice();
        Number laptopId = currentDeviceId(laptop);
        rejected(enable2faWhile(laptop, () -> removeDevice(phone.access(), laptopId).andExpect(status().isNoContent()))
                .andExpect(status().isUnauthorized()), "JWT_NOT_VALID");
        assertThat(user().getTotpEnabled()).isFalse();
        isLoggedIn(phone);
    }

    // ---- daily transaction limit ----

    private static final int MAX = com.mtg.mtgwalletbe.service.DomainLimits.MAX_TRANSACTIONS_PER_DAY;

    private void transactionsSoFar(int count, LocalDateTime windowStart) {
        change(u -> {
            u.setTransactionsInWindow(count);
            u.setTransactionWindowStart(windowStart);
        });
    }

    private Long cashAccount() {
        return tx.execute(s -> accounts.save(com.mtg.mtgwalletbe.entity.Account.builder().user(user()).name("Cash")
                .type(com.mtg.mtgwalletbe.enums.AccountType.CASH).balance(java.math.BigDecimal.TEN)
                .currency(com.mtg.mtgwalletbe.enums.Currency.TRY).status(com.mtg.mtgwalletbe.enums.Status.ACTIVE).build()).getId());
    }

    private Long anyPayee() {
        Long userId = user().getId();
        return tx.execute(s -> payees.findAll().stream().filter(p -> p.getUser().getId().equals(userId)).findFirst().orElseThrow().getId());
    }

    private ResultActions createTransaction(String bearer, Long account, Long payee) throws Exception {
        return send(post("/transaction/create"), "{'typeValue':'EXP','payeeId':" + payee + ",'amount':1,'dateTime':'2026-11-10T12:00:00','sourceAccountId':" + account + "}", bearer);
    }

    // Regression: rows were counted, so deleting them made room again
    @Test
    void transactionLimit_isNotFreedByDeleting_andEndsAfterADay() throws Exception {
        String bearer = newUser();
        Long account = cashAccount();
        Long payee = anyPayee();
        transactionsSoFar(MAX - 1, LocalDateTime.now());
        createTransaction(bearer, account, payee).andExpect(status().isOk());
        Long userId = user().getId();
        tx.executeWithoutResult(s -> transactions.deleteAll(transactions.findAll().stream().filter(t -> t.getUser().getId().equals(userId)).toList()));

        rejected(createTransaction(bearer, account, payee), "TRANSACTIONS_LIMIT_EXCEEDED");

        transactionsSoFar(MAX, LocalDateTime.now().minusDays(1).minusMinutes(1));
        createTransaction(bearer, account, payee).andExpect(status().isOk());
        assertThat(user().getTransactionsInWindow()).isEqualTo(1);
    }

    @Test
    void rejectedTransaction_usesUpNothing() throws Exception {
        String bearer = newUser();
        Long payee = anyPayee();
        createTransaction(bearer, cashAccount(), payee).andExpect(status().isOk());
        rejected(createTransaction(bearer, -5L, payee), "ACCOUNT_NOT_FOUND");
        assertThat(user().getTransactionsInWindow()).isEqualTo(1);
    }

    // Regression: the count was read without a lock, so parallel creates all passed
    @Test
    void transactionLimit_holdsForParallelCreates_andPerUser() throws Exception {
        newUser();
        Long id = user().getId();
        transactionsSoFar(MAX - 1, LocalDateTime.now());
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CyclicBarrier start = new CyclicBarrier(threads);
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    LocalDateTime now = LocalDateTime.now();
                    return tx.execute(s -> users.countTransaction(id, now, now.minusDays(1), MAX));
                }));
            }
            int passed = 0;
            for (Future<Integer> result : results) {
                passed += result.get();
            }
            assertThat(passed).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(user().getTransactionsInWindow()).isEqualTo(MAX);
        name = name + "b";
        email = "b" + email;
        newUser();
        Long other = user().getId();
        LocalDateTime now = LocalDateTime.now();
        assertThat(tx.<Integer>execute(s -> users.countTransaction(other, now, now.minusDays(1), MAX))).isEqualTo(1);
    }

    // ---- SEC-06: mail flooding ----

    @Test
    void resetRequests_sendOneEmailPerMinute_andFivePerHour() throws Exception {
        newUser();
        for (int i = 0; i < 3; i++) {
            call("/auth/password-reset/request", "{'email':'" + email + "'}").andExpect(status().isOk());
        }
        assertThat(mailsTo(email, "Password Reset Request")).isEqualTo(1);

        for (int i = 0; i < 8; i++) {
            tx.executeWithoutResult(status -> throttles.findByUserIdAndPurpose(user().getId(), "PASSWORD_RESET").orElseThrow()
                    .setLastSentAt(LocalDateTime.now().minusMinutes(2)));
            call("/auth/password-reset/request", "{'email':'" + email + "'}").andExpect(status().isOk());
        }
        assertThat(mailsTo(email, "Password Reset Request")).isEqualTo(5);

        tx.executeWithoutResult(status -> throttles.findByUserIdAndPurpose(user().getId(), "PASSWORD_RESET").orElseThrow()
                .setWindowStart(LocalDateTime.now().minusMinutes(61)));
        tx.executeWithoutResult(status -> throttles.findByUserIdAndPurpose(user().getId(), "PASSWORD_RESET").orElseThrow()
                .setLastSentAt(LocalDateTime.now().minusMinutes(2)));
        assertThat(mailThrottle.tryAcquire(user(), MailThrottleService.Purpose.PASSWORD_RESET)).isTrue();
    }

    // ---- SEC-19: audit ----

    @Test
    void securityEvents_areWritten_forSuccessAndForRejectedAttempts() throws Exception {
        newUser();
        Long id = user().getId();
        mvc.perform(post("/auth/authenticate").contentType(MediaType.APPLICATION_JSON).header("User-Agent", "x".repeat(400))
                .content("{\"username\":\"" + name + "\",\"password\":\"" + WRONG + "\"}"));

        long deadline = System.currentTimeMillis() + 5000; // written asynchronously
        List<SecurityEvent> written;
        do {
            Thread.sleep(50);
            written = events.findAll().stream().filter(e -> id.equals(e.getUserId())).toList();
        } while (written.size() < 4 && System.currentTimeMillis() < deadline);

        assertThat(written).extracting(e -> e.getEvent() + " " + e.getOutcome())
                .containsExactlyInAnyOrder("REGISTER SUCCESS", "EMAIL_VERIFIED SUCCESS", "LOGIN SUCCESS", "LOGIN FAILURE");
        SecurityEvent failure = written.stream().filter(e -> e.getOutcome().equals("FAILURE")).findFirst().orElseThrow();
        assertThat(failure.getIp()).isEqualTo("127.0.0.1");
        assertThat(failure.getUserAgent()).hasSize(255);
        assertThat(written.toString()).doesNotContain(PASSWORD, WRONG);
    }
}
