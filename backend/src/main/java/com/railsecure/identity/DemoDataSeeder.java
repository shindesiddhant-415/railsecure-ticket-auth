package com.railsecure.identity;

import com.railsecure.common.RailSecureProperties;
import com.railsecure.sync.ShiftAndAssignmentService;
import com.railsecure.ticketing.TicketingService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Seeds local demo accounts, enrolled devices, coach assignment and initial fictional tickets.
 * Strictly gated by railsecure.demo.enabled=true so sample accounts NEVER exist outside local demo mode.
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final RailSecureProperties props;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final TicketingService ticketing;
    private final ShiftAndAssignmentService shifts;

    public DemoDataSeeder(RailSecureProperties props,
                          JdbcTemplate jdbc,
                          PasswordEncoder encoder,
                          TicketingService ticketing,
                          ShiftAndAssignmentService shifts) {
        this.props = props;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.ticketing = ticketing;
        this.shifts = shifts;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (props.demo() == null || !props.demo().enabled()) {
            log.info("Demo mode disabled — skipping sample account seeding.");
            return;
        }

        UUID issuerId = seedUser("issuer", "Ananya Rao (Counter Issuer)", "issuer@railsecure-demo.local", "ISSUER", "RailDemo!2027");
        UUID checker1Id = seedUser("checker1", "Rohan Kulkarni (Checker C1 Primary)", "checker1@railsecure-demo.local", "CHECKER", "RailDemo!2027");
        UUID checker2Id = seedUser("checker2", "Meera Nair (Checker Secondary)", "checker2@railsecure-demo.local", "CHECKER", "RailDemo!2027");
        UUID supervisorId = seedUser("supervisor", "Vikram Iyer (Shift Supervisor)", "supervisor@railsecure-demo.local", "SUPERVISOR", "RailDemo!2027");
        seedUser("admin", "Priya Deshmukh (System Admin)", "admin@railsecure-demo.local", "ADMIN", "RailDemo!2027");

        // Pre-enroll two demo checker devices so offline comparison works immediately
        seedDevice("DEV-CHECKER-01", "Rohan Handheld #1 (Primary C1)", checker1Id, "PWA-Phone");
        seedDevice("DEV-CHECKER-02", "Meera Handheld #2 (Secondary)", checker2Id, "PWA-Phone");

        // Assign DEV-CHECKER-01 as primary for DR-101-20270101 coach C1 (KVR -> GDP)
        Integer assignCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM coach_assignments WHERE run_id = 'DR-101-20270101' AND coach_code = 'C1'",
                Integer.class);
        if (assignCount == null || assignCount == 0) {
            StaffPrincipal sup = new StaffPrincipal(supervisorId, "supervisor", "Vikram Iyer",
                    "supervisor@railsecure-demo.local", "SUPERVISOR", "", true);
            shifts.assignCoach("DR-101-20270101", "C1", "KVR", "GDP",
                    "DEV-CHECKER-01", checker1Id, "ASSIGNED_MODE", false,
                    "Initial demo shift primary assignment", sup);
        }

        // Seed 2 starter bookings if database has zero tickets
        Integer tktCount = jdbc.queryForObject("SELECT COUNT(*) FROM tickets", Integer.class);
        if (tktCount == null || tktCount == 0) {
            StaffPrincipal issuer = new StaffPrincipal(issuerId, "issuer", "Ananya Rao",
                    "issuer@railsecure-demo.local", "ISSUER", "", true);
            ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                    "DEMO_SEED", "DRB-SEED001", "DR-101-20270101", "2S", "C1", 1,
                    List.of("Arjun Verma (Demo)"), "COUNTER_PAPER", "DEMO_SEED:DRB-SEED001:v1"
            ), issuer);
            ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                    "DEMO_SEED", "DRB-SEED002", "DR-101-20270101", "3A", "C1", 2,
                    List.of("Kavya Menon (Demo)", "Dev Patel (Demo)"), "HOME_PDF", "DEMO_SEED:DRB-SEED002:v1"
            ), issuer);
            log.info("Seeded demo accounts, 2 devices, C1 primary assignment, and 2 starter bookings (3 tickets).");
        }
    }

    private UUID seedUser(String username, String displayName, String email, String role, String rawPassword) {
        List<UUID> existing = jdbc.queryForList(
                "SELECT staff_id FROM staff_users WHERE username = ?", UUID.class, username);
        if (!existing.isEmpty()) return existing.getFirst();
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO staff_users (staff_id, username, display_name, email, password_hash, role, active)
                VALUES (?, ?, ?, ?, ?, ?, TRUE)
                """, id, username, displayName, email, encoder.encode(rawPassword), role);
        return id;
    }

    private void seedDevice(String deviceId, String label, UUID staffId, String platform) {
        jdbc.update("""
                INSERT INTO enrolled_devices (device_id, label, staff_id, platform, status)
                VALUES (?, ?, ?, ?, 'ACTIVE')
                ON CONFLICT (device_id) DO NOTHING
                """, deviceId, label, staffId, platform);
    }
}
