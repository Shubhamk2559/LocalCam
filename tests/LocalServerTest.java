package in.localcam.share;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class LocalServerTest {
    static int checks;
    static void check(boolean result,String label) {
        if(!result)throw new AssertionError(label);
        checks++;
        System.out.println("PASS "+label);
    }
    static Socket request(URI url,String path)throws Exception{
        Socket s=new Socket(url.getHost(),url.getPort());
        s.setSoTimeout(2000);
        s.getOutputStream().write(("GET "+path+" HTTP/1.1\r\nHost: "+url.getHost()+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().flush();return s;
    }
    static String response(Socket s)throws Exception {
        try(s){return new String(s.getInputStream().readAllBytes(),StandardCharsets.UTF_8);}
    }
    static String headers(Socket s)throws Exception{
        StringBuilder b=new StringBuilder();int c;
        while((c=s.getInputStream().read())!=-1){
            b.append((char)c);
            if(b.toString().endsWith("\r\n\r\n"))return b.toString();
        }
        return b.toString();
    }
    public static void main(String[] args)throws Exception {
        InetAddress localhost=InetAddress.getByName("127.0.0.1");
        check(LocalServer.isPrivate(InetAddress.getByName("192.168.5.2")),"private Wi-Fi address");
        check(LocalServer.isPrivate(InetAddress.getByName("10.0.0.2")),"10/8 address");
        check(!LocalServer.isPrivate(InetAddress.getByName("8.8.8.8")),"reject public IP");
        check(!LocalServer.isPrivate(InetAddress.getByName("172.32.0.1")),"reject non-private 172 range");
        check(LocalServer.sameSubnet(InetAddress.getByName("192.168.5.2"),InetAddress.getByName("192.168.5.99"),24),"same subnet");
        check(!LocalServer.sameSubnet(InetAddress.getByName("192.168.5.2"),InetAddress.getByName("192.168.6.2"),24),"different subnet");
        try(LocalServer s=new LocalServer(localhost,32,5000)){
            URI u=URI.create(s.url());
            check(u.getPath().matches("/[a-f0-9]{32}/"),"random session token");
            check(response(request(u,"/")).contains("404 Not Found"),"no unauthenticated root");
            check(response(request(u,"/incorrect/stream")).contains("404 Not Found"),"reject wrong stream token");
            String page=response(request(u,u.getPath()));
            check(page.contains("200 OK")&&page.contains("Watch live preview"),"authorized viewer page");
            check(page.contains("Cache-Control: no-store"),"viewer cache disabled");
            check(response(request(u,u.getPath()+"status")).contains("active"),"authorized heartbeat");
            check(response(request(u,"/incorrect/status")).contains("404 Not Found"),"unauthorized heartbeat rejected");
            try(Socket stream=request(u,u.getPath()+"stream")){
                check(headers(stream).contains("multipart/x-mixed-replace"),"authorized MJPEG stream");
                check(s.viewerConnected(),"viewer connection visible");
                check(response(request(u,u.getPath()+"stream")).contains("409 Conflict"),"second viewer rejected");
                byte[] jpeg={(byte)255,(byte)216,11,22,(byte)255,(byte)217};
                s.updateFrame(jpeg);
                String part=headers(stream);
                check(part.contains("Content-Length: 6"),"frame length");
                check(Arrays.equals(stream.getInputStream().readNBytes(6),jpeg),"frame bytes delivered unchanged");
                s.close();
                check(!s.isActive(),"stop invalidates live session");
                stream.getInputStream().readNBytes(2);
                check(stream.getInputStream().read()==-1,"stop closes viewer connection");
                try(Socket unused=new Socket(u.getHost(),u.getPort())){throw new AssertionError("Port still open");}
                catch(ConnectException e){check(true,"stop closes listener");}
            }
        }
        try(LocalServer s=new LocalServer(localhost,32,220)){
            URI u=URI.create(s.url());
            Thread.sleep(400);
            check(!s.isActive(),"session expires automatically");
            try(Socket unused=new Socket(u.getHost(),u.getPort())){throw new AssertionError("Expired port still open");}
            catch(ConnectException e){check(true,"expiry closes listener");}
        }
        try(LocalServer a=new LocalServer(localhost,32,1000);LocalServer b=new LocalServer(localhost,32,1000)){
            check(!URI.create(a.url()).getPath().equals(URI.create(b.url()).getPath()),"new session has a fresh token");
        }
        System.out.println(checks+" checks passed");
    }
}
