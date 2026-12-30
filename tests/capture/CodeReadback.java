package cn.fieldlens.mobile;

import java.io.*;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import javax.imageio.ImageIO;
import static cn.fieldlens.mobile.DensityReplay.*;

/** Blind length and whitespace on a known fixed-pitch grid. Test-only, no OCR library in APK. */
public final class CodeReadback {
    static String[] generate(){
        String[] source=new String[1000];
        source[0]="final class GridSample {";
        for(int i=1;i<source.length-1;i++){
            String id="item_"+i;
            switch(i%11){
                case 0:source[i]="";break;
                case 1:source[i]="    static boolean "+id+"(int qty) { return qty != 0 && qty == "+i+"; }";break;
                case 2:source[i]="    static double "+id+" = 0.07 * "+i+";   // amount in cents";break;
                case 3:source[i]="    static String "+id+" = \"0123456789/Il1|O0_B8:.,;!?\";";break;
                case 4:source[i]="    // Same text    repeated, with spaces and a final period.";break;
                case 5:source[i]="    static int[] "+id+" = {"+i+", "+(i+1)+", -"+i+"};";break;
                case 6:source[i]="    static char "+id+" = '_'; // !\"#$%&'()*+,-./:;<=>?@[\\]^_{|}~";break;
                case 7:source[i]="    static long "+id+"(long x) { return (x << 1) ^ (x >>> 3); }";break;
                case 8:source[i]="    // " + String.format(Locale.ROOT,"%102s","right-margin-"+i) + "  != 0.7;";break;
                case 9:source[i]="    static int "+id+"(int n) { return n > 0 ? n % 7 : ~n; }";break;
                default:source[i]="    static final String "+id+" = \"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ\";";
            }
        }
        source[999]="}";
        return source;
    }
    static final class Reader {
        final int pitch,height,bg;
        final Fixture.Probe classifier;
        Reader(Fixture f){
            pitch=f.dx;height=f.h;bg=f.bg;
            StringBuilder alphabet=new StringBuilder();
            for(int i=33;i<=126;i++)alphabet.append((char)i);
            classifier=f.new Probe(f.font,alphabet.toString(),pitch);
        }
        boolean blank(int[] row,int x){
            // Reserve one pixel for a neighbour's overhang and one for lens spread.
            // Once occupied, the classifier still uses the full cell including its edges.
            for(int y=0;y<height;y++)for(int i=2;i<pitch-2;i++)
                if(Math.abs(CodeRows.gray(row[y*W+x+i])-bg)>22)return false;
            return true;
        }
        String decode(int[] row){
            StringBuilder s=new StringBuilder();
            for(int x=100;x+pitch<=W-4;x+=pitch)
                s.append(blank(row,x)?' ':classifier.predict(row,x));
            while(s.length()>0 && s.charAt(s.length()-1)==' ')s.setLength(s.length()-1);
            return s.toString();
        }
    }
    static void trial(File root,String[] source,String face,boolean dark,int rows,String layout,PrintWriter csv)throws Exception{
        Fixture f=new Fixture(900,rows,face,dark,source.length,layout,source);
        CaptureRun job=new CaptureRun(new CodeRows(W,rows,f.h,G,0,f.n),
            new CaptureBook(new File(root,"readback-work"),W,f.h),(rows+7)/8,2,20);
        check(job.reference(TAB),"tab");
        int first=1;
        for(int seq=1;!job.terminal;seq++){
            int[] frame=job.buffer();
            f.expose(frame,first,1,seq+(source.length==1000?0:3401));
            int ticks=job.sample(frame,TAB,seq);
            first=Math.max(1,Math.min(f.n-rows+1,first-3*ticks));
            if(seq>140)job.stop("partial","unreadable");
        }
        long start=System.nanoTime();
        Reader decoder=new Reader(f);
        ArrayList<String> text=new ArrayList<>();
        int[] line=new int[W*f.h];
        for(CaptureBook.Tile tile:job.book.tiles){
            BufferedImage image=ImageIO.read(tile.file);
            check(tile.first==text.size()+1,"tile order");
            for(int y=0;y<image.getHeight();y+=f.h){
                image.getRGB(0,y,W,f.h,line,0,W);
                text.add(decoder.decode(line));
            }
        }
        long elapsed=(System.nanoTime()-start)/1000000;
        String id=rows+"-"+layout+"-"+face.replace(" ","")+"-"+(dark?"dark":"light");
        if(source.length!=1000)id="stress-"+id;
        Files.write(new File(root,"decoded-"+id+".txt").toPath(),text,StandardCharsets.US_ASCII);
        int exact=0;
        for(int i=0;i<text.size();i++)if(text.get(i).equals(source[i]))exact++;
        csv.printf(Locale.ROOT,"%s,%d,%d,%d,%d,%d,%d,%d,%d%n",id,rows,f.size,text.size(),job.repairs,exact,f.checked,f.weak,elapsed);
        csv.flush();
    }
    public static void main(String[] args)throws Exception{
        File root=new File(args[0]);
        ImageIO.setUseCache(false);
        String[] reference=generate();
        Random rng=new Random(1203);
        String[] unseen=new String[160];
        for(int i=0;i<unseen.length;i++){
            StringBuilder s=new StringBuilder();
            int width=10+rng.nextInt(132);
            for(int j=0;j<width;j++)s.append(rng.nextInt(5)==0?' ':(char)(33+rng.nextInt(94)));
            unseen[i]=s.append(" ._,;!").toString();
        }
        Files.write(new File(root,"stress.txt").toPath(),Arrays.asList(unseen),StandardCharsets.US_ASCII);
        Files.write(new File(root,"GridSample.java").toPath(),Arrays.asList(reference),StandardCharsets.US_ASCII);
        try(PrintWriter csv=new PrintWriter(new File(root,"readback.csv"),"UTF-8")){
            csv.println("id,rows,font_px,covered,repairs,exact,probes,uncertain,decode_ms");
            for(String face:new String[]{"Consolas","Courier New"})for(boolean dark:new boolean[]{true,false}){
                trial(root,reference,face,dark,48,"large",csv);
                trial(root,reference,face,dark,48,"std",csv);
                trial(root,reference,face,dark,36,"std",csv);
                trial(root,reference,face,dark,30,"std",csv);
                trial(root,unseen,face,dark,48,"large",csv);
            }
        }
    }
}
