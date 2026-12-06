package com.openai.epubtool;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 極簡 PDF 寫入器：每頁一張 JPEG（DCTDecode）圖片。
 * Android 內建的 PdfDocument 會把圖片以無損方式存入，檔案很大；這裡直接嵌入 JPEG，才能真正瘦身。
 */
final class JpegPdfWriter {
    private static final Charset ASCII = Charset.forName("US-ASCII");

    private final OutputStream out;
    private long pos;
    private final List<Long> offsets = new ArrayList<>();
    private final List<Integer> pageIds = new ArrayList<>();

    JpegPdfWriter(OutputStream out) throws IOException {
        this.out = out;
        offsets.add(0L); // 物件 0
        offsets.add(-1L); // 1：Catalog（最後寫）
        offsets.add(-1L); // 2：Pages（最後寫）
        write("%PDF-1.4\n");
        writeRaw(new byte[]{'%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'});
    }

    long bytesWritten() {
        return pos;
    }

    /** 加入一頁：寬高以 pt（1/72 吋）為單位，jpeg 為圖片內容。 */
    void addPage(float widthPt, float heightPt, byte[] jpeg, int pxW, int pxH) throws IOException {
        int img = newObj();
        write(String.format(Locale.US,
                "<< /Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length %d >>\nstream\n",
                pxW, pxH, jpeg.length));
        writeRaw(jpeg);
        write("\nendstream\nendobj\n");

        byte[] content = String.format(Locale.US, "q %.3f 0 0 %.3f 0 0 cm /Im0 Do Q", widthPt, heightPt).getBytes(ASCII);
        int cont = newObj();
        write("<< /Length " + content.length + " >>\nstream\n");
        writeRaw(content);
        write("\nendstream\nendobj\n");

        int page = newObj();
        write(String.format(Locale.US,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.3f %.3f] /Resources << /XObject << /Im0 %d 0 R >> >> /Contents %d 0 R >>\nendobj\n",
                widthPt, heightPt, img, cont));
        pageIds.add(page);
    }

    void finish() throws IOException {
        offsets.set(2, pos);
        StringBuilder kids = new StringBuilder();
        for (int id : pageIds) kids.append(id).append(" 0 R ");
        write("2 0 obj\n<< /Type /Pages /Kids [" + kids + "] /Count " + pageIds.size() + " >>\nendobj\n");
        offsets.set(1, pos);
        write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        long xref = pos;
        StringBuilder sb = new StringBuilder();
        sb.append("xref\n0 ").append(offsets.size()).append("\n");
        sb.append("0000000000 65535 f \n");
        for (int i = 1; i < offsets.size(); i++) {
            sb.append(String.format(Locale.US, "%010d 00000 n \n", offsets.get(i)));
        }
        sb.append("trailer\n<< /Size ").append(offsets.size()).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        write(sb.toString());
        out.flush();
    }

    private int newObj() throws IOException {
        int id = offsets.size();
        offsets.add(pos);
        write(id + " 0 obj\n");
        return id;
    }

    private void write(String s) throws IOException {
        writeRaw(s.getBytes(ASCII));
    }

    private void writeRaw(byte[] b) throws IOException {
        out.write(b);
        pos += b.length;
    }
}
