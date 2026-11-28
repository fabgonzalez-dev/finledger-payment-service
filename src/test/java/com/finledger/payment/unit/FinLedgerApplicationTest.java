package com.finledger.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finledger.payment.FinLedgerApplication;
import com.finledger.payment.repository.AccountRepository;
import com.finledger.payment.repository.PaymentRepository;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import static org.assertj.core.api.Assertions.assertThat;

@ActiveProfiles("bootstrap-test")
@SpringBootTest(classes = FinLedgerApplication.class)
class FinLedgerApplicationTest {

    @MockitoBean
    private AccountRepository accounts;

    @MockitoBean
    private PaymentRepository payments;

    @Autowired
    private ApplicationContext context;

    @Test
    void loadsApplicationAndWebInfrastructureWithoutDatabase() {
        assertThat(context.getBean(FinLedgerApplication.class)).isNotNull();
        assertThat(context.getBean(ObjectMapper.class)).isNotNull();
        assertThat(context.getBean(Validator.class)).isNotNull();
        assertThat(context.getBean(RequestMappingHandlerAdapter.class)).isNotNull();
        assertThat(context.getEnvironment().getProperty("spring.application.name"))
                .isEqualTo("finledger-payment-service");
    }
}
