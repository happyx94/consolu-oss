// Lane net — SSH library spike probe for connectbot sshlib (trilead fork). Pure JVM, no secrets in source.
// Usage: java -cp sshlib.jar:tink.jar:kyber-jvm.jar:...:. ProbeSshlib <host> <port> <user> <keydir> <label>
import com.trilead.ssh2.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class ProbeSshlib {
  static String host, user, keydir, label; static int port;

  public static void main(String[] a) throws Exception {
    host = a[0]; port = Integer.parseInt(a[1]); user = a[2]; keydir = a[3]; label = a[4];
    System.out.println("# ProbeSshlib " + label + " java=" + System.getProperty("java.version"));
    System.out.println("# available ciphers=" + String.join(",", Connection.getAvailableCiphers()));
    System.out.println("# available macs=" + String.join(",", Connection.getAvailableMACs()));
    System.out.println("# available hostkeys=" + String.join(",", Connection.getAvailableServerHostKeyAlgorithms()));
    String[][] tests = {
      {"kex", "mlkem768x25519-sha256"}, {"kex", "sntrup761x25519-sha512"}, {"kex", "sntrup761x25519-sha512@openssh.com"},
      {"kex", "curve25519-sha256"}, {"kex", "curve25519-sha256@libssh.org"}, {"kex", "ecdh-sha2-nistp256"},
      {"kex", "ecdh-sha2-nistp384"}, {"kex", "diffie-hellman-group16-sha512"}, {"kex", "diffie-hellman-group-exchange-sha256"},
      {"kex", "diffie-hellman-group14-sha256"},
      {"cipher", "chacha20-poly1305@openssh.com"}, {"cipher", "aes256-gcm@openssh.com"}, {"cipher", "aes128-gcm@openssh.com"},
      {"cipher", "aes128-ctr"}, {"cipher", "aes256-ctr"},
      {"mac", "hmac-sha2-256-etm@openssh.com"}, {"mac", "hmac-sha2-512-etm@openssh.com"}, {"mac", "hmac-sha2-256"}, {"mac", "hmac-sha2-512"},
      {"hostkey", "ssh-ed25519"}, {"hostkey", "ecdsa-sha2-nistp256"}, {"hostkey", "rsa-sha2-512"}, {"hostkey", "rsa-sha2-256"},
      {"userkey", "id_ed25519"}, {"userkey", "id_rsa"}, {"userkey", "id_ecdsa"}, {"userkey", "id_ed25519_pass"}, {"userkey", "id_rsa_pem"},
    };
    int ok = 0, fail = 0;
    for (String[] t : tests) {
      long t0 = System.nanoTime(); String res;
      try { res = one(t[0], t[1]); ok++; }
      catch (Throwable e) { res = "FAIL " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replace('\n', ' '); fail++; }
      System.out.printf("RESULT sshlib %s %-8s %-40s %5d ms  %s%n", label, t[0], t[1], (System.nanoTime() - t0) / 1_000_000, res);
    }
    System.out.println("SUMMARY sshlib " + label + " ok=" + ok + " fail=" + fail);
    try { features(); } catch (Throwable e) { System.out.println("FEATURE sshlib " + label + " FAIL " + e); e.printStackTrace(System.out); }
  }

  static char[] pem(String name) throws IOException { return new String(Files.readAllBytes(Paths.get(keydir, name)), "UTF-8").toCharArray(); }

  static String one(String cat, String alg) throws Exception {
    Connection c = new Connection(host, port);
    String key = "id_ed25519", pass = null;
    switch (cat) {
      case "kex": c.setKeyExchangeAlgorithms(new String[]{alg}); break;
      case "cipher": c.setClient2ServerCiphers(new String[]{alg}); c.setServer2ClientCiphers(new String[]{alg}); break;
      case "mac": c.setClient2ServerCiphers(new String[]{"aes128-ctr"}); c.setServer2ClientCiphers(new String[]{"aes128-ctr"});
        c.setClient2ServerMACs(new String[]{alg}); c.setServer2ClientMACs(new String[]{alg}); break;
      case "hostkey": c.setServerHostKeyAlgorithms(new String[]{alg}); break;
      case "userkey": key = alg; if (key.endsWith("_pass")) pass = "spike-pass-123"; break;
    }
    try {
      ConnectionInfo ci = c.connect((h, p, algo, k) -> true, 15000, 15000);
      if (!c.authenticateWithPublicKey(user, pem(key), pass)) throw new IOException("auth failed");
      Session s = c.openSession();
      s.execCommand("echo ok-$((6*7))");
      String out = readAll(s.getStdout());
      s.waitForCondition(ChannelCondition.EXIT_STATUS, 5000);
      Integer ex = s.getExitStatus(); s.close();
      return "OK out=" + out.trim() + " exit=" + ex + " neg=" + ci.keyExchangeAlgorithm + "/" + ci.clientToServerCryptoAlgorithm + "/" + ci.clientToServerMACAlgorithm + "/" + ci.serverHostKeyAlgorithm;
    } finally { c.close(); }
  }

  static String readAll(InputStream in) throws IOException {
    ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
    while ((n = in.read(b)) >= 0) bo.write(b, 0, n);
    return bo.toString("UTF-8");
  }

  static void features() throws Exception {
    Connection c = new Connection(host, port);
    long t0 = System.nanoTime();
    ConnectionInfo ci = c.connect((h, p, algo, k) -> true, 15000, 15000);
    if (!c.authenticateWithPublicKey(user, pem("id_ed25519"), null)) throw new IOException("auth failed");
    System.out.printf("FEATURE sshlib %s connect-ms %d neg=%s/%s/%s%n", label, (System.nanoTime() - t0) / 1_000_000, ci.keyExchangeAlgorithm, ci.clientToServerCryptoAlgorithm, ci.serverHostKeyAlgorithm);
    Session s = c.openSession(); s.execCommand("sh -c 'exit 7'"); readAll(s.getStdout()); s.waitForCondition(ChannelCondition.EXIT_STATUS, 5000);
    System.out.println("FEATURE sshlib " + label + " exec-exit " + s.getExitStatus()); s.close();
    Session sh = c.openSession(); sh.requestPTY("xterm-256color", 80, 24, 640, 480, null); sh.startShell();
    OutputStream o = sh.getStdin(); InputStream in = sh.getStdout();
    o.write("stty size; echo MARK1\n".getBytes()); o.flush(); String g1 = ProbeUtil.readUntil(in, "MARK1", 10000);
    sh.resizePTY(132, 43, 1320, 860); Thread.sleep(300);
    o.write("stty size; echo MARK2\n".getBytes()); o.flush(); String g2 = ProbeUtil.readUntil(in, "MARK2", 10000);
    System.out.println("FEATURE sshlib " + label + " pty-before " + ProbeUtil.lastSize(g1) + " after-resize " + ProbeUtil.lastSize(g2));
    o.write("exit\n".getBytes()); o.flush(); sh.waitForCondition(ChannelCondition.EXIT_STATUS, 5000);
    System.out.println("FEATURE sshlib " + label + " shell-exit status=" + sh.getExitStatus()); sh.close();
    SFTPv3Client sftp = new SFTPv3Client(c);
    SFTPv3FileHandle fh = sftp.createFile("consolu-spike.txt"); byte[] d = "hello-sftp\n".getBytes(); sftp.write(fh, 0, d, 0, d.length); sftp.closeFile(fh);
    fh = sftp.openFileRO("consolu-spike.txt"); byte[] r = new byte[64]; int n = sftp.read(fh, 0, r, 0, 64); sftp.closeFile(fh);
    int ls = sftp.ls(".").size(); sftp.rm("consolu-spike.txt");
    System.out.println("FEATURE sshlib " + label + " sftp pwd=" + sftp.canonicalPath(".") + " roundtrip=" + new String(r, 0, n).trim() + " ls=" + ls);
    sftp.close();
    c.ping();
    System.out.println("FEATURE sshlib " + label + " keepalive(ping) ok");
    LocalStreamForwarder lsf = c.createLocalStreamForwarder("127.0.0.1", port);
    System.out.println("FEATURE sshlib " + label + " direct-tcpip banner=" + ProbeUtil.readLine(lsf.getInputStream(), 5000)); lsf.close();
    Session ex = c.openSession(); ex.execCommand("head -c 10485760 /dev/zero");
    InputStream ein = ex.getStdout(); long t1 = System.nanoTime(); long total = 0; byte[] b = new byte[65536]; int k;
    while ((k = ein.read(b)) >= 0) total += k;
    double sec = (System.nanoTime() - t1) / 1e9;
    System.out.printf("FEATURE sshlib %s throughput bytes=%d sec=%.2f MBps=%.2f%n", label, total, sec, total / 1048576.0 / sec);
    ex.close(); c.close();
  }
}
