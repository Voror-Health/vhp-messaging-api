package org.endeavourhealth.messagingapi.security;

import jakarta.ws.rs.core.SecurityContext;
import org.junit.jupiter.api.Test;

import java.security.Principal;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SecurityUtilsTest {

    private static SecurityContext context(String name, Set<String> roles) {
        Principal principal = name == null ? null : () -> name;
        return new SecurityContext() {
            @Override
            public Principal getUserPrincipal() {
                return principal;
            }

            @Override
            public boolean isUserInRole(String role) {
                return roles.contains(role);
            }

            @Override
            public boolean isSecure() {
                return true;
            }

            @Override
            public String getAuthenticationScheme() {
                return "Bearer";
            }
        };
    }

    @Test
    void uuidPrincipalIsUsedAsIs() {
        UUID id = UUID.randomUUID();
        assertEquals(id, SecurityUtils.getCurrentUserId(context(id.toString(), Set.of())));
    }

    @Test
    void casdoorUserNameMapsToStableUuid() {
        UUID first = SecurityUtils.getCurrentUserId(context("sftp-reader", Set.of()));
        UUID second = SecurityUtils.getCurrentUserId(context("sftp-reader", Set.of()));
        UUID other = SecurityUtils.getCurrentUserId(context("someone-else", Set.of()));

        assertNotNull(first);
        assertEquals(first, second);
        assertNotEquals(first, other);
    }

    @Test
    void noPrincipalGivesNull() {
        assertNull(SecurityUtils.getCurrentUserId(context(null, Set.of())));
        assertNull(SecurityUtils.getCurrentUserId(null));
    }

    @Test
    void rolesComeFromSecurityContext() {
        SecurityContext sc = context("u", Set.of("vhp_messaging_post"));
        assertTrue(SecurityUtils.hasRole(sc, "vhp_messaging_post"));
        assertFalse(SecurityUtils.hasRole(sc, "vhp_messaging_get"));
    }
}
