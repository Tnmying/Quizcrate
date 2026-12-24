package pdfprobe;

import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/** Reads glyph positions and horizontal stroked paths from a text-layer PDF. */
public final class TextExtractor {
    private TextExtractor() {}

    public static Model.Geometry extract(PDDocument doc) throws IOException {
        Model.Geometry geometry = new Model.Geometry();

        GlyphCollector collector = new GlyphCollector();
        collector.getText(doc);
        int pageNo = 0;
        for (PDPage page : doc.getPages()) {
            pageNo++;
            PDRectangle crop = page.getCropBox();
            Model.PageInfo info = new Model.PageInfo();
            info.number = pageNo;
            info.width = crop.getWidth();
            info.height = crop.getHeight();
            info.rotation = page.getRotation();

            List<Model.Glyph> pageGlyphs = collector.pages.remove(pageNo);
            PageLayout.addPage(geometry, info, pageGlyphs == null ? java.util.Collections.emptyList() : pageGlyphs);

            PageGraphics graphics = new PageGraphics(page, pageNo, info.height, geometry);
            graphics.processPage(page);
        }

        geometry.textChars = geometry.completeText(false).replaceAll("\\s", "").length();
        PageLayout.matchUnderlines(geometry);
        return geometry;
    }


    private static final class GlyphCollector extends PDFTextStripper {
        final java.util.Map<Integer, List<Model.Glyph>> pages = new java.util.HashMap<>();
        List<Model.Glyph> glyphs;

        @Override
        protected void startPage(PDPage page) throws IOException {
            super.startPage(page);
            glyphs = new ArrayList<>();
            pages.put(getCurrentPageNo(), glyphs);
        }

        GlyphCollector() throws IOException {
            super();
            setSortByPosition(true);
            setSuppressDuplicateOverlappingText(false);
        }

        @Override
        protected void processTextPosition(TextPosition text) {
            Model.Glyph g = new Model.Glyph();
            g.text = text.getUnicode();
            g.x = text.getXDirAdj();
            g.baseline = text.getYDirAdj();
            g.width = text.getWidthDirAdj();
            g.height = text.getHeightDir();
            g.fontSize = text.getFontSizeInPt();
            g.font = text.getFont() == null ? "" : text.getFont().getName();
            glyphs.add(g);
        }

        @Override
        protected void writeString(String text) {
            // The diagnostic output is rebuilt from glyph positions; no text stream is needed.
        }
    }

    private static final class PageGraphics extends PDFGraphicsStreamEngine {
        private final int pageNo;
        private final float pageHeight;
        private final List<Model.Underline> underlines;
        private final Model.Geometry geometry;
        private final PDRectangle crop;
        private final List<LineCandidate> pathLines = new ArrayList<>();
        private final List<RectCandidate> pathRects = new ArrayList<>();
        private Point2D.Float current;
        private Point2D.Float subpathStart;

        PageGraphics(PDPage page, int pageNo, float pageHeight, Model.Geometry geometry) {
            super(page);
            this.pageNo = pageNo;
            this.pageHeight = pageHeight;
            this.geometry = geometry;
            this.crop = page.getCropBox();
            this.underlines = geometry.underlines;
        }

        @Override
        public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
            // A rectangle becomes a candidate only when a later paint operator
            // (stroke/fill) actually paints this path. "n" discards it.
            float x0 = (float) Math.min(p0.getX(), p2.getX());
            float x1 = (float) Math.max(p0.getX(), p2.getX());
            float y0 = (float) Math.min(p0.getY(), p2.getY());
            float y1 = (float) Math.max(p0.getY(), p2.getY());
            pathRects.add(new RectCandidate(x0, x1, y0, y1));
            current = new Point2D.Float((float) p0.getX(), (float) p0.getY());
            subpathStart = current;
        }

        @Override
        public void drawImage(PDImage pdImage) {
            org.apache.pdfbox.util.Matrix matrix = getGraphicsState().getCurrentTransformationMatrix();
            Point2D.Float a = matrix.transformPoint(0f, 0f);
            Point2D.Float b = matrix.transformPoint(1f, 1f);
            PageLayout.markImage(geometry, a.x - crop.getLowerLeftX(), a.y - crop.getLowerLeftY(),
                    b.x - crop.getLowerLeftX(), b.y - crop.getLowerLeftY());
        }

