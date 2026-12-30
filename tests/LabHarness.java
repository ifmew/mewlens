package cn.fieldlens.mobile;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

/** JVM-only substitute for the camera and physical HID. Uses the Android production protocol. */
public final class LabHarness implements LabProtocol.Device {
    private final File output;
    private final String scenario;
    private final Process browser;
    private final PrintWriter commands;
    private final BufferedReader events;
    private int shots,keys,clicks;

    private LabHarness(File output,String scenario) throws IOException {
        this.output=output;this.scenario=scenario;
        browser=new ProcessBuilder("node","tests/browser.cjs",output.getPath())
            .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        commands=new PrintWriter(browser.getOutputStream(),true);
        events=new BufferedReader(new InputStreamReader(browser.getInputStream(),StandardCharsets.US_ASCII));
    }
    private void act(String cmd) throws IOException {
        commands.println(cmd);
        if(!"ok".equals(events.readLine()))throw new IOException("DRIVER");
    }
    @Override public void status(String message){}
    @Override public void choose(int position) throws IOException {
        keys++;
        if(!scenario.equals("ignored"))act(String.valueOf(position));
    }
    @Override public void confirm() throws IOException {
        clicks++;
        if(!scenario.equals("noclick"))act("CLICK");
    }
    private static byte[] encode(BufferedImage img) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        ImageIO.write(img,"jpg",out);
        return out.toByteArray();
    }
    @Override public LabProtocol.Frame capture(String status,boolean transmit) throws IOException {
        shots++;
        if(scenario.equals("limit"))throw new LabBoard.Unreadable("TOPLEFT",15);
        if(scenario.equals("move") && shots==3)act("MOVE");
        if(scenario.equals("reset") && shots==2)act("START");
        act("raw");
        int w=LabBoard.W,h=LabBoard.H;
        BufferedImage src=ImageIO.read(new File(output,"raw.png"));
        BufferedImage im=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=im.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setColor(new Color(0x544342));g.fillRect(0,0,w,h);
        g.translate(163+shots%3,109+shots%2);g.shear(.048,-.018);g.scale(.796,.815);
        g.drawImage(src,0,0,null);
        g.setColor(Color.BLACK);
        if(scenario.equals("corner"))g.fillRect(0,0,160,160);
        if(scenario.equals("align") && shots==1)g.fillRect(0,0,1920,160);
        if(scenario.equals("align") && shots==2)g.fillRect(0,920,1920,160);
        if(scenario.equals("alignstop") && shots==3)g.fillRect(0,0,160,160);
        if(scenario.equals("faded")){
            g.setColor(new Color(0xcba2b7));
            for(int x:new int[]{76,1844})for(int y:new int[]{76,1004})g.fillRect(x-32,y-32,64,64);
        }
        if(scenario.equals("cover") && shots==2)g.fillRect(610,250,700,190);
        if(scenario.equals("button") && shots==3)g.fillRect(650,800,680,175);
        if(scenario.equals("border") && shots==3)g.fillRect(130,445,1620,50);
        if(scenario.equals("stripe"))g.fillRect(700,60,85,80);
        g.dispose();
        im=ImageIO.read(new ByteArrayInputStream(encode(im)));
        if(shots==1)ImageIO.write(im,"jpg",new File(output,"fixture.jpg"));
        int[] pixels=im.getRGB(0,0,w,h,null,0,w);
        LabBoard board=LabBoard.read(pixels);
        if(pixels[0]!=0xff0c1622 || pixels[90*w+940]!=0xff0c1622)throw new AssertionError("uncropped");
        im.setRGB(0,0,w,h,pixels,0,w);
        return new LabProtocol.Frame(board,transmit?encode(im):null);
    }
    public static void main(String[] args) throws Exception {
        LabHarness sim=new LabHarness(new File(args[0]),args[1]);
        try{
            sim.act("START");
            LabProtocol protocol=new LabProtocol(System.in,System.out,sim);
            boolean direct=args[1].equals("direct") || args[1].startsWith("align") || args[1].equals("limit");
            String status=direct?protocol.runVerifiedLan():protocol.run("004271");
            System.out.print("END "+status+"\n");
        }catch(IOException e){
            if(e instanceof LabBoard.Unreadable){
                String check=((LabBoard.Unreadable)e).check;
                String scenario=args[1];
                if((scenario.equals("corner") && !check.equals("TOPLEFT")) ||
                   (scenario.equals("stripe") && !check.equals("STRIPE")) ||
                   (scenario.equals("cover") && !check.equals("DIGITS")) ||
                   (scenario.equals("button") && !check.equals("BUTTON")) ||
                   (scenario.equals("border") && !check.equals("BORDER")))
                    throw new AssertionError("unexpected diagnostic "+check);
            }
            System.out.print("ERROR "+e.getMessage()+"\n");
        }finally{
            System.out.flush();
            sim.commands.println("EXIT");sim.commands.close();
            if(!sim.browser.waitFor(10,TimeUnit.SECONDS))sim.browser.destroy();
            System.err.println("TEST "+sim.shots+" "+sim.keys+" "+sim.clicks);
        }
    }
}
