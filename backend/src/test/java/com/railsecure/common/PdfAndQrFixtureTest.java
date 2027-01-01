package com.railsecure.common;

import com.railsecure.ticketing.PdfRenderService;
import com.railsecure.ticketing.TicketingService;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PdfAndQrFixtureTest {
    @TempDir
    Path tempDir;

    @Test
    void generatedQrDecodesExactCompactPayloadAndPdfRenders() throws Exception {
        RailSecureProperties props = new RailSecureProperties(
                new RailSecureProperties.Demo(true),
                "railsecure-demo.local",
                "railsecure-verifier-demo",
                "Dakshin Rail Demo",
                "DEMO • NOT VALID FOR TRAVEL",
                tempDir.resolve("keys").toString(),
                tempDir.resolve("pdfs").toString(),
                "demo-key", "test-1", List.of(), 480, 120,
                new RailSecureProperties.Sync(50, 524288),
                new RailSecureProperties.Outbox(1500, 5, false),
                new RailSecureProperties.RateLimit(false, 600, 240, 120, 30)
        );
        PdfRenderService pdf = new PdfRenderService(props);

        String samplePayload = "eyJhbGciOiJFUzI1NiIsInR5cCI6InJhaWxzZWN1cmUtZGVtbytqd3MiLCJraWQiOiJycy1kZW1vLTAxIn0.eyJqdGkiOiJUS1QtVEVTVCJ9.c2ln";
        BufferedImage img = pdf.createQrImage(samplePayload, 360);
        var result = new MultiFormatReader().decode(
                new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(img))));
        assertEquals(samplePayload, result.getText());

        TicketingService.TicketView view = new TicketingService.TicketView(
                "TKT-TEST001", "ABCD1234", UUID.randomUUID(), "DRB-TEST1", "COUNTER_UI",
                "ENT-TEST001", "Demo Pax", "C1-14", "C1", "3A",
                "DR-101", "Kaveri Express (Demo)", "DR-101-20270101", "KVR", "GDP",
                List.of("DR-101-20270101-L1", "DR-101-20270101-L2"), 1, true,
                "HOME_PDF", null, samplePayload, "rs-demo-01", "V-1234",
                "ISSUED", "PDF_PENDING", null, 0,
                Instant.now(), Instant.now().plus(12, ChronoUnit.HOURS),
                null, null, null, null, Instant.now(), false, "DEMO • NOT VALID FOR TRAVEL"
        );
        Path out = pdf.renderHomePdf(view, view.legIds());
        assertTrue(Files.exists(out));
        assertTrue(Files.size(out) > 2000);
    }
}
