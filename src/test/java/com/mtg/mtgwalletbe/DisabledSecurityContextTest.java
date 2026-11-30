package com.mtg.mtgwalletbe;

import static org.assertj.core.api.Assertions.assertThat;
import org.springframework.core.env.Environment;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

// Regression for F1: the documented disabled-security profile failed at startup (beans needing profile-gated ones)
@SpringBootTest
// unittest last, so it wins: with disabled-security last, its datasource applied and this test connected to the real
// test DB (with ddl-auto=update) whenever .env.properties was present
@ActiveProfiles({"disabled-security", "unittest"})
class DisabledSecurityContextTest {
    @Autowired private Environment environment;

    @Test
    void contextLoads_onTheInMemoryDatabase() {
        assertThat(environment.getProperty("spring.datasource.url")).startsWith("jdbc:h2:mem:");
    }
}
