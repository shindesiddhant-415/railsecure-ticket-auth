package com.railsecure.fleet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/fleet")
public class FleetController {

    public record StationDto(String code, String name, String region) {}
    public record LegDto(String legId, String runId, int legSeq, String fromCode, String toCode,
                         Instant departsAt, Instant arrivesAt) {}
    public record ServiceDto(String serviceCode, String serviceName, String serviceType,
                             String originCode, String destinationCode, List<String> coaches) {}
    public record RunDto(String runId, String serviceCode, String serviceName, String serviceType,
                         LocalDate journeyDate, Instant departureAt, Instant arrivalAt, String status,
                         String originCode, String destinationCode, List<String> coaches, List<LegDto> legs) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public FleetController(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @GetMapping("/stations")
    public List<StationDto> stations() {
        return jdbc.query("SELECT code, name, region FROM stations ORDER BY code",
                (rs, i) -> new StationDto(rs.getString("code"), rs.getString("name"), rs.getString("region")));
    }

    @GetMapping("/services")
    public List<ServiceDto> services() {
        return jdbc.query("""
                SELECT service_code, service_name, service_type, origin_code, destination_code, coaches_json
                FROM services ORDER BY service_code
                """, (rs, i) -> new ServiceDto(
                rs.getString("service_code"),
                rs.getString("service_name"),
                rs.getString("service_type"),
                rs.getString("origin_code"),
                rs.getString("destination_code"),
                parseCoaches(rs.getString("coaches_json"))
        ));
    }

    @GetMapping("/runs")
    public List<RunDto> runs() {
        List<LegDto> allLegs = jdbc.query("""
                SELECT leg_id, run_id, leg_seq, from_code, to_code, departs_at, arrives_at
                FROM journey_legs ORDER BY run_id, leg_seq
                """, (rs, i) -> new LegDto(
                rs.getString("leg_id"),
                rs.getString("run_id"),
                rs.getInt("leg_seq"),
                rs.getString("from_code"),
                rs.getString("to_code"),
                rs.getTimestamp("departs_at").toInstant(),
                rs.getTimestamp("arrives_at").toInstant()
        ));

        return jdbc.query("""
                SELECT r.run_id, r.service_code, s.service_name, s.service_type,
                       r.journey_date, r.departure_at, r.arrival_at, r.status,
                       s.origin_code, s.destination_code, s.coaches_json
                FROM service_runs r
                JOIN services s ON s.service_code = r.service_code
                ORDER BY r.departure_at
                """, (rs, i) -> {
            String runId = rs.getString("run_id");
            List<LegDto> legs = allLegs.stream().filter(l -> l.runId().equals(runId)).toList();
            return new RunDto(
                    runId,
                    rs.getString("service_code"),
                    rs.getString("service_name"),
                    rs.getString("service_type"),
                    rs.getDate("journey_date").toLocalDate(),
                    rs.getTimestamp("departure_at").toInstant(),
                    rs.getTimestamp("arrival_at").toInstant(),
                    rs.getString("status"),
                    rs.getString("origin_code"),
                    rs.getString("destination_code"),
                    parseCoaches(rs.getString("coaches_json")),
                    legs
            );
        });
    }

    private List<String> parseCoaches(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of("C1");
        }
    }
}
