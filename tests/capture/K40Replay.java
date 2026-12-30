package cn.fieldlens.mobile;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/**
 * Offline review of the December K40 bench, dark VS Code theme, fixed camera.
 * First numbers and usable page lengths come from manual inspection. These are
 * NOT automatic recognitions. No synthetic text, no connection to a HID device.
 */
public final class K40Replay {
    private static final int PITCH = 16;
    private static final int GUTTER = 46;

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    private static final class Exposure {
        final String source;
        final int w, scale;
        final int[] rgb;
        final List<Double> centers = new ArrayList<>();
        double intercept;

        Exposure(File f) throws IOException {
            source = f.getName();
            BufferedImage image = ImageIO.read(f);
            check(image != null, "Bad photo " + source);
            w = image.getWidth();
            scale = w / 1920;
            check((scale == 1 || scale == 2) && w == scale*1920 && image.getHeight() == scale*1080,
                  "Unexpected resolution");
            rgb = image.getRGB(0, 0, w, image.getHeight(), null, 0, w);
            // Locate separated ink bands in the photographed number column.
            int start = -1, right = -1;
            for (int y = 105*scale; y <= 985*scale; y++) {
                int cx = (int)Math.round(269*scale + .055*(y-117*scale));
                int x = cx + 10*scale;
                while (x >= cx-23*scale && (rgb[y*w+x]>>8 & 255) <= 91) x--;
                if (x >= cx-23*scale) {
                    if (start < 0) start = y;
                    right = Math.max(right, x);
                } else if (start >= 0) {
                    if (y-start >= 6*scale) {
                        check(y-start <= 13*scale, "Merged bands in " + source);
                        double cy = (start+y-1.0)/(2*scale);
                        if (!centers.isEmpty()) {
                            double gap = cy-centers.get(centers.size()-1);
                            check(gap >= 13 && gap <= 18, "Missing number band in " + source);
                        }
                        centers.add(cy);
                        intercept += (double)right/scale - .057*(cy-115);
                    }
                    start = right = -1;
                }
            }
            check(centers.size() >= 50, "Check camera alignment " + source);
            intercept /= centers.size();
        }

        // Fixed rig calibration in 1080p coordinates. Interpolate between real
        // row centers, including at seams. Do not independently resize glyphs.
        int[] rectify(int width, int count) {
            check(count > 0 && count <= centers.size(), "Check row count " + source);
            int stride = width*scale;
            int[] result = new int[stride*count*PITCH*scale];
            for (int j = 0; j < count*PITCH*scale; j++) {
                double row = (j+.5)/(PITCH*scale)-.5;
                int k = Math.max(0, Math.min(centers.size()-2, (int)Math.floor(row)));
                double y = centers.get(k) + (row-k)*(centers.get(k+1)-centers.get(k));
                double edge = intercept + .057*(y-115);
                double slope = .005 - .0000435*(y-115);
                double stretch = 1 - .000067*(y-115);
                for (int i = 0; i < stride; i++) {
                    double dx = ((i+.5)/scale-31)*stretch;
                    result[j*stride+i] = sample((edge+dx)*scale, (y+slope*dx)*scale);
                }
            }
            return result;
        }

        int sample(double x, double y) {
            int p = (int)y*w + (int)x;
            int a = (int)((x-(int)x)*256), b = (int)((y-(int)y)*256);
            int c = 0xff000000;
            for (int shift = 0; shift <= 16; shift += 8) {
                int t = (rgb[p]>>shift & 255)*(256-a) + (rgb[p+1]>>shift & 255)*a;
                int u = (rgb[p+w]>>shift & 255)*(256-a) + (rgb[p+w+1]>>shift & 255)*a;
                c |= ((t*(256-b)+u*b+32768)>>16)<<shift;
            }
            return c;
        }
    }

    // Coarse, independent check of visible text layout. Compare each row in the
    // common area before allowing CaptureBook to drop the duplicate prefix.
    private static double[] profile(CodeRows.Page p, int line, int width, int scale) {
        double[] bins = new double[(width+15)/16];
        int offset = (line-p.first)*width*PITCH*scale*scale;
        for (int j = 2*scale; j < (PITCH-2)*scale; j++) {
            for (int i = GUTTER*scale; i < width*scale; i++) {
                int y = CodeRows.gray(p.pixels[offset+j*width*scale+i]);
                bins[i/(16*scale)] += Math.max(0, y-105)/(double)(scale*scale);
            }
        }
        return bins;
    }

    private static double similarity(double[] a, double[] b) {
        double aa = 0, ab = 0, bb = 0;
        for (int i = 0; i < a.length; i++) {
            aa += a[i]*a[i];
            ab += a[i]*b[i];
            bb += b[i]*b[i];
        }
        if (Math.max(aa,bb) < 40000) return Double.NaN;
        return ab/Math.sqrt(Math.max(1, aa*bb));
    }

