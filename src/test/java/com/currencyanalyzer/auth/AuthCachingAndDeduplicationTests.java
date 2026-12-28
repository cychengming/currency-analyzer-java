package com.currencyanalyzer.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthCachingAndDeduplicationTests {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    @Test
    @SuppressWarnings("unchecked")
    void cachesUserLookupsBrieflyExpiresAfterTtlAndEvictsImmediatelyOnMutations() {
        JdbcClient jdbcClient = mock(JdbcClient.class);
        JdbcClient.StatementSpec selectSpec = mock(JdbcClient.StatementSpec.class);
        JdbcClient.MappedQuerySpec<UserAccount> mappedSpec = mock(JdbcClient.MappedQuerySpec.class);
        JdbcClient.StatementSpec updateSpec = mock(JdbcClient.StatementSpec.class);

        UserAccount activeMember = new UserAccount(
            7L, "alice", "hash", UserRole.MEMBER, "ACTIVE", "Alice", NOW, null
        );
        when(jdbcClient.sql(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            return sql.trim().startsWith("SELECT") ? selectSpec : updateSpec;
        });
        when(selectSpec.param(anyString(), any())).thenReturn(selectSpec);
        when(selectSpec.query(any(RowMapper.class))).thenReturn(mappedSpec);
        when(mappedSpec.optional()).thenReturn(Optional.of(activeMember));
        when(updateSpec.param(anyString(), any())).thenReturn(updateSpec);
        when(updateSpec.update()).thenReturn(1);

        AtomicLong nanos = new AtomicLong(0L);
        UserRepository repo = new UserRepository(
            jdbcClient,
            Clock.fixed(NOW, ZoneOffset.UTC),
            Duration.ofSeconds(10),
            nanos::get
        );

        assertEquals(Optional.empty(), repo.findByUsername("  "));
        assertTrue(repo.findByUsername("Alice").isPresent());
        assertTrue(repo.findByUsername("ALICE").isPresent());
        verify(mappedSpec, times(1)).optional();

        // Advance beyond 10s TTL -> refreshes from DB
        nanos.addAndGet(Duration.ofSeconds(11).toNanos());
        assertTrue(repo.findByUsername("alice").isPresent());
        verify(mappedSpec, times(2)).optional();

        // Role/status update evicts immediately so next lookup reads DB
        repo.updateRoleStatusAndDisplayName(7L, UserRole.ADMIN, "DISABLED", "Alice");
        assertTrue(repo.findByUsername("alice").isPresent());
        verify(mappedSpec, times(3)).optional();

        // Password change & login timestamp mutations also evict immediately
        repo.updatePasswordHash(7L, "new-hash");
        assertTrue(repo.findByUsername("alice").isPresent());
        verify(mappedSpec, times(4)).optional();

        repo.recordLastLogin(7L);
        assertTrue(repo.findByUsername("alice").isPresent());
        verify(mappedSpec, times(5)).optional();
    }

    @Test
    void persistentSessionFilterPassesAccountAttributeSoAccountStatusFilterSkipsDuplicateLookup() throws Exception {
        UserAccount alice = new UserAccount(
            9L, "alice", "hash", UserRole.MEMBER, "ACTIVE", "Alice", NOW, null
        );
        PersistentSessionService sessionService = mock(PersistentSessionService.class);
        UserRepository userRepository = mock(UserRepository.class);
        KnowledgeAdminService adminService = mock(KnowledgeAdminService.class);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/settings");
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(sessionService.validateRequestCookie(request, response)).thenReturn(Optional.of(alice));
        when(sessionService.resolveEffectiveRole(alice)).thenReturn(UserRole.MEMBER);
        when(adminService.isAdminUsername("alice")).thenReturn(false);

        PersistentSessionFilter persistentFilter = new PersistentSessionFilter(sessionService);
        AccountStatusFilter statusFilter = new AccountStatusFilter(userRepository, adminService);
        FilterChain terminalChain = (req, res) -> assertEquals(
            "alice",
            SecurityContextHolder.getContext().getAuthentication().getName()
        );

        try {
            persistentFilter.doFilter(request, response, (req, res) -> {
                assertSame(alice, req.getAttribute(PersistentSessionFilter.REQUEST_ACCOUNT_ATTR));
                statusFilter.doFilter(req, res, terminalChain);
            });
            assertEquals(HttpServletResponse.SC_OK, response.getStatus());
            verify(userRepository, times(0)).findByUsername(anyString());
        } finally {
            SecurityContextHolder.clearContext();
        }

        // Pre-populated Spring session without PersistentSessionFilter attribute falls back to UserRepository
        MockHttpServletRequest fallbackReq = new MockHttpServletRequest("GET", "/api/settings");
        MockHttpServletResponse fallbackRes = new MockHttpServletResponse();
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken("alice", null, UserRole.MEMBER.authorities())
        );
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        try {
            statusFilter.doFilter(fallbackReq, fallbackRes, terminalChain);
            verify(userRepository, times(1)).findByUsername("alice");
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
