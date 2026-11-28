package com.finledger.payment.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.finledger.payment.support.PostgresTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
class ReadApiIT {

    private static final String PRIMARY = "10000000-0000-4000-8000-000000000001";
    private static final String OTHER = "10000000-0000-4000-8000-000000000002";
    private static final String HISTORY = "/api/v1/accounts/" + PRIMARY + "/payments";
    private static final String EARLIER = "2026-11-27T18:00:00Z";
    private static final String LATER = "2026-11-27T18:00:01Z";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clearOnlyIsolatedPaymentFixtures() {
        jdbc.update("DELETE FROM payments");
    }

    @Test
    void listsAccountsAsOrderedDtosWithoutPersistenceInternals() {
        JsonNode result = getOk("/api/v1/accounts");
        assertThat(result.isArray()).isTrue();
        assertThat(result.size()).isEqualTo(5);
        for (int index = 0; index < 5; index++) {
            assertThat(result.get(index).path("accountNumber").asText()).isEqualTo("ACC-100" + (index + 1));
            assertThat(fields(result.get(index))).containsExactlyInAnyOrder(
                    "accountId", "accountNumber", "customerName", "balance", "currency", "status");
        }
        assertThat(result.get(0).path("accountId").asText()).isEqualTo(PRIMARY);
        assertThat(new BigDecimal(result.get(0).path("balance").asText())).isEqualByComparingTo("1000.00");
        assertThat(result.get(3).path("status").asText()).isEqualTo("FROZEN");
    }

    @Test
    void retrievesAnAccountWithItsPersistedCurrencyAndBalance() {
        JsonNode result = getOk("/api/v1/accounts/10000000-0000-4000-8000-000000000005");
        assertThat(result.path("currency").asText()).isEqualTo("EUR");
        assertThat(result.path("customerName").asText()).isEqualTo("Morgan Ellis");
        assertThat(new BigDecimal(result.path("balance").asText())).isEqualByComparingTo("1500.00");
    }

    @Test
    void returnsAnEmptyPageForAnExistingAccountWithNoPayments() {
        JsonNode result = getOk(HISTORY);
        assertThat(fields(result)).containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages");
        assertThat(result.path("content").isArray()).isTrue();
        assertThat(result.path("content").size()).isZero();
        assertThat(result.path("page").asInt()).isZero();
        assertThat(result.path("size").asInt()).isEqualTo(20);
        assertThat(result.path("totalElements").asLong()).isZero();
        assertThat(result.path("totalPages").asInt()).isZero();
        assertThat(getOk(HISTORY + "?size=100").path("size").asInt()).isEqualTo(100);
    }