    private static void compare(CodeRows.Page a, CodeRows.Page b, int width, int scale) {
        check(b.first > a.first && b.last() > a.last() && a.last()-b.first >= 3,
              "Out of order or too little overlap");
        int matched = 0;
        double min = 1;
        for (int i = b.first; i <= a.last(); i++) {
            double score = similarity(profile(a,i,width,scale), profile(b,i,width,scale));
            if (Double.isNaN(score)) continue;
            check(score >= .85, "Review body at row " + i + ", score " + score);
            min = Math.min(min,score);
            matched++;
        }
        check(matched >= 2, "Insufficient visible text at seam");
        System.out.printf(Locale.ROOT, "Overlap %d-%d, informative %d, minimum %.4f%n",
                          b.first, a.last(), matched, min);
    }

    // Replay the unmodified Android identity check. Input is two saved JPEGs,
    // not the phone's transient live texture.
    private static void checkTab(String[] args) throws IOException {
        check(args.length == 7, "--tab left top right bottom first.jpg second.jpg");
        int x = Integer.parseInt(args[1]), y = Integer.parseInt(args[2]);
        int w = Integer.parseInt(args[3])-x, h = Integer.parseInt(args[4])-y;
        int[][] labels = new int[2][];
        for (int i = 0; i < 2; i++) {
            BufferedImage image = ImageIO.read(new File(args[5+i]));
            check(image != null && image.getWidth() == 1920 && image.getHeight() == 1080,
                  "Only full 1080p frames");
            labels[i] = image.getRGB(x,y,w,h,null,0,w);
        }
        int peak = 0, above = 0;
        double a = 0, b = 0, aa = 0, ab = 0, bb = 0, n = w*h;
        for (int i = 0; i < n; i++) {
            int u = CodeRows.gray(labels[0][i]), v = CodeRows.gray(labels[1][i]);
            a += u; b += v; aa += u*u; ab += u*v; bb += v*v;
            peak = Math.max(peak, Math.abs(u-v));
            if (Math.abs(u-v) > 84) above++;
        }
        double corr = (ab-a*b/n)/Math.sqrt((aa-a*a/n)*(bb-b*b/n));
        System.out.printf(Locale.ROOT, "%s %s sameTab=%b corr=%.4f peak=%d above84=%d%n",
                          new File(args[5]).getName(),new File(args[6]).getName(),
                          CaptureRun.sameTab(labels[0],labels[1]),corr,peak,above);
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 0 && "--tab".equals(args[0])) {
            checkTab(args);
            return;
        }
        check(args.length >= 9 && args.length%3 == 0,
              "OutputDirectory WidthIn1080p LastLine (FirstLine LastUsableLine Photo)+");
        File output = new File(args[0]);
        int width = Integer.parseInt(args[1]), end = Integer.parseInt(args[2]);
        check(width >= 160 && width <= 1512 && end > 0 && end <= CaptureBook.TILE_LINES,
              "This bench reviews a single tile");
        List<CodeRows.Page> pages = new ArrayList<>();
        List<String> index = new ArrayList<>();
        int scale = 0, covered = 0;
        for (int j = 3; j < args.length; j += 3) {
            int first = Integer.parseInt(args[j]), last = Integer.parseInt(args[j+1]);
            Exposure shot = new Exposure(new File(args[j+2]));
            if (j == 3) scale = shot.scale;
            check(shot.scale == scale && (j != 3 || first == 1), "Wrong size or start");
            int count = last-first+1;
            CodeRows.Page page = new CodeRows.Page(shot.rectify(width,count),0,first,count,0,0,0);
            if (!pages.isEmpty()) compare(pages.get(pages.size()-1),page,width,scale);
            pages.add(page);
            for (int i = covered+1; i <= last; i++) {
                index.add(i + "," + shot.source + "," + (i-first+1) + "," +
                          shot.centers.get(i-first)*scale + "," + (i-1)*PITCH*scale);
            }
            System.out.println(shot.source + " bands=" + shot.centers.size() +
                               " write=" + (covered+1) + "-" + last);
            covered = last;
        }
        check(covered == end && index.size() == end, "Incomplete");
        check(output.mkdirs(), "Use a new output directory");
        CaptureBook book = new CaptureBook(output,width*scale,PITCH*scale);
        try {
            for (int i = 0; i < pages.size(); i++) book.append(pages.get(i),i+1);
            book.seal();
        } finally {
            book.abort();
        }
        check(book.sealed == end && book.tiles.size() == 1, "Incomplete tile");
        CaptureBook.Tile tile = book.tiles.get(0);
        BufferedImage image = ImageIO.read(tile.file);
        check(image.getWidth() == book.width && image.getHeight() == book.line*end, "Wrong size");
        for (CaptureBook.Span s : book.spans) {
            int[] original = pages.get(s.frame-1).pixels;
            for (int y = 0; y < (s.last-s.first+1)*book.line; y++) {
                int target = (s.first-1)*book.line+y;
                int offset = (s.sourceTop+y)*book.width;
                for (int x = 0; x < book.width; x++)
                    if (image.getRGB(x,target) != original[offset+x]) throw new IOException("PNG mismatch");
            }
        }
        try (PrintWriter out = new PrintWriter(new File(output,"rows.csv"), "UTF-8")) {
            out.println("manual_line,photo,band,source_gutter_y,output_top");
            for (String s : index) out.println(s);
            if (out.checkError()) throw new IOException("Index write failed");
        }
        System.out.println(image.getWidth() + "x" + image.getHeight() + " sha256=" + tile.sha256);
    }
}
