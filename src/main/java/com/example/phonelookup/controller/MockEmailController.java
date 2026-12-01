package com.example.phonelookup.controller;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v3/Emails")
@Profile("!prod")
public class MockEmailController {

    private static final Pattern EMAIL = Pattern.compile(
            "^[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}$");

    private static final Set<String> DISPOSABLE_DOMAINS = Set.of(
            "mailinator.com",
            "tempmail.com",
            "guerrillamail.com",
            "10minutemail.com",
            "yopmail.com");

    private static final Set<String> ROLE_LOCALS = Set.of(
            "admin",
            "info",
            "support",
            "sales",
            "contact",
            "help",
            "noreply",
            "no-reply");

    private static final Map<String, String> FREE_PROVIDERS = Map.of(
            "gmail.com", "Gmail",
            "googlemail.com", "Gmail",
            "yahoo.com", "Yahoo",
            "yahoo.co.in", "Yahoo",
            "outlook.com", "Outlook",
            "hotmail.com", "Outlook",
            "live.com", "Outlook",
            "rediffmail.com", "Rediffmail");

    @GetMapping("/{email:.+}")
    public Map<String, Object> mockEmailLookup(@PathVariable String email) {
        return inspect(email);
    }

    Map<String, Object> inspect(String rawEmail) {
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        boolean syntaxValid = EMAIL.matcher(email).matches() && !email.contains("..");

        String localPart = "";
        String domain = "";
        if (syntaxValid) {
            int at = email.lastIndexOf('@');
            localPart = email.substring(0, at);
            domain = email.substring(at + 1);
        }

        boolean disposable = DISPOSABLE_DOMAINS.contains(domain);
        boolean roleAccount = ROLE_LOCALS.contains(localPart);
        boolean freeProvider = FREE_PROVIDERS.containsKey(domain);
        String provider = freeProvider ? FREE_PROVIDERS.get(domain) : domain;
        String verdict = !syntaxValid ? "Invalid" : disposable ? "Risky" : "Valid";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("valid", syntaxValid);
        body.put("verdict", verdict);
        body.put("local_part", localPart);
        body.put("domain", domain);
        body.put("provider", provider);
        body.put("free_provider", freeProvider);
        body.put("disposable", disposable);
        body.put("role_account", roleAccount);
        body.put("mx_found", syntaxValid);
        return body;
    }
}
