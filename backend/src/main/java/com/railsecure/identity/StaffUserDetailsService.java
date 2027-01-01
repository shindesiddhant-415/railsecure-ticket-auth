package com.railsecure.identity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class StaffUserDetailsService implements UserDetailsService {

    public record EnrolledDevice(
            String deviceId,
            String label,
            UUID staffId,
            String staffUsername,
            String platform,
            String status,
            String revokedReason,
            Instant revokedAt,
            Instant enrolledAt,
            Instant lastSeenAt
    ) {}

    private final JdbcTemplate jdbc;

    public StaffUserDetailsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        return findByUsername(username)
                .orElseThrow(() -> new UsernameNotFoundException("Staff account not found: " + username));
    }

    public Optional<StaffPrincipal> findByUsername(String username) {
        List<StaffPrincipal> rows = jdbc.query("""
                SELECT staff_id, username, display_name, email, role, password_hash, active
                FROM staff_users WHERE LOWER(username) = LOWER(?)
                """, (rs, i) -> new StaffPrincipal(
                rs.getObject("staff_id", UUID.class),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("email"),
                rs.getString("role"),
                rs.getString("password_hash"),
                rs.getBoolean("active")
        ), username);
        return rows.stream().findFirst();
    }

    public Optional<StaffPrincipal.StaffView> findViewById(UUID staffId) {
        List<StaffPrincipal.StaffView> rows = jdbc.query("""
                SELECT staff_id, username, display_name, email, role, active
                FROM staff_users WHERE staff_id = ?
                """, (rs, i) -> new StaffPrincipal.StaffView(
                rs.getObject("staff_id", UUID.class),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("email"),
                rs.getString("role"),
                rs.getBoolean("active")
        ), staffId);
        return rows.stream().findFirst();
    }

    public List<StaffPrincipal.StaffView> listAllStaff() {
        return jdbc.query("""
                SELECT staff_id, username, display_name, email, role, active
                FROM staff_users ORDER BY role, username
                """, (rs, i) -> new StaffPrincipal.StaffView(
                rs.getObject("staff_id", UUID.class),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("email"),
                rs.getString("role"),
                rs.getBoolean("active")
        ));
    }

    public List<EnrolledDevice> listDevices() {
        return jdbc.query("""
                SELECT d.device_id, d.label, d.staff_id, s.username AS staff_username,
                       d.platform, d.status, d.revoked_reason, d.revoked_at, d.enrolled_at, d.last_seen_at
                FROM enrolled_devices d
                JOIN staff_users s ON s.staff_id = d.staff_id
                ORDER BY d.enrolled_at DESC
                """, (rs, i) -> new EnrolledDevice(
                rs.getString("device_id"),
                rs.getString("label"),
                rs.getObject("staff_id", UUID.class),
                rs.getString("staff_username"),
                rs.getString("platform"),
                rs.getString("status"),
                rs.getString("revoked_reason"),
                toInstant(rs.getTimestamp("revoked_at")),
                toInstant(rs.getTimestamp("enrolled_at")),
                toInstant(rs.getTimestamp("last_seen_at"))
        ));
    }

    public Optional<EnrolledDevice> findDevice(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return Optional.empty();
        List<EnrolledDevice> rows = jdbc.query("""
                SELECT d.device_id, d.label, d.staff_id, s.username AS staff_username,
                       d.platform, d.status, d.revoked_reason, d.revoked_at, d.enrolled_at, d.last_seen_at
                FROM enrolled_devices d
                JOIN staff_users s ON s.staff_id = d.staff_id
                WHERE d.device_id = ?
                """, (rs, i) -> new EnrolledDevice(
                rs.getString("device_id"),
                rs.getString("label"),
                rs.getObject("staff_id", UUID.class),
                rs.getString("staff_username"),
                rs.getString("platform"),
                rs.getString("status"),
                rs.getString("revoked_reason"),
                toInstant(rs.getTimestamp("revoked_at")),
                toInstant(rs.getTimestamp("enrolled_at")),
                toInstant(rs.getTimestamp("last_seen_at"))
        ), deviceId);
        return rows.stream().findFirst();
    }

    public void touchDevice(String deviceId) {
        jdbc.update("UPDATE enrolled_devices SET last_seen_at = ? WHERE device_id = ?",
                Timestamp.from(Instant.now()), deviceId);
    }

    private Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
