package com.flashseat.auditor;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The real thing: three databases built from the services' own migrations, real SQL, the real app.
 * If a service changes a table the auditor depends on, this test fails.
 */
@SpringBootTest(properties = {"flashseat.audit.scheduled=false", "flashseat.audit.grace-period=0s"})
@AutoConfigureMockMvc
@Testcontainers
class AuditorIntegrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7-alpine");

    @Autowired
    private MockMvc mvc;

    @BeforeAll
    static void createTheThreeServiceDatabases() {
        JdbcClient admin = JdbcClient.create(dataSource(POSTGRES.getDatabaseName()));
        migrate(admin, "inventory", "../inventory/src/main/resources/db/migration");
        migrate(admin, "orders", "../order/src/main/resources/db/migration");
        migrate(admin, "tickets", "../worker/src/main/resources/db/migration");
    }

    @DynamicPropertySource
    static void auditTheTestDatabases(DynamicPropertyRegistry registry) {
        for (String database : new String[] {"inventory", "orders", "tickets"}) {
            registry.add("flashseat.audit." + database + ".url", () -> jdbcUrl(database));
            registry.add("flashseat.audit." + database + ".username", POSTGRES::getUsername);
            registry.add("flashseat.audit." + database + ".password", POSTGRES::getPassword);
        }
    }

    @Test
    void reportsACompleteSaleAsConsistentAndABrokenOneAsAViolation() throws Exception {
        UUID event = createEvent();
        UUID goodHold = sellSeat(event, "A-1");
        UUID goodOrder = payOrder(event, goodHold, "A-1");
        issueTicket(event, "A-1", goodOrder);

        mvc.perform(post("/audit/runs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.consistent").value(true))
                .andExpect(jsonPath("$.soldSeats").value(1));

        // A seat sold to nobody who paid: what a bug in the saga would look like.
        sellSeat(event, "A-2");

        mvc.perform(post("/audit/runs"))
                .andExpect(jsonPath("$.consistent").value(false))
                .andExpect(jsonPath("$.violations", hasSize(1)))
                .andExpect(jsonPath("$.violations[0].type").value("SOLD_WITHOUT_PAYMENT"))
                .andExpect(jsonPath("$.violations[0].seatId").value("A-2"));

        mvc.perform(get("/actuator/prometheus"))
                .andExpect(content().string(containsString("flashseat_audit_violations{application=\"auditor\",type=\"sold_without_payment\"} 1.0")));
    }

    private static void migrate(JdbcClient admin, String database, String migrations) {
        admin.sql("CREATE DATABASE " + database).update();
        Flyway.configure()
                .dataSource(dataSource(database))
                .locations("filesystem:" + migrations)
                .load()
                .migrate();
    }

    private UUID createEvent() {
        UUID event = UUID.randomUUID();
        db("inventory").sql("""
                        INSERT INTO events (id, name, venue, starts_at, sale_opens_at)
                        VALUES (:id, 'Audit test', 'Arena', :startsAt, :opensAt)
                        """)
                .param("id", event)
                .param("startsAt", Instant.parse("2027-01-10T19:00:00Z").atOffset(ZoneOffset.UTC))
                .param("opensAt", Instant.parse("2026-12-01T10:00:00Z").atOffset(ZoneOffset.UTC))
                .update();
        return event;
    }

    private UUID sellSeat(UUID event, String seat) {
        UUID hold = UUID.randomUUID();
        JdbcClient inventory = db("inventory");
        inventory.sql("INSERT INTO holds (id, event_id, user_id, status, expires_at) VALUES (:id, :event, 'buyer', 'CONFIRMED', now())")
                .param("id", hold).param("event", event).update();
        inventory.sql("INSERT INTO seats (event_id, seat_id, section, price_cents, status, hold_id) VALUES (:event, :seat, 'A', 5000, 'SOLD', :hold)")
                .param("event", event).param("seat", seat).param("hold", hold).update();
        return hold;
    }

    private UUID payOrder(UUID event, UUID hold, String seat) {
        UUID order = UUID.randomUUID();
        db("orders").sql("""
                        INSERT INTO orders (id, user_id, event_id, hold_id, seat_ids, status, amount_cents)
                        VALUES (:id, 'buyer', :event, :hold, ARRAY[:seat], 'PAID', 5000)
                        """)
                .param("id", order).param("event", event).param("hold", hold).param("seat", seat).update();
        return order;
    }

    private void issueTicket(UUID event, String seat, UUID order) {
        db("tickets").sql("""
                        INSERT INTO tickets (id, order_id, event_id, seat_id, user_id, code)
                        VALUES (:id, :order, :event, :seat, 'buyer', :code)
                        """)
                .param("id", UUID.randomUUID()).param("order", order).param("event", event).param("seat", seat)
                .param("code", UUID.randomUUID().toString()).update();
    }

    private static JdbcClient db(String database) {
        return JdbcClient.create(dataSource(database));
    }

    private static DriverManagerDataSource dataSource(String database) {
        return new DriverManagerDataSource(jdbcUrl(database), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static String jdbcUrl(String database) {
        return POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + database);
    }
}
