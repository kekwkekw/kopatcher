import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.cert.Certificate;
import java.util.*;
import javax.net.ssl.HttpsURLConnection;
import kr.kopatcher.app.model.*;

// Run in its own JVM via mod_origins.py. Only the HTTP transport is simulated.
class ModOriginChecks {
    static byte[] bytes;
    static String scenario, primary, mirror;
    static final List<String> calls = new ArrayList<>();
    static void check(boolean ok) { if (!ok) throw new AssertionError(scenario + " " + calls); }

    static class Connection extends HttpsURLConnection {
        int start;
        Connection(URL url) { super(url); }
        public int getResponseCode() {
            calls.add(url.toString());
            String range = getRequestProperty("Range");
            if (scenario.equals("interrupt") && calls.size()==2) check(range != null);
            if (range != null) {
                check(range.equals("bytes=4096-"));
                start = 4096;
            }
            if (scenario.equals("denied")) return 403;
            if (scenario.equals("missing") || scenario.equals("fallback") && url.toString().equals(primary)) return 404;
            return start == 0 ? 200 : 206;
        }
        public String getHeaderField(String name) {
            return "Content-Range".equals(name) ? "bytes "+start+"-"+(bytes.length-1)+"/"+bytes.length : null;
        }
        public long getContentLengthLong() { return bytes.length - start; }
        public InputStream getInputStream() {
            if (scenario.equals("interrupt") && calls.size()==1) return new ByteArrayInputStream(bytes,0,4096);
            if (scenario.equals("corrupt")) {
                byte[] bad = bytes.clone();
                bad[0] ^= 1;
                return new ByteArrayInputStream(bad);
            }
            return new ByteArrayInputStream(bytes,start,bytes.length-start);
        }
        public void connect() {}
        public void disconnect() {}
        public boolean usingProxy() { return false; }
        public String getCipherSuite() { return null; }
        public Certificate[] getLocalCertificates() { return null; }
        public Certificate[] getServerCertificates() { return null; }
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(p -> !p.equals("https") ? null : new URLStreamHandler() {
            protected URLConnection openConnection(URL url) { return new Connection(url); }
        });
        bytes = Files.readAllBytes(Path.of(args[0]));
        Map<String,String> files = new HashMap<>();
        for (int i=8; i<args.length; i+=2) files.put(args[i],args[i+1]);
        var origin = new ModOrigin(args[3], args[4]);
        for (String test : List.of("direct","historical","future","interrupt","fallback","missing","denied","corrupt")) {
            scenario = test;
            calls.clear();
            String v = test.equals("historical") ? "0.0.1" : test.equals("future") ? "99.0.0" : args[5];
            String tag = args[2]+"-v"+v;
            String path = "/releases/download/"+tag+"/"+tag+".zip";
            primary = "https://github.com/"+args[3]+path;
            mirror = "https://github.com/kekwkekw/kopatcher"+path;
            var r = new Release(1,v,bytes.length,args[6],files,Long.MAX_VALUE,Set.of(1L),"",1,true,"",
                test.equals("future") ? "beta" : "stable");
            var e = new GameEntry(args[1],"","","","","","","","",true,"",args[7],files.get(args[7]),
                r.getSha(),"",Map.of(),args[2],files.keySet(),"",r,null,1,origin);
            var tmp = Files.createTempFile("kp-origin", ".part");
            try {
                ReleaseChannel.INSTANCE.downloadMod$app_release(e,tmp.toFile());
                check(!Set.of("missing","denied","corrupt").contains(test));
            } catch (Exception ex) {
                check(switch (test) {
                    case "missing" -> "HTTP 404".equals(ex.getMessage());
                    case "denied" -> "HTTP 403".equals(ex.getMessage());
                    case "corrupt" -> ex instanceof IllegalArgumentException;
                    default -> throw ex;
                });
            } finally { Files.deleteIfExists(tmp); }
            check(calls.equals(switch (test) {
                case "historical" -> List.of(mirror);
                case "fallback","missing" -> List.of(primary,mirror);
                case "interrupt" -> List.of(primary,primary);
                default -> List.of(primary);
            }));
            System.out.println(e.getId()+" "+test+" OK");
        }
    }
}
