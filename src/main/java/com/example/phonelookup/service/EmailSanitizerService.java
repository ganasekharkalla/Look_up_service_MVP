package com.example.phonelookup.service;

import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.example.phonelookup.exception.InvalidEmailException;

@Service
public class EmailSanitizerService {

    private static final Pattern EMAIL = Pattern.compile(
            "^[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}$");

    public String sanitize(String rawEmail) {
        if (!StringUtils.hasText(rawEmail)) {
            throw new InvalidEmailException("Email must not be null or blank");
        }

        String cleaned = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (cleaned.startsWith("mailto:")) {
            cleaned = cleaned.substring("mailto:".length());
        }

        if (!EMAIL.matcher(cleaned).matches() || cleaned.contains("..")) {
            throw new InvalidEmailException("Invalid email address: " + rawEmail);
        }
        return cleaned;
    }
}
