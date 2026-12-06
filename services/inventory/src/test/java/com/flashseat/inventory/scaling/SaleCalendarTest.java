package com.flashseat.inventory.scaling;

import com.flashseat.inventory.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SaleCalendarTest {

    // Far in the future, so no event written by another test falls into the window.
    private static final Instant SALE_OPENS = Instant.parse("2100-01-01T12:00:00Z");
    private static final PreScaleProperties SETTINGS = new PreScaleProperties(Duration.ofMinutes(10), Duration.ofMinutes(15), 3);

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MockMvc mvc;

    @BeforeEach
    void saleOnTheCalendar() {
        jdbc.sql("DELETE FROM events WHERE sale_opens_at = :opens").param("opens", SALE_OPENS.atOffset(ZoneOffset.UTC)).update();
        jdbc.sql("""
                        INSERT INTO events (id, name, venue, starts_at, sale_opens_at)
                        VALUES (:id, 'Concert', 'Arena', :opens + interval '30 days', :opens)
                        """)
                .param("id", UUID.randomUUID())
                .param("opens", SALE_OPENS.atOffset(ZoneOffset.UTC))
                .update();
    }

    @Test
    void podsAreWantedFromShortlyBeforeTheSaleOpensUntilAWhileAfter() {
        assertThat(podsWantedAt(SALE_OPENS.minus(Duration.ofMinutes(30)))).isZero();
        assertThat(podsWantedAt(SALE_OPENS.minus(Duration.ofMinutes(9)))).isEqualTo(3);
        assertThat(podsWantedAt(SALE_OPENS.plus(Duration.ofMinutes(14)))).isEqualTo(3);
        assertThat(podsWantedAt(SALE_OPENS.plus(Duration.ofMinutes(16)))).isZero();
    }

    @Test
    void theAutoscalerReadsItOverHttp() throws Exception {
        mvc.perform(get("/internal/scaling/pre-scale"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pods").isNumber());
    }

    private int podsWantedAt(Instant now) {
        InstantSource clock = InstantSource.fixed(now);
        return new SaleCalendar(jdbc, SETTINGS, clock).podsWanted();
    }
}
