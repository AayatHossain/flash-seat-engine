package com.flashseat.inventory.api;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DatabaseBusyTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new NoFreeConnectionController())
            .setControllerAdvice(new ApiExceptionHandler())
            .build();

    @Test
    void noFreeConnectionIsOverloaded() throws Exception {
        expectOverloaded("/plain-query");
    }

    @Test
    void noFreeConnectionForATransactionIsOverloadedToo() throws Exception {
        expectOverloaded("/transaction");
    }

    private void expectOverloaded(String path) throws Exception {
        mvc.perform(post(path))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("overloaded"));
    }

    @RestController
    static class NoFreeConnectionController {

        @PostMapping("/plain-query")
        void plainQuery() {
            throw new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection");
        }

        @PostMapping("/transaction")
        void transaction() {
            throw new CannotCreateTransactionException("Could not open JDBC Connection for transaction");
        }
    }
}
