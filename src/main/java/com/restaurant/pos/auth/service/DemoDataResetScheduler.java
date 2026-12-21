package com.restaurant.pos.auth.service;

import com.restaurant.pos.auth.domain.User;
import com.restaurant.pos.auth.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Nightly cleanup job for the public self-serve demo tenant (demo1@cafeqr.in).
 * Clears transient test transactions at 03:00 AM IST while keeping menu, categories,
 * tables, and configurations intact. Never touches production tenants or demo@cafeqr.in.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true")
public class DemoDataResetScheduler {

    private final UserRepository userRepository;
    private final JdbcTemplate jdbcTemplate;

    @Value("${app.demo.user-email:demo1@cafeqr.in}")
    private String demoUserEmail;

    @Value("${app.demo.reset-enabled:false}")
    private boolean resetEnabled;

    @Scheduled(cron = "0 0 3 * * *", zone = "Asia/Kolkata")
    @Transactional
    public void runNightlyReset() {
        if (!resetEnabled) {
            return;
        }
        if (demoUserEmail == null || demoUserEmail.isBlank()) {
            log.warn("[Demo Reset] Skipped: app.demo.user-email is blank.");
            return;
        }
        String normalizedEmail = demoUserEmail.trim().toLowerCase(Locale.ROOT);
        if ("demo@cafeqr.in".equals(normalizedEmail)) {
            log.warn("[Demo Reset] Safety stop: refusing to auto-reset private sales-demo account demo@cafeqr.in.");
            return;
        }
        Optional<User> demoUserOpt = userRepository.findByEmail(normalizedEmail);
        if (demoUserOpt.isEmpty() || demoUserOpt.get().getClientId() == null) {
            log.warn("[Demo Reset] Skipped: user {} not found or missing clientId.", normalizedEmail);
            return;
        }
        UUID clientId = demoUserOpt.get().getClientId();
        int cleared = resetTransientDataForClient(clientId);
        log.info("[Demo Reset] Nightly reset completed for {} (clientId={}, rowsUpdated={}).",
                normalizedEmail, clientId, cleared);
    }

    int resetTransientDataForClient(UUID clientId) {
        int total = 0;
        total += jdbcTemplate.update("DELETE FROM print_job_attempts WHERE print_job_id IN (SELECT id FROM print_jobs WHERE client_id = ?)", clientId);
        total += jdbcTemplate.update("DELETE FROM print_jobs WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM payment_allocations WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM payment_splits WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM payments WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM invoice_lines WHERE invoice_id IN (SELECT id FROM invoices WHERE client_id = ?)", clientId);
        total += jdbcTemplate.update("DELETE FROM invoices WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM order_lines WHERE order_id IN (SELECT id FROM orders WHERE client_id = ?)", clientId);
        total += jdbcTemplate.update("DELETE FROM order_tables WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM orders WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM expenses WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM waste_logs WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM cash_drawer_events WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM stock_adjustment_lines WHERE adjustment_id IN (SELECT id FROM stock_adjustments WHERE client_id = ?)", clientId);
        total += jdbcTemplate.update("DELETE FROM stock_adjustments WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM stock_transfer_lines WHERE transfer_id IN (SELECT id FROM stock_transfers WHERE client_id = ?)", clientId);
        total += jdbcTemplate.update("DELETE FROM stock_transfers WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM stock_ledgers WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM customer_loyalty WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM credit_customers WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("DELETE FROM customers WHERE client_id = ?", clientId);
        total += jdbcTemplate.update("UPDATE restaurant_tables SET status = 'AVAILABLE' WHERE client_id = ?", clientId);
        return total;
    }
}