        @Override
        public void clip(int windingRule) {
            // W modifies the clipping path but does not paint the current path.
            // Leave it intact so a following painting operator can commit it.
        }

        @Override
        public void moveTo(float x, float y) {
            current = new Point2D.Float(x, y);
            subpathStart = current;
        }

        @Override
        public void lineTo(float x, float y) {
            if (current != null) {
                pathLines.add(new LineCandidate(current.x, current.y, x, y));
            }
            current = new Point2D.Float(x, y);
        }

        @Override
        public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
            current = new Point2D.Float(x3, y3);
        }

        @Override
        public Point2D getCurrentPoint() {
            return current;
        }

        @Override
        public void closePath() {
            if (current != null && subpathStart != null
                    && current.distance(subpathStart) > 0.2f) {
                pathLines.add(new LineCandidate(current.x, current.y,
                        subpathStart.x, subpathStart.y));
                current = subpathStart;
            }
        }

        @Override
        public void endPath() {
            clearPath();
        }

        @Override
        public void strokePath() {
            float width = getGraphicsState().getLineWidth();
            Set<String> committed = new HashSet<>();
            for (LineCandidate line : pathLines) {
                addLine(line, width, "stroke", committed);
            }
            for (RectCandidate rect : pathRects) {
                addRect(rect, width, "stroke-rect", committed);
            }
            clearPath();
        }

        @Override
        public void fillPath(int windingRule) {
            Set<String> committed = new HashSet<>();
            for (RectCandidate rect : pathRects) {
                addRect(rect, 0.0f, "fill-rect", committed);
            }
            clearPath();
        }

        @Override
        public void fillAndStrokePath(int windingRule) {
            float width = getGraphicsState().getLineWidth();
            Set<String> committed = new HashSet<>();
            for (LineCandidate line : pathLines) {
                addLine(line, width, "stroke", committed);
            }
            for (RectCandidate rect : pathRects) {
                addRect(rect, width, "stroke-rect", committed);
            }
            clearPath();
        }

        @Override
        public void shadingFill(COSName shadingName) { }

        private void addLine(LineCandidate line, float width, String source,
                             Set<String> committed) {
            if (width <= 0.0f || width > 2.0f) return;
            if (Math.abs(line.y1 - line.y0) > 0.5f) return;
            if (Math.abs(line.x1 - line.x0) < 2.0f) return;
            float x0 = Math.min(line.x0, line.x1);
            float x1 = Math.max(line.x0, line.x1);
            float y = pageHeight - (line.y0 + line.y1) / 2.0f;
            String key = String.format(java.util.Locale.ROOT, "L|%.2f|%.2f|%.2f", x0, x1, y);
            if (!committed.add(key)) return;
            add(x0, x1, y, width, source);
        }

        private void addRect(RectCandidate rect, float width, String source,
                             Set<String> committed) {
            if (rect.y1 - rect.y0 > 2.0f) return;
            if (rect.x1 - rect.x0 < 2.0f) return;
            float y = pageHeight - (rect.y0 + rect.y1) / 2.0f;
            String key = String.format(java.util.Locale.ROOT, "R|%.2f|%.2f|%.2f",
                    rect.x0, rect.x1, y);
            if (!committed.add(key)) return;
            add(rect.x0, rect.x1, y, width, source);
        }

        private void add(float x0, float x1, float y, float width, String source) {
            Model.Underline u = new Model.Underline();
            u.page = pageNo;
            u.x0 = x0;
            u.x1 = x1;
            u.y = y;
            u.lineWidth = width;
            u.source = source;
            underlines.add(u);
        }

        private void clearPath() {
            pathLines.clear();
            pathRects.clear();
            current = null;
            subpathStart = null;
        }
    }

    private static final class LineCandidate {
        final float x0;
        final float y0;
        final float x1;
        final float y1;

        LineCandidate(float x0, float y0, float x1, float y1) {
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
        }
    }

    private static final class RectCandidate {
        final float x0;
        final float x1;
        final float y0;
        final float y1;

        RectCandidate(float x0, float x1, float y0, float y1) {
            this.x0 = x0;
            this.x1 = x1;
            this.y0 = y0;
            this.y1 = y1;
        }
    }
}
