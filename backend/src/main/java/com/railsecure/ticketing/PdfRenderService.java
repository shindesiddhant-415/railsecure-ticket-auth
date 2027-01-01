package com.railsecure.ticketing;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.lowagie.text.*;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.*;
import com.railsecure.common.RailSecureProperties;
import com.railsecure.common.TimeUtil;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Generates A4 Home-Printed PDF tickets via OpenPDF + ZXing.
 * - Distinct HOME_PDF channel header ("HOME-PRINTED PDF • NOT CONTROLLED COUNTER STOCK").
 * - High-contrast QR with strict 4-module quiet zone.
 * - Continuous route-line motif connecting printed fields.
 * - Labelled physical leg-marking cells outside the QR zone.
 * - Always stamps "DEMO • NOT VALID FOR TRAVEL".
 */
@Service
public class PdfRenderService {
    private static final Color TEAL = new Color(15, 76, 92);
    private static final Color INK = new Color(26, 32, 36);
    private static final Color MUTED = new Color(92, 102, 108);
    private static final Color AMBER_BG = new Color(255, 245, 224);
    private static final Color AMBER_TEXT = new Color(140, 82, 0);
    private static final Color BORDER = new Color(205, 212, 216);
    private static final Color PAPER = new Color(248, 246, 241);

    private final RailSecureProperties props;

    public PdfRenderService(RailSecureProperties props) {
        this.props = props;
    }

