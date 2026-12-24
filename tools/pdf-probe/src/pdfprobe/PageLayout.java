package pdfprobe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Shared PDF reading order and glyph offsets for the phone and the desktop regression probe. */
public final class PageLayout {
    private PageLayout() {}

    private static final Pattern NUMBER = Pattern.compile("^(?:第|[（(])?[0-9０-９]{1,5}[.．、)）题](?![0-9０-９])");
    private static final Pattern EVIDENCE = Pattern.compile("^(?:[A-DＡ-Ｄ][.．、:：)）]|(?:正确|参考)?答案[:：])|[（(][对错√×][）)]");

    /** Coordinates are in PDF points, relative to the crop box's lower left corner. */
    public static void markImage(Model.Geometry geometry, float ax, float ay, float bx, float by) {
        Model.PageInfo page = geometry.pages.get(geometry.pages.size() - 1);
        float top = page.height - Math.max(ay, by);
        float bottom = page.height - Math.min(ay, by);
        if (Math.abs(bx - ax) < 5 || bottom - top < 5 || bottom < page.height * .05f || top > page.height * .95f) return;
        float x = (ax + bx) / 2;
        Model.Line closest = null;
        float best = Float.MAX_VALUE;
        for (int i = geometry.lines.size() - page.lineCount; i < geometry.lines.size(); i++) {
            Model.Line line = geometry.lines.get(i);
            if (line.footer) continue;
            float dx = Math.max(0, Math.max(line.x0 - x, x - line.x1));
            // Prefer the line above an illustration, including on a two-column page.
            float dy = top >= line.top ? Math.max(0, top - line.baseline) : line.top - top + 25;
            float cost = dy + dx * .5f;
            if (cost < best) { best = cost; closest = line; }
        }
        if (closest != null) closest.reviewReason = "missing_media";
    }

    public static void addPage(Model.Geometry geometry, Model.PageInfo info, List<Model.Glyph> input) {
        List<Model.Glyph> glyphs = dedupe(input, geometry);
        info.glyphCount = glyphs.size();
        geometry.glyphCount += glyphs.size();
        glyphs.sort(Comparator.comparingDouble((Model.Glyph g) -> g.baseline).thenComparingDouble(g -> g.x));
        List<List<Model.Glyph>> rows = new ArrayList<>();
        List<Model.Glyph> current = null;
        for (Model.Glyph g : glyphs) {
            if (current == null || Math.abs(g.baseline - current.get(0).baseline) > 1.5) {
                current = new ArrayList<>();
                rows.add(current);
            }
            current.add(g);
        }
        for (List<Model.Glyph> row : rows) row.sort(Comparator.comparingDouble(g -> g.x));
        for (List<Model.Glyph> row : readingOrder(rows, info.width)) {
            Model.Line line = buildLine(info.number, ++info.lineCount, geometry.lines.size(), info, row);
            geometry.lines.add(line);
            if (line.footer) geometry.footerLines++;
        }
        geometry.pages.add(info);
    }

    /** Full-width headings delimit bands. A gap between A/B options alone is not a column break. */
    private static List<List<Model.Glyph>> readingOrder(List<List<Model.Glyph>> rows, float width) {
        if (width <= 0 || rows.size() < 2) return rows;
        List<List<Model.Glyph>> ordered = new ArrayList<>();
        List<List<Model.Glyph>> left = new ArrayList<>(), right = new ArrayList<>();
        float mid = width / 2f;
        int from = 0;
        for (int i = 0; i <= rows.size(); i++) {
            if (i < rows.size()) {
                List<Model.Glyph> row = rows.get(i);
                int cut = 0;
                while (cut < row.size() && row.get(cut).x < mid) cut++;
                float end = cut == 0 ? 0 : row.get(cut - 1).xEnd();
                float start = cut == row.size() ? width : row.get(cut).x;
                if (end <= mid && start - end >= width * .022f) {
                    if (cut > 0) left.add(row.subList(0, cut));
                    if (cut < row.size()) right.add(row.subList(cut, row.size()));
                    continue;
                }
            }
            if (hasQuestions(left) && hasQuestions(right)) {
                ordered.addAll(left);
                ordered.addAll(right);
            } else {
                ordered.addAll(rows.subList(from, i));
            }
            left.clear();
            right.clear();
            if (i < rows.size()) ordered.add(rows.get(i));
            from = i + 1;
        }
        return ordered;
    }

    private static boolean hasQuestions(List<List<Model.Glyph>> lines) {
        int numbered = 0;
        boolean evidence = false;
        for (List<Model.Glyph> glyphs : lines) {
            StringBuilder text = new StringBuilder();
            for (Model.Glyph g : glyphs) text.append(g.text);
            if (NUMBER.matcher(text).find()) numbered++;
            if (EVIDENCE.matcher(text).find()) evidence = true;
            if (numbered >= 2 || (numbered == 1 && evidence)) return true;
        }
        return false;
    }

