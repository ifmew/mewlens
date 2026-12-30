package cn.fieldlens.mobile;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/** A single foreground experiment. The only decision is a position on the current question. */
final class LabProtocol {
    static final class Frame {
        final LabBoard board;
        final byte[] jpeg;
        Frame(LabBoard board,byte[] jpeg){this.board=board;this.jpeg=jpeg;}
    }
    interface Device {
        default void authenticated(){}
        Frame capture(String status,boolean transmit) throws IOException;
        void choose(int position) throws IOException;
        void confirm() throws IOException;
        void status(String message);
    }
    private final InputStream input;
    private final OutputStream output;
    private final Device phone;
    private final SecureRandom rng=new SecureRandom();
    private int serial;
    LabProtocol(InputStream input,OutputStream output,Device phone){
        this.input=input;this.output=output;this.phone=phone;
    }
    private static void check(boolean pass,String reason) throws IOException {
        if(!pass)throw new IOException(reason);
    }
    private String read() throws IOException {
        StringBuilder message=new StringBuilder();
        for(int i=0;i<48;i++){
            int b=input.read();
            if(b==-1)throw new EOFException("LINK");
            if(b=='\n')return message.toString();
            check(b>=32 && b<=126,"PROTOCOL");
            message.append((char)b);
        }
        throw new IOException("PROTOCOL");
    }
    private void send(String message) throws IOException {
        output.write((message+"\n").getBytes(StandardCharsets.US_ASCII));output.flush();
    }
    private void photo(Frame f,String label) throws IOException {
        send("PHOTO "+ ++serial+" "+f.board.round+" "+label+" "+f.jpeg.length);
        output.write(f.jpeg);output.flush();
    }
    private void live() throws IOException {
        // Do not deliver a pending tap if the client disappeared while taking a photo.
        String token=Integer.toHexString(rng.nextInt());
        long t=System.nanoTime();
        send("CHECK "+token);
        check(read().equals("ACK "+token) && System.nanoTime()-t<1000000000L,"LINK");
    }
    String run(String pin) throws IOException {
        check(read().equals("LENS2 "+pin),"PIN");
        return experiment(false);
    }
    // Only used after LabLan verifies this desktop's TLS client certificate.
    String runVerifiedLan() throws IOException {
        String hello=read();
        check(hello.equals("LENS3") || hello.equals("LENS3 ALIGN"),"PROTOCOL");
        return experiment(hello.equals("LENS3 ALIGN"));
    }
    private String experiment(boolean align) throws IOException {
        phone.authenticated();
        send("READY");
        phone.status("已连接，等待台式机请求照片");
        String request=read();
        if(request.equals("QUIT"))return "STOP";
        check(request.equals("LOOK"),"PROTOCOL");
        // Only before a first question. No retries of an input, a post-input shot or a new round.
        Frame current;
        for(int attempt=1;;attempt++){
            try{
                current=phone.capture("正在核对四角和测试页",true);
                break;
            }catch(LabBoard.Unreadable e){
                if(!align || attempt>=30)throw e;
                phone.status(e.instructions()+"\n等待重新取景  "+attempt+" / 30");
                send("ALIGN "+e.check+" "+e.missing);
                request=read();
                if(request.equals("QUIT"))return "STOP";
                check(request.equals("LOOK"),"PROTOCOL");
            }
        }
        check(current.board.round==1 && current.board.stage==LabBoard.OPEN,"RESTART");
        int repeats=0;
        while(true){
            photo(current,"OPEN");
            phone.status("第 "+current.board.round+" / 3 轮，等待台式机选择");
            request=read();
            if(request.equals("QUIT"))return "STOP";
            if(request.equals("LOOK")){
                check(++repeats<=3,"LIMIT");
                Frame again=phone.capture("重新取景",true);
                check(again.board.stage==LabBoard.OPEN && current.board.sameQuestion(again.board),"STALE");
                current=again;
                continue;
            }
            check(request.matches("PICK "+serial+" [123]"),"STALE");
            int pick=request.charAt(request.length()-1)-'0';
            LabBoard before=phone.capture("提交前复拍，核对题目",false).board;
            check(before.stage==LabBoard.OPEN && current.board.sameQuestion(before),"STALE");
            live();
            phone.choose(pick);
            Frame selected=phone.capture("检查方向键选中的位置",true);
            check(selected.board.stage==pick && current.board.sameQuestion(selected.board),"SELECT");
            live();
            phone.confirm();
            photo(selected,"SELECTED");
            Frame next=phone.capture("已点左键，核对结果",true);
            LabBoard b=next.board;
            check(b.run==current.board.run,"STALE");
            if(b.stage==LabBoard.WRONG || b.stage==LabBoard.PASS){
                check(current.board.sameQuestion(b),"STALE");
                String label=b.stage==LabBoard.PASS?"PASS":"WRONG";
                photo(next,label);
                return label;
            }
            check(b.round==current.board.round+1 && b.stage==LabBoard.OPEN,"SUBMIT");
            current=next;
        }
    }
}
