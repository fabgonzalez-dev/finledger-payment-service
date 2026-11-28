package com.finledger.payment.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.finledger.payment.dto.PaymentRequest;
import com.finledger.payment.support.PostgresTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.net.URI;
import java.util.UUID;
import java.util.stream.Stream;

import static com.finledger.payment.support.PostgresTestSupport.PRIMARY_ACCOUNT_ID;
import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
class PaymentApiIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> postgres = PostgresTestSupport.newDatabase();

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void resetIsolatedDemo() throws Exception {
        PostgresTestSupport.resetDemoData(dataSource, true);
    }

    @Test
    void createsPaymentAndExposesTheCommittedRecordAndBalance() {
        var response = post(request("250.00", "USD", "Invoice"), "create");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(response.getHeaders().getLocation()).isEqualTo(URI.create("/api/v1/payments/" + body.path("paymentId").asText()));
        assertThat(body.path("accountId").asText()).isEqualTo(PRIMARY_ACCOUNT_ID.toString());
        assertThat(body.path("description").asText()).isEqualTo("Invoice");
        assertThat(body.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(rest.getForObject("/api/v1/payments/" + body.path("paymentId").asText(), JsonNode.class)).isEqualTo(body);
        assertThat(rest.getForObject("/api/v1/accounts/" + PRIMARY_ACCOUNT_ID + "/payments", JsonNode.class)
                .path("content").get(0)).isEqualTo(body);
        assertState("750.00", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"250", "250.0", "250.00"})
    void sequentialRetriesReturnTheExactOriginalResponse(String amount) {
        JsonNode original = post(request("250.00", "USD", "Invoice"), "replay").getBody();
        var replay = post(request(amount, "USD", "Invoice"), "replay");
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isEqualTo(original);
        assertState("750.00", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FROZEN", "CLOSED", "ACTIVE"})
    void completedRetryIgnoresLaterAccountStateAndBalanceChanges(String status) {
        JsonNode original = post(request("250.00", "USD", "Invoice"), "replay-changed-account").getBody();
        jdbc.update("UPDATE accounts SET balance = 0, status = ? WHERE id = ?", status, PRIMARY_ACCOUNT_ID);
        var replay = post(request("250.00", "USD", "Invoice"), "replay-changed-account");
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isEqualTo(original);
        assertState("0.00", 1);
    }

    @ParameterizedTest
    @MethodSource("conflictingRequests")
    void conflictingReuseReturns409WithoutChangingTheOriginal(PaymentRequest different) {
        JsonNode original = post(request("250.00", "USD", "Invoice"), "conflict").getBody();
        assertError(post(different, "conflict"), HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT");
        assertThat(rest.getForObject("/api/v1/payments/" + original.path("paymentId").asText(), JsonNode.class))
                .isEqualTo(original);
        assertState("750.00", 1);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" Invoice "})
    void descriptionsPreserveNullEmptyAndWhitespaceOnExactReplay(String description) {
        var input = request("250.00", "USD", description);
        JsonNode original = post(input, "description").getBody();
        var replay = post(input, "description");
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isEqualTo(original);
        if (description == null) {
            assertError(post(request("250.00", "USD", ""), "description"),
                    HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT");
        }
        assertState("750.00", 1);
    }

    @Test
    void sameKeyCanBeUsedIndependentlyByAnotherAccount() {
        var first = post(request("250.00", "USD", "Invoice"), "scoped-key");
        var second = post(new PaymentRequest(UUID.fromString("10000000-0000-4000-8000-000000000002"),
                new BigDecimal("250.00"), "USD", "Invoice"), "scoped-key");
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody().path("paymentId")).isNotEqualTo(first.getBody().path("paymentId"));
        assertState("750.00", 2);
        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE account_number = 'ACC-1002'",
                BigDecimal.class)).isEqualByComparingTo("4750.00");
    }

    @Test
    void keysRemainCaseSensitive() {
        assertThat(post(request("250", "USD", "Invoice"), "Case-Key").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(post(request("250", "USD", "Invoice"), "case-key").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertState("500.00", 2);
    }

    @ParameterizedTest
    @MethodSource("invalidKeys")
    void rejectsMissingBlankOrOversizedKeys(String key) {
        var result = post(request("250", "USD", "Invoice"), key);
        assertError(result, HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertThat(result.getBody().path("fieldErrors").findValuesAsText("field")).contains("Idempotency-Key");
        assertState("1000.00", 0);
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void rejectsInvalidBodyFieldsWithoutDebiting(PaymentRequest request, String field) {
        var result = post(request, "invalid-input");
        assertError(result, HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertThat(result.getBody().path("fieldErrors").findValuesAsText("field")).contains(field);
        assertState("1000.00", 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "null", "{\"accountId\":\"not-a-uuid\",\"amount\":250,\"currency\":\"USD\"}"})
    void rejectsMalformedJsonAndIdentifiers(String body) {
        assertError(post(body, "malformed"), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        assertState("1000.00", 0);
    }

    @ParameterizedTest
    @CsvSource({"3, INSUFFICIENT_FUNDS", "4, INVALID_ACCOUNT_STATE", "5, CURRENCY_MISMATCH"})
    void rejectsBusinessFailuresWithoutChangingPersistedState(int accountNumber, String code) {
        var before = jdbc.queryForList("SELECT id, balance, status FROM accounts ORDER BY id");
        var input = new PaymentRequest(UUID.fromString("10000000-0000-4000-8000-00000000000" + accountNumber),
                new BigDecimal("250.00"), "USD", "Invoice");
        assertError(post(input, "business-failure"), HttpStatus.UNPROCESSABLE_ENTITY, code);
        assertThat(jdbc.queryForList("SELECT id, balance, status FROM accounts ORDER BY id")).isEqualTo(before);
        assertState("1000.00", 0);
    }

    @Test
    void rejectsMissingAccountWith404() {
        var input = new PaymentRequest(UUID.fromString("99999999-0000-4000-8000-000000000001"),
                new BigDecimal("250.00"), "USD", "Invoice");
        assertError(post(input, "missing-account"), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        assertState("1000.00", 0);
    }

    private ResponseEntity<JsonNode> post(Object body, String key) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return rest.exchange("/api/v1/payments", HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private void assertError(ResponseEntity<JsonNode> result, HttpStatus status, String code) {
        assertThat(result.getStatusCode()).isEqualTo(status);
        assertThat(result.getBody()).isNotNull();
        assertThat(result.getBody().path("code").asText()).isEqualTo(code);
        assertThat(result.getBody().path("path").asText()).isEqualTo("/api/v1/payments");
        assertThat(result.getBody().has("trace")).isFalse();
        assertThat(result.getBody().has("exception")).isFalse();
    }

    private void assertState(String balance, long payments) {
        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                PRIMARY_ACCOUNT_ID)).isEqualByComparingTo(balance);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isEqualTo(payments);
    }

    private static Stream<String> invalidKeys() {
        return Stream.of(null, "", "   ", "k".repeat(129));
    }

    private static Stream<PaymentRequest> conflictingRequests() {
        return Stream.of(request("251", "USD", "Invoice"), request("250", "EUR", "Invoice"),
                request("250", "USD", null), request("250", "USD", ""));
    }

    private static Stream<Arguments> invalidRequests() {
        return Stream.of(
                Arguments.of(new PaymentRequest(null, new BigDecimal("250"), "USD", null), "accountId"),
                Arguments.of(new PaymentRequest(PRIMARY_ACCOUNT_ID, null, "USD", null), "amount"),
                Arguments.of(request("0", "USD", null), "amount"),
                Arguments.of(request("-1", "USD", null), "amount"),
                Arguments.of(request("250.000", "USD", null), "amount"),
                Arguments.of(request("0.001", "USD", null), "amount"),
                Arguments.of(request("100000000000000000.00", "USD", null), "amount"),
                Arguments.of(request("250", null, null), "currency"),
                Arguments.of(request("250", "usd", null), "currency"),
                Arguments.of(request("250", " USD", null), "currency"),
                Arguments.of(request("250", "US", null), "currency"),
                Arguments.of(request("250", "USD", "x".repeat(256)), "description"));
    }

    private static PaymentRequest request(String amount, String currency, String description) {
        return new PaymentRequest(PRIMARY_ACCOUNT_ID, new BigDecimal(amount), currency, description);
    }
}