    private static List<Model.Glyph> dedupe(List<Model.Glyph> input, Model.Geometry geometry) {
        List<Model.Glyph> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Model.Glyph g : input) {
            if (g.text == null || g.text.trim().isEmpty()) continue;
            String key = g.text + "|" + Math.round(g.x * 20.0) + "|" + Math.round(g.baseline * 20.0);
            if (!seen.add(key)) {
                geometry.duplicateGlyphs++;
                continue;
            }
            out.add(g);
        }
        return out;
    }

    private static Model.Line buildLine(int pageNo, int lineNo, int globalIndex,
                                        Model.PageInfo info, List<Model.Glyph> glyphs) {
        Model.Line line = new Model.Line();
        line.page = pageNo;
        line.lineNo = lineNo;
        line.globalIndex = globalIndex;
        line.glyphs.addAll(glyphs);
        line.x0 = Float.MAX_VALUE;
        line.x1 = -Float.MAX_VALUE;
        line.top = Float.MAX_VALUE;
        line.baseline = -Float.MAX_VALUE;
        line.bottom = -Float.MAX_VALUE;

        StringBuilder text = new StringBuilder();
        Model.Glyph prev = null;
        for (Model.Glyph g : glyphs) {
            if (prev != null) {
                float gap = g.x - (prev.x + prev.width);
                if (gap > 2.0f) text.append(' ');
            }
            g.textStart = text.length();
            text.append(g.text);
            g.textEnd = text.length();
            line.x0 = Math.min(line.x0, g.x);
            line.x1 = Math.max(line.x1, g.x + g.width);
            line.top = Math.min(line.top, g.baseline - g.height);
            line.baseline = Math.max(line.baseline, g.baseline);
            line.bottom = Math.max(line.bottom, g.baseline);
            line.fontSize = Math.max(line.fontSize, g.fontSize);
            prev = g;
        }
        line.text = text.toString();
        line.footer = line.baseline > info.height - 100.0f
                && line.text.matches("^\\d{1,3}\\s*/\\s*\\d{1,3}$");
        return line;
    }

    public static void matchUnderlines(Model.Geometry geometry) {
        java.util.Map<Integer, List<Model.Line>> byPage = new java.util.HashMap<>();
        for (Model.Line line : geometry.lines) byPage.computeIfAbsent(line.page, ignored -> new ArrayList<>()).add(line);
        for (Model.Underline u : geometry.underlines) {
            if (u.matched) continue;
            Model.Line best = null;
            float bestDistance = Float.MAX_VALUE;
            for (Model.Line line : byPage.getOrDefault(u.page, java.util.Collections.emptyList())) {
                if (line.x1 < u.x0 - 1 || line.x0 > u.x1 + 1) continue;
                float d = Math.abs(u.y - line.baseline);
                if (d < bestDistance && u.y >= line.baseline - 1.5f && u.y <= line.baseline + 6.5f) {
                    best = line;
                    bestDistance = d;
                }
            }
            if (best == null) continue;

            float tolerance = Math.max(1.0f, best.fontSize * 0.12f);
            int start = -1;
            int end = -1;
            for (int i = 0; i < best.glyphs.size(); i++) {
                Model.Glyph g = best.glyphs.get(i);
                float center = g.x + g.width / 2.0f;
                if (center >= u.x0 - tolerance && center <= u.x1 + tolerance) {
                    if (start < 0) start = i;
                    end = i;
                }
            }
            if (start < 0) continue;

            while (start <= end && isWhitespaceText(best.glyphs.get(start).text)) start++;
            while (end >= start && isWhitespaceText(best.glyphs.get(end).text)) end--;
            if (start > end) continue;

            StringBuilder raw = new StringBuilder();
            for (int i = start; i <= end; i++) raw.append(best.glyphs.get(i).text);
            String clean = raw.toString().trim();
            if (clean.isEmpty()) continue;

            u.lineGlobal = best.globalIndex;
            u.glyphStart = start;
            u.glyphEnd = end;
            u.rawText = raw.toString();
            u.cleanText = clean;
            u.matched = true;

            Model.Glyph first = best.glyphs.get(start);
            Model.Glyph last = best.glyphs.get(end);
            u.boundaryPartial = overlapRatio(first, u.x0, u.x1) < 0.55f
                    || overlapRatio(last, u.x0, u.x1) < 0.55f;
        }
    }

    private static float overlapRatio(Model.Glyph g, float x0, float x1) {
        float overlap = Math.min(g.x + g.width, x1) - Math.max(g.x, x0);
        if (overlap <= 0 || g.width <= 0) return 0.0f;
        return Math.max(0.0f, Math.min(1.0f, overlap / g.width));
    }

    private static boolean isWhitespaceText(String text) {
        return text == null || text.trim().isEmpty();
    }

}
