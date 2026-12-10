package com.currencyanalyzer.config;

import com.currencyanalyzer.auth.AccountStatusFilter;
import com.currencyanalyzer.auth.KnowledgeAdminService;
import com.currencyanalyzer.auth.PersistentSessionFilter;
import com.currencyanalyzer.auth.PersistentSessionService;
import com.currencyanalyzer.auth.UserRepository;
import com.currencyanalyzer.pubsub.PubSubAuthenticationFilter;
import com.currencyanalyzer.pubsub.PubSubOidcVerifier;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRepository;

import java.io.IOException;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class WebSecurityConfig {

    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        return CookieCsrfTokenRepository.withHttpOnlyFalse();
    }

    @Bean
    @Order(1)
    @SuppressWarnings("java:S4502") // Stateless Google OIDC Bearer JWT push endpoints; session cookies are never used
    SecurityFilterChain pubsubSecurityFilterChain(
        HttpSecurity http,
        PubSubOidcVerifier oidcVerifier
    ) throws Exception {
        http
            .securityMatcher("/internal/pubsub/**")
            .csrf(csrf -> csrf.ignoringRequestMatchers("/internal/pubsub/**"))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .addFilterBefore(
                new PubSubAuthenticationFilter(oidcVerifier),
                UsernamePasswordAuthenticationFilter.class
            )
            .authorizeHttpRequests(authorize -> authorize
                .anyRequest().hasAuthority(PubSubAuthenticationFilter.AUTHORITY_PUBSUB_PUSH)
            )
            .formLogin(form -> form.disable())
            .httpBasic(basic -> basic.disable())
            .logout(logout -> logout.disable())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, exception) ->
                    writeJson(response, HttpServletResponse.SC_FORBIDDEN,
                        "{\"success\":false,\"error\":\"Forbidden\"}"))
                .accessDeniedHandler((request, response, exception) ->
                    writeJson(response, HttpServletResponse.SC_FORBIDDEN,
                        "{\"success\":false,\"error\":\"Forbidden\"}"))
            );

        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain securityFilterChain(
        HttpSecurity http,
        CsrfTokenRepository csrfTokenRepository,
        UserRepository userRepository,
        KnowledgeAdminService knowledgeAdminService,
        PersistentSessionService persistentSessionService
    ) throws Exception {
        http
            .csrf(csrf -> csrf
                .ignoringRequestMatchers("/api/auth/register", "/api/auth/login")
                .csrfTokenRepository(csrfTokenRepository)
                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
            .addFilterBefore(
                new PersistentSessionFilter(persistentSessionService),
                UsernamePasswordAuthenticationFilter.class
            )
            .addFilterAfter(
                new AccountStatusFilter(userRepository, knowledgeAdminService),
                UsernamePasswordAuthenticationFilter.class
            )
            .authorizeHttpRequests(authorize -> authorize
                .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                .requestMatchers(
                    "/",
                    "/index.html",
                    "/login.html",
                    "/dashboard.html",
                    "/*.css",
                    "/*.js",
                    "/pages/**",
                    "/static/**",
                    "/api/auth/register",
                    "/api/auth/login",
                    "/api/auth/status",
                    "/api/auth/csrf",
                    "/api/ai/status",
                    "/actuator/health",
                    "/actuator/health/**",
                    "/actuator/prometheus",
                    "/metrics"
                ).permitAll()
                // GET /api/live-rates and /ws/live-rates both stay on this authenticated rule.
                .anyRequest().authenticated()
            )
            .formLogin(form -> form.disable())
            .httpBasic(basic -> basic.disable())
            .logout(logout -> logout.disable())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, exception) ->
                    writeJson(response, HttpServletResponse.SC_UNAUTHORIZED,
                        "{\"success\":false,\"error\":\"Not authenticated\"}"))
                .accessDeniedHandler((request, response, exception) ->
                    writeJson(response, HttpServletResponse.SC_FORBIDDEN,
                        "{\"success\":false,\"error\":\"Access denied\"}"))
            );

        return http.build();
    }

    private static void writeJson(HttpServletResponse response, int status, String body) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(body);
    }
}
