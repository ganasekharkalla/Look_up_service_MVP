package com.example.phonelookup.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

class MockEmailControllerTest {

    private final MockEmailController controller = new MockEmailController();

    @Test
    void gmailAddressIsAFreeProvider() {
        Map<String, Object> body = controller.inspect("User.Name@Gmail.com");

        assertThat(body.get("email")).isEqualTo("user.name@gmail.com");
        assertThat(body.get("valid")).isEqualTo(true);
        assertThat(body.get("verdict")).isEqualTo("Valid");
        assertThat(body.get("provider")).isEqualTo("Gmail");
        assertThat(body.get("free_provider")).isEqualTo(true);
        assertThat(body.get("disposable")).isEqualTo(false);
        assertThat(body.get("role_account")).isEqualTo(false);
        assertThat(body.get("mx_found")).isEqualTo(true);
    }

    @Test
    void disposableDomainIsRisky() {
        Map<String, Object> body = controller.inspect("person@mailinator.com");

        assertThat(body.get("valid")).isEqualTo(true);
        assertThat(body.get("verdict")).isEqualTo("Risky");
        assertThat(body.get("disposable")).isEqualTo(true);
        assertThat(body.get("free_provider")).isEqualTo(false);
    }

    @Test
    void roleAccountIsFlagged() {
        Map<String, Object> body = controller.inspect("info@acme.com");

        assertThat(body.get("valid")).isEqualTo(true);
        assertThat(body.get("verdict")).isEqualTo("Valid");
        assertThat(body.get("role_account")).isEqualTo(true);
        assertThat(body.get("domain")).isEqualTo("acme.com");
        assertThat(body.get("provider")).isEqualTo("acme.com");
    }

    @Test
    void malformedAddressIsInvalid() {
        Map<String, Object> body = controller.inspect("not-an-email");

        assertThat(body.get("valid")).isEqualTo(false);
        assertThat(body.get("verdict")).isEqualTo("Invalid");
        assertThat(body.get("mx_found")).isEqualTo(false);
        assertThat(body.get("domain")).isEqualTo("");
    }
}