    public Path renderHomePdf(TicketingService.TicketView ticket, List<String> legIds) throws Exception {
        Path dir = Path.of(props.pdfStorageDir() == null ? "./data/pdfs" : props.pdfStorageDir());
        Files.createDirectories(dir);
        Path target = dir.resolve(ticket.ticketId() + "-v" + ticket.credentialVersion() + ".pdf");

        Document doc = new Document(PageSize.A4, 36, 36, 36, 36);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PdfWriter writer = PdfWriter.getInstance(doc, out);
        doc.open();

        Font bannerFont = new Font(Font.HELVETICA, 10, Font.BOLD, AMBER_TEXT);
        Font titleFont = new Font(Font.HELVETICA, 18, Font.BOLD, TEAL);
        Font subFont = new Font(Font.HELVETICA, 9, Font.NORMAL, MUTED);
        Font labelFont = new Font(Font.HELVETICA, 7.5f, Font.BOLD, MUTED);
        Font valFont = new Font(Font.HELVETICA, 11, Font.BOLD, INK);
        Font monoFont = new Font(Font.COURIER, 9.5f, Font.BOLD, INK);
        Font smallFont = new Font(Font.HELVETICA, 8, Font.NORMAL, INK);

        // Disclaimer Banner
        PdfPTable banner = new PdfPTable(1);
        banner.setWidthPercentage(100);
        PdfPCell bCell = new PdfPCell(new Phrase(
                "DEMO • NOT VALID FOR TRAVEL   |   HOME-PRINTED PDF CHANNEL   |   " + props.operatorName().toUpperCase(),
                bannerFont));
        bCell.setBackgroundColor(AMBER_BG);
        bCell.setBorderColor(AMBER_TEXT);
        bCell.setPadding(7);
        bCell.setHorizontalAlignment(Element.ALIGN_CENTER);
        banner.addCell(bCell);
        doc.add(banner);
        doc.add(new Paragraph(" "));

        // Header Row
        PdfPTable header = new PdfPTable(new float[]{2.2f, 1f});
        header.setWidthPercentage(100);
        PdfPCell hLeft = new PdfPCell();
        hLeft.setBorder(Rectangle.NO_BORDER);
        hLeft.addElement(new Paragraph("RailSecure v2 — Journey Ticket", titleFont));
        hLeft.addElement(new Paragraph("Independent student prototype inspired by IC0000000192. " +
                "Copies of a home PDF can look identical — authenticity depends on the signed ES256 credential, version & leg history.", subFont));
        header.addCell(hLeft);

        PdfPCell hRight = new PdfPCell();
        hRight.setBorder(Rectangle.BOX);
        hRight.setBorderColor(TEAL);
        hRight.setBackgroundColor(PAPER);
        hRight.setPadding(8);
        hRight.addElement(new Paragraph("SHORT DEMO REF", labelFont));
        hRight.addElement(new Paragraph(ticket.demoRef(), new Font(Font.COURIER, 14, Font.BOLD, TEAL)));
        hRight.addElement(new Paragraph("Visual Ref: " + ticket.visualRef(), subFont));
        header.addCell(hRight);
        doc.add(header);
        doc.add(new Paragraph(" "));

        // Continuous route-line motif drawn across the fields
        PdfContentByte cb = writer.getDirectContent();
        float topY = writer.getVerticalPosition(true) - 8;
        cb.saveState();
        cb.setColorStroke(TEAL);
        cb.setLineWidth(2.2f);
        cb.moveTo(46, topY);
        cb.lineTo(548, topY);
        cb.stroke();
        cb.setColorFill(TEAL);
        cb.circle(60, topY, 4.5f);
        cb.circle(300, topY, 3.5f);
        cb.circle(534, topY, 4.5f);
        cb.fill();
        cb.restoreState();
        doc.add(new Paragraph(" "));

        // Main Split: Protected Journey Fields + QR Code (with 4-module quiet zone)
        PdfPTable main = new PdfPTable(new float[]{1.85f, 1.15f});
        main.setWidthPercentage(100);

        PdfPCell leftCell = new PdfPCell();
        leftCell.setBorderColor(BORDER);
        leftCell.setPadding(10);

        PdfPTable grid = new PdfPTable(2);
        grid.setWidthPercentage(100);
        addField(grid, "PASSENGER (FICTIONAL)", ticket.passengerLabel(), labelFont, valFont);
        addField(grid, "SERVICE / RUN", ticket.serviceCode() + " • " + ticket.serviceName(), labelFont, valFont);
        addField(grid, "ORIGIN", ticket.originCode(), labelFont, valFont);
        addField(grid, "DESTINATION", ticket.destinationCode(), labelFont, valFont);
        addField(grid, "CLASS / COACH / SEAT", ticket.travelClass() + " • " + ticket.coachCode() + " • " + ticket.seatLabel(), labelFont, valFont);
        addField(grid, "CREDENTIAL VERSION", "v" + ticket.credentialVersion() + " (" + ticket.status() + ")", labelFont, valFont);
        addField(grid, "VALID FROM", TimeUtil.formatIstShort(ticket.validFrom()), labelFont, smallFont);
        addField(grid, "VALID UNTIL", TimeUtil.formatIstShort(ticket.validUntil()), labelFont, smallFont);
        addField(grid, "ENTITLEMENT ID (STABLE)", ticket.entitlementId(), labelFont, monoFont);
        addField(grid, "SIGNING KEY (ES256)", ticket.jwsKid(), labelFont, monoFont);
        leftCell.addElement(grid);

        Paragraph note = new Paragraph("\nChecker comparison instruction: compare Origin, Destination, Class, Validity, Version and Visual Ref ("
                + ticket.visualRef() + ") against the verified screen. Never trust paper alone.", subFont);
        leftCell.addElement(note);
        main.addCell(leftCell);

        PdfPCell qrCell = new PdfPCell();
        qrCell.setBorderColor(BORDER);
        qrCell.setPadding(12);
        qrCell.setHorizontalAlignment(Element.ALIGN_CENTER);
        qrCell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        BufferedImage qrImg = createQrImage(ticket.jwsCompact(), 420);
        ByteArrayOutputStream imgOut = new ByteArrayOutputStream();
        ImageIO.write(qrImg, "PNG", imgOut);
        Image pdfQr = Image.getInstance(imgOut.toByteArray());
        pdfQr.scaleToFit(175, 175);
        pdfQr.setAlignment(Element.ALIGN_CENTER);
        qrCell.addElement(pdfQr);
        Paragraph qrCap = new Paragraph("ES256 Signed JWS • 4-module quiet zone\nKeep flat & uncreased • No watermark behind QR", subFont);
        qrCap.setAlignment(Element.ALIGN_CENTER);
        qrCell.addElement(qrCap);
        main.addCell(qrCell);
        doc.add(main);
        doc.add(new Paragraph(" "));

        // Physical Leg Marking Cells (outside QR zone)
        PdfPTable markHeader = new PdfPTable(1);
        markHeader.setWidthPercentage(100);
        PdfPCell mh = new PdfPCell(new Phrase("PHYSICAL LEG-MARKING CELLS (PUNCH / STAMP ONLY AFTER CONFIRMED BOARDING — NOT FOR PROVISIONAL OFFLINE CLAIMS)", labelFont));
        mh.setBackgroundColor(PAPER);
        mh.setBorderColor(BORDER);
        mh.setPadding(5);
        markHeader.addCell(mh);
        doc.add(markHeader);

        int cols = Math.max(1, legIds.size());
        PdfPTable legsTable = new PdfPTable(cols);
        legsTable.setWidthPercentage(100);
        for (int i = 0; i < legIds.size(); i++) {
            PdfPCell lc = new PdfPCell();
            lc.setBorderColor(TEAL);
            lc.setPadding(10);
            lc.setMinimumHeight(56);
            lc.addElement(new Paragraph("LEG " + (i + 1) + "  [ALIGN ⊕]", labelFont));
            lc.addElement(new Paragraph(legIds.get(i), monoFont));
            lc.addElement(new Paragraph("☐ Stamp / punch after online confirm", subFont));
            legsTable.addCell(lc);
        }
        doc.add(legsTable);

        doc.add(new Paragraph(" "));
        Paragraph footer = new Paragraph(
                "Channel Notice: HOME_PDF does NOT carry controlled counter serial stock or tamper-evident adhesive. " +
                "Re-downloading this PDF reproduces credential v" + ticket.credentialVersion() + " and does NOT mint a new ticket. " +
                "Ticket ID: " + ticket.ticketId() + " | Booking Ref: " + ticket.externalBookingRef() + " | Generated UTC: " + ticket.issuedAt(),
                subFont);
        doc.add(footer);

        doc.close();
        Files.write(target, out.toByteArray());
        return target;
    }

    private void addField(PdfPTable table, String label, String value, Font labelFont, Font valFont) {
        PdfPCell c = new PdfPCell();
        c.setBorder(Rectangle.BOTTOM);
        c.setBorderColor(new Color(230, 234, 236));
        c.setPaddingTop(4);
        c.setPaddingBottom(6);
        c.addElement(new Paragraph(label, labelFont));
        c.addElement(new Paragraph(value == null ? "-" : value, valFont));
        table.addCell(c);
    }

    public BufferedImage createQrImage(String content, int sizePx) throws Exception {
        QRCodeWriter writer = new QRCodeWriter();
        Map<EncodeHintType, Object> hints = Map.of(
                EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN, 4 // strict 4-module quiet zone
        );
        BitMatrix matrix = writer.encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints);
        int w = matrix.getWidth();
        int h = matrix.getHeight();
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, matrix.get(x, y) ? 0x000000 : 0xFFFFFF);
            }
        }
        return img;
    }
}
