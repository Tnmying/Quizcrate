package pdfprobe;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict tokenization: a partially understood answer row is never partially applied. */
public final class AnswerTableParser {
    private static final String LETTER = "A-Za-zＡ-Ｚａ-ｚ";
    private static final Pattern ENTRY = Pattern.compile(
        "(?:[（(][\\t \u3000]*)?([0-9０-９]{1,5})(?:[\\t \u3000]*[.．、:：)）][\\t \u3000]*|[\\t \u3000]+)"
        + "([" + LETTER + "]{1,26}(?:[\\t \u3000、,，/]+[" + LETTER + "]{1,26}){0,25}|正确|错误|对|错|[√×✓✗✔✘])");

    private AnswerTableParser() {}

    private static final Pattern RANGE = Pattern.compile(
        "(\\d{1,5})\\s*[-~～—–－至]\\s*(\\d{1,5})[\\s\u3000:：.．、]*([A-Za-z√×✓✗✔✘对错][A-Za-z√×✓✗✔✘对错\\s\u3000、,，]*)");

    /** Range answers only have meaning inside an explicit answer area, never in prose. */
    public static List<Entry> parseRange(String line) {
        Matcher row = RANGE.matcher(ascii(line.trim()));
        if (!row.matches()) return null;
        int first = Integer.parseInt(row.group(1));
        int last = Integer.parseInt(row.group(2));
        String[] groups = row.group(3).split("[\\s\u3000、,，]+");
        if (groups.length > 1 && groups.length != last - first + 1) return null;
        String keys = row.group(3).replaceAll("[\\s\u3000、,，]", "");
        if (first >= last || last - first + 1 != keys.length()) return null;
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < keys.length(); i++) {
            entries.add(new Entry(String.valueOf(first + i), String.valueOf(keys.charAt(i))));
        }
        return entries;
    }

    // Keep a legible but uncertain OCR key as a candidate only. The bound question inherits its warning.
    static boolean canRead(Model.Line line) {
        return line.reviewReason == null || "ocr_uncertain".equals(line.reviewReason);
    }

    /** Two rows with named axes, e.g. 题号 1 2 3 / 答案 A BC 对. Keep empty spreadsheet cells. */
    public static List<Model.Line> grids(List<Model.Line> lines) {
        List<Model.Line> result = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Model.Line header = lines.get(i);
            Model.Line values = i + 1 < lines.size() ? lines.get(i + 1) : null;
            if (values == null || header.page != values.page || header.answerPage != values.answerPage
                    || !header.text.trim().startsWith("题号")
                    || !canRead(header) || !canRead(values)) {
                result.add(header);
                continue;
            }
            String[] ids = gridCells(header.text);
            String[] keys = gridCells(values.text);
            if (ids.length < 2 || ids.length != keys.length || !"题号".equals(ids[0])
                    || !keys[0].matches("(?:正确|参考|标准)?答案")) {
                result.add(header);
                continue;
            }
            StringBuilder row = new StringBuilder("答案表：");
            for (int col = 1; col < ids.length; col++) {
                if (!ids[col].matches("[0-9]{1,5}") || !keys[col].matches("[a-zA-Z]{1,26}|正确|错误|对|错|[√×✓✗✔✘]")) {
                    row.setLength(0);
                    break;
                }
                row.append(ids[col]).append('.').append(keys[col]).append(' ');
            }
            if (row.length() == 0) result.add(header);
            else {
                Model.Line converted = new Model.Line();
                converted.page = header.page;
                converted.lineNo = header.lineNo;
                converted.lastLineNo = values.lineNo;
                converted.globalIndex = header.globalIndex;
                converted.reviewReason = header.reviewReason != null ? header.reviewReason : values.reviewReason;
                converted.text = row.toString().trim();
                result.add(converted);
                i++;
            }
        }
        return result;
    }

    private static String[] gridCells(String row) {
        String value = ascii(row).trim();
        String[] cells = value.split(value.contains("\t") ? "\t" : value.matches(".*[,，|｜].*") ? "[,，|｜]" : "[ \u3000]+", -1);
        for (int i = 0; i < cells.length; i++) cells[i] = cells[i].trim();
        return cells;
    }

    public static final class Entry {
        public final String number;
        public final String answer;
        Entry(String number, String answer) { this.number = number; this.answer = answer; }
    }

    /** Null means the complete row could not be explained by the table grammar. */
    public static List<Entry> parse(String line) {
        List<Entry> entries = new ArrayList<>();
        int cursor = 0;
        while (cursor < line.length()) {
            while (cursor < line.length() && (Character.isWhitespace(line.charAt(cursor)) || ",，;；|｜".indexOf(line.charAt(cursor)) >= 0)) cursor++;
            if (cursor == line.length()) break;
            Matcher matcher = ENTRY.matcher(line);
            matcher.region(cursor, line.length());
            if (!matcher.lookingAt()) return null;
            if ((line.charAt(cursor) == '(' || line.charAt(cursor) == '（')
                    && !matcher.group().matches("^[（(][\\t \u3000]*[0-9０-９]+[\\t \u3000]*[）)].*")) return null;
            entries.add(new Entry(ascii(matcher.group(1)), ascii(matcher.group(2)).replaceAll("[\\s\u3000、,，/]", "")));
            cursor = matcher.end();
        }
        return entries.isEmpty() ? null : entries;
    }

    /** Normalize structural digits/letters only; never normalize the question's text or offsets. */
    public static String ascii(String token) {
        StringBuilder result = new StringBuilder(token.length());
        for (char value : token.toCharArray()) {
            if ((value >= '０' && value <= '９') || (value >= 'Ａ' && value <= 'Ｚ') || (value >= 'ａ' && value <= 'ｚ')) value -= 0xFEE0;
            result.append(value);
        }
        return result.toString();
    }
}
