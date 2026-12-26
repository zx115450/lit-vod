package com.example.vod.service;

import com.example.vod.caller.CallerContext;
import com.example.vod.config.InternalProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalTokenValidatorTest {

    @AfterEach
    void tearDown() {
        CallerContext.clear();
    }

    @Test
    void shouldAcceptMatchingToken() {
        InternalTokenValidator v = new InternalTokenValidator(
                new InternalProperties("secret-token", true));
        assertDoesNotThrow(() -> v.requireValid("secret-token"));
        assertEquals(CallerContext.APP_DEFAULT, CallerContext.currentAppId());
        assertTrue(CallerContext.enforceOwnership());
    }

    @Test
    void shouldResolveAppIdFromPerAppToken() {
        InternalProperties props = new InternalProperties("legacy-token", true);
        InternalProperties.AppClient bookstore = new InternalProperties.AppClient();
        bookstore.setToken("bookstore-token");
        InternalProperties.AppClient academy = new InternalProperties.AppClient();
        academy.setToken("academy-token");
        props.getApps().put("bookstore", bookstore);
        props.getApps().put("academy", academy);

        InternalTokenValidator v = new InternalTokenValidator(props);
        v.requireValid("academy-token");
        assertEquals("academy", CallerContext.currentAppId());
        CallerContext.clear();
        v.requireValid("bookstore-token");
        assertEquals("bookstore", CallerContext.currentAppId());
    }

    @Test
    void shouldRejectMissingOrWrong() {
        InternalTokenValidator v = new InternalTokenValidator(
                new InternalProperties("secret-token", true));
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> v.requireValid(null)).getStatusCode().value());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> v.requireValid("")).getStatusCode().value());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> v.requireValid("wrong")).getStatusCode().value());
    }

    @Test
    void shouldSkipWhenDisabled() {
        InternalTokenValidator v = new InternalTokenValidator(
                new InternalProperties("secret-token", false));
        assertDoesNotThrow(() -> v.requireValid(null));
    }

    @Test
    void shouldBindYamlAppIdWhenHeaderMatchesToken() {
        InternalProperties props = new InternalProperties("legacy-token", true);
        InternalProperties.AppClient bookstore = new InternalProperties.AppClient();
        bookstore.setToken("bookstore-token");
        InternalProperties.AppClient academy = new InternalProperties.AppClient();
        academy.setToken("academy-token");
        props.getApps().put("bookstore", bookstore);
        props.getApps().put("academy", academy);

        InternalTokenValidator v = new InternalTokenValidator(props);
        v.requireValid("bookstore-token", "bookstore");
        assertEquals("bookstore", CallerContext.currentAppId());
        CallerContext.clear();

        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> v.requireValid("academy-token", "bookstore")).getStatusCode().value());
        assertEquals(401, assertThrows(ResponseStatusException.class,
                () -> v.requireValid("bookstore-token", "unknown")).getStatusCode().value());
    }
}
