package com.baramej.fawtara.qr;

import com.baramej.fawtara.uuid.OmInvoiceUuidV5;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * Oman Fawtara QR code + Seller UUID (BTOM-004) — Solution Architecture v1.0.3, §4.2 / Appendix D.
 *
 *  Standard (01): 1 version | 2 type | 3 number | 4 seller name | 5 VATIN | 6 date | 7 time
 *                 | 8 total incl. VAT | 9 VAT total | 10 Seller UUID
 *  Profit margin (02): … | 8 total amount due | 9 Seller UUID
 *
 *  Seller UUID = UUIDv5(e0bc4ac8-…, UPPERCASE("1.1|01|NUMBER|NAME|VATIN|DATE|TIME|TOTAL|VAT"))
 */
public final class OmanQrCode {

    public static final String VERSION = "1.1";
    public static final String TYPE_STANDARD = "01";
    public static final String TYPE_PROFIT_MARGIN = "02";
    public static final int MAX_BASE64_LENGTH = 700;

    private OmanQrCode() {}

    public record Fields(String version, String type, String invoiceNumber, String sellerName,
                         String sellerVatin, String date, String time,
                         String totalWithVat, String vatTotal, String totalDue) {

        public boolean isProfitMargin() { return TYPE_PROFIT_MARGIN.equals(type); }
    }

    public static Fields standard(String invoiceNumber, String sellerName, String sellerVatin,
                                  String date, String time, String totalWithVat, String vatTotal) {
        return new Fields(VERSION, TYPE_STANDARD, invoiceNumber, sellerName, sellerVatin,
                date, time, totalWithVat, vatTotal, null);
    }

    public static Fields profitMargin(String invoiceNumber, String sellerName, String sellerVatin,
                                      String date, String time, String totalDue) {
        return new Fields(VERSION, TYPE_PROFIT_MARGIN, invoiceNumber, sellerName, sellerVatin,
                date, time, null, null, totalDue);
    }

    /** The exact string hashed for the Seller UUID (already upper-cased). */
    public static String sellerUuidInput(Fields f) {
        String s = f.isProfitMargin()
                ? String.join("|", f.version(), f.type(), f.invoiceNumber(), f.sellerName(),
                f.sellerVatin(), f.date(), f.time(), f.totalDue())
                : String.join("|", f.version(), f.type(), f.invoiceNumber(), f.sellerName(),
                f.sellerVatin(), f.date(), f.time(), f.totalWithVat(), f.vatTotal());
        return s.toUpperCase(Locale.ROOT);
    }

    public static String sellerUuid(Fields f) {
        return OmInvoiceUuidV5.uuidV5(OmInvoiceUuidV5.NAMESPACE, sellerUuidInput(f)).toString();
    }

    public static byte[] tlv(Fields f, String sellerUuid) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, 1, f.version());
        write(out, 2, f.type());
        write(out, 3, f.invoiceNumber());
        write(out, 4, f.sellerName());
        write(out, 5, f.sellerVatin());
        write(out, 6, f.date());
        write(out, 7, f.time());
        if (f.isProfitMargin()) {
            write(out, 8, f.totalDue());
            write(out, 9, sellerUuid);
        } else {
            write(out, 8, f.totalWithVat());
            write(out, 9, f.vatTotal());
            write(out, 10, sellerUuid);
        }
        return out.toByteArray();
    }

    public static String tlvBase64(Fields f, String sellerUuid) {
        String b64 = Base64.getEncoder().encodeToString(tlv(f, sellerUuid));
        if (b64.length() > MAX_BASE64_LENGTH) {
            throw new IllegalArgumentException("QR Base64 exceeds " + MAX_BASE64_LENGTH
                    + " characters (" + b64.length() + ") — seller name or invoice number too long");
        }
        return b64;
    }

    private static void write(ByteArrayOutputStream out, int tag, String value) {
        if (value == null) throw new IllegalArgumentException("QR tag " + tag + " has no value");
        byte[] v = value.getBytes(StandardCharsets.UTF_8);
        if (v.length > 255) throw new IllegalArgumentException("QR tag " + tag + " longer than 255 bytes");
        out.write(tag);
        out.write(v.length);
        out.write(v, 0, v.length);
    }
}