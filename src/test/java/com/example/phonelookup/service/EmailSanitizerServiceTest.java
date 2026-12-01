package com.example.phonelookup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.example.phonelookup.exception.InvalidEmailException;

class EmailSanitizerServiceTest {

    private final EmailSanitizerService sanitizer = new EmailSanitizerService();

    @Test
    void trimsLowercasesAndStripsMailto() {
        assertThat(sanitizer.sanitize("  mailto:User@Gmail.com ")).isEqualTo("user@gmail.com");
    }

    @Test
    void blankEmailIsRejected() {
        assertThatThrownBy(() -> sanitizer.sanitize("  "))
                .isInstanceOf(InvalidEmailException.class)
                .hasMessageContaining("blank");
    }

    @Test
    void malformedEmailIsRejected() {
        assertThatThrownBy(() -> sanitizer.sanitize("not-an-email"))
                .isInstanceOf(InvalidEmailException.class)
                .hasMessageContaining("Invalid email address");
    }
}
