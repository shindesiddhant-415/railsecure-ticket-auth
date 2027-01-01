package com.railsecure.common;

import com.railsecure.identity.StaffPrincipal;
import com.railsecure.ticketing.TicketingService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local-only fixture generator for testing valid, home-reprint, group, cancelled, altered & unreserved samples.
 * Strictly disabled when railsecure.demo.enabled=false!
 */
@RestController
@RequestMapping("/api/v1/demo")
public class DemoFixtureController {
    private final RailSecureProperties props;
    private final TicketingService ticketing;

    public DemoFixtureController(RailSecureProperties props, TicketingService ticketing) {
        this.props = props;
        this.ticketing = ticketing;
    }

    @PostMapping("/fixtures")
    public Map<String, Object> generateFixtures(@AuthenticationPrincipal StaffPrincipal actor) {
        if (props.demo() == null || !props.demo().enabled()) {
            throw ApiException.forbidden("DEMO_DISABLED", "Demo fixture generator is disabled outside local demo mode.");
        }
        if (actor == null) {
            throw ApiException.unauthorized("UNAUTHORIZED", "Sign in first to generate demo fixtures via the real API.");
        }

        var suffix = String.valueOf(System.currentTimeMillis() % 100000);
        var validCounter = ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                "FIXTURE_GEN", "FIX-CNT-" + suffix, "DR-101-20270101", "2S", "C1", 1,
                List.of("Fixture Counter Pax"), "COUNTER_PAPER", null
        ), actor).tickets().getFirst();

        var homeGroup = ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                "FIXTURE_GEN", "FIX-GRP-" + suffix, "DR-101-20270101", "3A", "C1", 2,
                List.of("Fixture Group A", "Fixture Group B"), "HOME_PDF", null
        ), actor).tickets();

        var toCancel = ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                "FIXTURE_GEN", "FIX-CNL-" + suffix, "DR-101-20270101", "2S", "C1", 1,
                List.of("Fixture Cancelled Pax"), "HOME_PDF", null
        ), actor).tickets().getFirst();
        var cancelled = ticketing.cancelTicket(toCancel.ticketId(), "Fixture cancellation test", actor);

        var unreserved = ticketing.issueBooking(new TicketingService.IssueBookingCommand(
                "FIXTURE_GEN", "FIX-UNR-" + suffix, "DR-501-20270101", "GEN", "GEN", 1,
                List.of("Fixture Unreserved Pax"), "COUNTER_PAPER", null
        ), actor).tickets().getFirst();

        // Tamper a real middle byte in the signature segment (never the trailing base64url padding bits!)
        String[] parts = validCounter.jwsCompact().split("\\.");
        int pos = Math.min(10, parts[2].length() / 2);
        char orig = parts[2].charAt(pos);
        String tamperedSig = parts[2].substring(0, pos) + (orig == 'A' ? 'B' : 'A') + parts[2].substring(pos + 1);
        String alteredJws = parts[0] + "." + parts[1] + "." + tamperedSig;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("validCounter", validCounter);
        out.put("homeGroup", homeGroup);
        out.put("cancelled", cancelled);
        out.put("unreserved", unreserved);
        out.put("alteredJws", alteredJws);
        out.put("malformedInput", "NOT-A-RAILSECURE-DEMO-TOKEN");
        out.put("disclaimer", props.disclaimer());
        return out;
    }
}
