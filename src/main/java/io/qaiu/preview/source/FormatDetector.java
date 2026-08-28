package io.qaiu.preview.source;

import io.vertx.core.buffer.Buffer;

import java.util.Locale;
import java.util.Set;

/**
 * 不信扩展名，先看魔数。
 * 送给 LibreOffice 的文件名扩展名必须正确，否则会认错解析器直接 400。
 *
 * 金山 WPS 的 .wps/.et 本质就是 CFB（doc/xls 换扩展名），按 OLE2 走即可。
 */
public final class FormatDetector {

    private static final byte[] OLE2 = {(byte)0xD0,(byte)0xCF,0x11,(byte)0xE0,
                                        (byte)0xA1,(byte)0xB1,0x1A,(byte)0xE1};
    private static final byte[] ZIP  = {0x50,0x4B,0x03,0x04};
    private static final byte[] PDF  = {0x25,0x50,0x44,0x46};   // %PDF

    private static final Set<String> DOC_EXT =
            Set.of("doc","dot","wps","wpt","docx","dotx","docm","odt","rtf");
    private static final Set<String> XLS_EXT =
            Set.of("xls","xlt","et","ett","xlsx","xltx","xlsm","xlsb","ods","csv");

    private FormatDetector() {}

    public enum Kind { DOC, XLS, PDF_PASSTHROUGH }

    public record Result(Kind kind, String ext) {}

    /**
     * @param head     文件前 512 字节
     * @param declared 业务方声明的原始文件名（仅用于消歧 doc vs xls）
     */
    public static Result detect(Buffer head, String declared) {
        String ext = extOf(declared);

        if (starts(head, PDF)) return new Result(Kind.PDF_PASSTHROUGH, "pdf");

        if (starts(head, OLE2)) {
            // CFB 容器无法只看头部区分 Word/Excel，用声明扩展名兜底
            if (XLS_EXT.contains(ext)) return new Result(Kind.XLS, "xls");
            return new Result(Kind.DOC, "doc");
        }

        if (starts(head, ZIP)) {
            if (XLS_EXT.contains(ext)) return new Result(Kind.XLS, "xlsx");
            if (DOC_EXT.contains(ext)) return new Result(Kind.DOC, "docx");
            throw new UnsupportedFormatException("zip container with unsupported ext: " + ext);
        }

        // 纯文本类
        if (ext.equals("csv")) return new Result(Kind.XLS, "csv");
        if (ext.equals("rtf") || ext.equals("txt")) return new Result(Kind.DOC, ext);

        throw new UnsupportedFormatException("unrecognized format (ext=" + ext + ")");
    }

    private static boolean starts(Buffer b, byte[] magic) {
        if (b.length() < magic.length) return false;
        for (int i = 0; i < magic.length; i++) if (b.getByte(i) != magic[i]) return false;
        return true;
    }

    public static String extOf(String name) {
        if (name == null) return "";
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static class UnsupportedFormatException extends RuntimeException {
        public UnsupportedFormatException(String m) { super(m); }
    }
}