    @Test
    void isolatesAccountsAndKeepsStableHistoryOrderAcrossPagesDespiteClientSort() {
        insertHistory();

        JsonNode first = getOk(HISTORY + "?page=0&size=2&sort=createdAt,asc");
        JsonNode second = getOk(HISTORY + "?page=1&size=2");

        assertThat(first.path("content").get(0).path("paymentId").asText()).isEqualTo(id(3));
        assertThat(first.path("content").get(1).path("paymentId").asText()).isEqualTo(id(2));
        assertThat(second.path("content").size()).isEqualTo(1);
        assertThat(second.path("content").get(0).path("paymentId").asText()).isEqualTo(id(1));
        assertThat(first.path("totalElements").asLong()).isEqualTo(3);
        assertThat(first.path("totalPages").asInt()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE account_number = 'ACC-1001'",
                BigDecimal.class)).isEqualByComparingTo("1000.00");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isEqualTo(4);
    }

    @Test
    void returnsAnEmptyOutOfRangePageWithTheActualTotals() {
        insertHistory();
        JsonNode result = getOk(HISTORY + "?page=99&size=2");
        assertThat(result.path("content").size()).isZero();
        assertThat(result.path("page").asInt()).isEqualTo(99);
        assertThat(result.path("totalElements").asLong()).isEqualTo(3);
        assertThat(result.path("totalPages").asInt()).isEqualTo(2);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Invoice INV-SYNTHETIC"})
    void retrievesPaymentDtosWithOriginalDescriptionAndUtcTime(String description) {
        insertPayment(1, PRIMARY, EARLIER, description);
        JsonNode result = getOk("/api/v1/payments/" + id(1));
        assertThat(fields(result)).containsExactlyInAnyOrder("paymentId", "paymentReference", "accountId",
                "amount", "currency", "description", "status", "createdAt");
        assertThat(result.path("paymentId").asText()).isEqualTo(id(1));
        assertThat(result.path("paymentReference").asText()).isEqualTo("PAY-READ-1");
        assertThat(result.path("accountId").asText()).isEqualTo(PRIMARY);
        assertThat(new BigDecimal(result.path("amount").asText())).isEqualByComparingTo("250.00");
        assertThat(result.path("currency").asText()).isEqualTo("USD");
        assertThat(result.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(result.path("createdAt").asText()).isEqualTo(EARLIER);
        if (description == null) {
            assertThat(result.path("description").isNull()).isTrue();
        } else {
            assertThat(result.path("description").asText()).isEqualTo(description);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/accounts/99999999-0000-4000-8000-000000000001, ACCOUNT_NOT_FOUND",
            "/api/v1/accounts/99999999-0000-4000-8000-000000000001/payments, ACCOUNT_NOT_FOUND",
            "/api/v1/payments/99999999-0000-4000-8000-000000000001, PAYMENT_NOT_FOUND"
    })
    void returnsStructuredNotFoundForMissingRecords(String path, String code) {
        assertError(rest.getForEntity(path, JsonNode.class), HttpStatus.NOT_FOUND, code, path);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/accounts/not-a-uuid", "/api/v1/accounts/not-a-uuid/payments",
            "/api/v1/payments/not-a-uuid"})
    void rejectsMalformedRecordIdentifiers(String path) {
        assertError(rest.getForEntity(path, JsonNode.class), HttpStatus.BAD_REQUEST, "INVALID_REQUEST", path);
    }

    @ParameterizedTest
    @ValueSource(strings = {"page=-1", "size=0", "size=101", "page=abc", "size=abc",
            "page=2147483647&size=100", "page=2147483648", "size=2147483648"})
    void rejectsInvalidAndOverflowingPagination(String query) {
        ResponseEntity<JsonNode> result = rest.getForEntity(HISTORY + "?" + query, JsonNode.class);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(result.getBody()).isNotNull();
        assertThat(result.getBody().path("code").asText()).isIn("INVALID_PAGINATION", "INVALID_REQUEST");
        assertThat(result.getBody().path("path").asText()).isEqualTo(HISTORY);
    }

    @Test
    void preservesMethodNotAllowedStatusAndAllowHeader() {
        var result = rest.exchange("/api/v1/accounts", HttpMethod.POST, HttpEntity.EMPTY, JsonNode.class);
        assertError(result, HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "/api/v1/accounts");
        assertThat(result.getHeaders().getAllow()).contains(HttpMethod.GET);
    }

    @Test
    void keepsUnknownRoutesAsStructured404Responses() {
        assertError(rest.getForEntity("/api/v1/not-real", JsonNode.class),
                HttpStatus.NOT_FOUND, "NOT_FOUND", "/api/v1/not-real");
    }

    private JsonNode getOk(String path) {
        var result = rest.getForEntity(path, JsonNode.class);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(result.getHeaders().getContentType()).isNotNull();
        assertThat(result.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();
        assertThat(result.getBody()).isNotNull();
        return result.getBody();
    }

    private void assertError(ResponseEntity<JsonNode> result, HttpStatus status, String code, String path) {
        assertThat(result.getStatusCode()).isEqualTo(status);
        JsonNode body = result.getBody();
        assertThat(body).isNotNull();
        assertThat(fields(body)).containsExactlyInAnyOrder("timestamp", "status", "code", "message", "path", "fieldErrors");
        assertThat(body.path("status").asInt()).isEqualTo(status.value());
        assertThat(body.path("code").asText()).isEqualTo(code);
        assertThat(body.path("path").asText()).isEqualTo(path);
        assertThat(body.path("fieldErrors").isArray()).isTrue();
        assertThat(body.path("fieldErrors").size()).isZero();
        Instant.parse(body.path("timestamp").asText());
        assertThat(body.has("trace")).isFalse();
        assertThat(body.has("exception")).isFalse();
    }

    private Set<String> fields(JsonNode node) {
        Set<String> fields = new HashSet<>();
        node.fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private void insertHistory() {
        insertPayment(1, PRIMARY, EARLIER, null);
        insertPayment(2, PRIMARY, EARLIER, "Synthetic history");
        insertPayment(3, PRIMARY, LATER, "Synthetic history");
        insertPayment(4, OTHER, LATER, "Other synthetic account");
    }

    private void insertPayment(int number, String accountId, String timestamp, String description) {
        jdbc.update("""
                INSERT INTO payments (id, account_id, payment_reference, idempotency_key, amount,
                                      currency, description, status, created_at, updated_at)
                VALUES (?::uuid, ?::uuid, ?, 'read-fixture', 250.00,
                        'USD', ?, 'COMPLETED', ?::timestamptz, ?::timestamptz)
                """, id(number), accountId, "PAY-READ-" + number, description, timestamp, timestamp);
    }

    private String id(int number) {
        return "50000000-0000-4000-8000-00000000000" + number;
    }
}
