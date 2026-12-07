// Lane net — SSH library spike probe for mwiede JSch. Pure JVM, no secrets in source.
// Usage: java -cp jsch.jar[:bcprov.jar]:. ProbeJsch <host> <port> <user> <keydir> <label>
// keydir holds throwaway keys generated on the box for this run only (deleted afterwards).
import com.jcraft.jsch.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class ProbeJsch {
  static String host, user, keydir, label; static int port;

  public static void main(String[] a) throws Exception {
    host = a[0]; port = Integer.parseInt(a[1]); user = a[2]; keydir = a[3]; label = a[4];
    System.out.println("# ProbeJsch " + label + " jsch=" + JSch.VERSION + " java=" + System.getProperty("java.version")
        + " MR=" + System.getProperty("jdk.util.jar.enableMultiRelease", "default"));
    System.out.println("# impl xdh=" + JSch.getConfig("xdh") + " ssh-ed25519=" + JSch.getConfig("ssh-ed25519")
        + " mlkem768=" + JSch.getConfig("mlkem768") + " chacha=" + JSch.getConfig("chacha20-poly1305@openssh.com"));
    boolean bc;
    try { Class.forName("org.bouncycastle.crypto.engines.ChaChaEngine"); bc = true; } catch (Throwable t) { bc = false; }
    System.out.println("# bouncycastle-on-classpath=" + bc);
    String[][] tests = {
      {"kex", "mlkem768x25519-sha256"}, {"kex", "sntrup761x25519-sha512"}, {"kex", "sntrup761x25519-sha512@openssh.com"},
      {"kex", "curve25519-sha256"}, {"kex", "curve25519-sha256@libssh.org"}, {"kex", "ecdh-sha2-nistp256"},
      {"kex", "ecdh-sha2-nistp384"}, {"kex", "diffie-hellman-group16-sha512"}, {"kex", "diffie-hellman-group-exchange-sha256"},
      {"kex", "diffie-hellman-group14-sha256"},
      {"cipher", "chacha20-poly1305@openssh.com"}, {"cipher", "aes256-gcm@openssh.com"}, {"cipher", "aes128-gcm@openssh.com"},
      {"cipher", "aes128-ctr"}, {"cipher", "aes256-ctr"},
      {"mac", "hmac-sha2-256-etm@openssh.com"}, {"mac", "hmac-sha2-512-etm@openssh.com"}, {"mac", "hmac-sha2-256"}, {"mac", "hmac-sha2-512"},
      {"hostkey", "ssh-ed25519"}, {"hostkey", "ecdsa-sha2-nistp256"}, {"hostkey", "rsa-sha2-512"}, {"hostkey", "rsa-sha2-256"},
      {"userkey", "id_ed25519:ssh-ed25519"}, {"userkey", "id_rsa:rsa-sha2-512"}, {"userkey", "id_rsa:rsa-sha2-256"},
      {"userkey", "id_ecdsa:ecdsa-sha2-nistp256"}, {"userkey", "id_ed25519_pass:ssh-ed25519"}, {"userkey", "id_rsa_pem:rsa-sha2-512"},
    };
    int ok = 0, fail = 0;
    for (String[] t : tests) {
      long t0 = System.nanoTime();
      String res;
      try { res = one(t[0], t[1]); ok++; }
      catch (Throwable e) { res = "FAIL " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).replace('\n', ' '); fail++; }
      long ms = (System.nanoTime() - t0) / 1_000_000;
      System.out.printf("RESULT jsch %s %-8s %-40s %5d ms  %s%n", label, t[0], t[1], ms, res);
    }
    System.out.println("SUMMARY jsch " + label + " ok=" + ok + " fail=" + fail);
    try { features(); } catch (Throwable e) { System.out.println("FEATURE jsch " + label + " FAIL " + e); e.printStackTrace(System.out); }
  }

  static byte[] read(String name) throws IOException { return Files.readAllBytes(Paths.get(keydir, name)); }

  static Session session(String key, String passphrase) throws Exception {
    JSch j = new JSch();
    j.addIdentity(key, read(key), null, passphrase == null ? null : passphrase.getBytes("UTF-8"));
    Session s = j.getSession(user, host, port);
    s.setConfig("StrictHostKeyChecking", "no");
    s.setConfig("PreferredAuthentications", "publickey");
    s.setConfig("kex", "mlkem768x25519-sha256,sntrup761x25519-sha512,curve25519-sha256,ecdh-sha2-nistp256");
    s.setConfig("cipher.s2c", "chacha20-poly1305@openssh.com,aes256-gcm@openssh.com,aes128-gcm@openssh.com,aes128-ctr");
    s.setConfig("cipher.c2s", "chacha20-poly1305@openssh.com,aes256-gcm@openssh.com,aes128-gcm@openssh.com,aes128-ctr");
    return s;
  }

  static String one(String cat, String alg) throws Exception {
    String key = "id_ed25519", pass = null;
    if (cat.equals("userkey")) { key = alg.split(":")[0]; alg = alg.split(":")[1]; if (key.endsWith("_pass")) pass = "spike-pass-123"; }
    Session s = session(key, pass);
    switch (cat) {
      case "kex": s.setConfig("kex", alg); s.setConfig("CheckKexes", alg); break;
      case "cipher": s.setConfig("cipher.s2c", alg); s.setConfig("cipher.c2s", alg); s.setConfig("CheckCiphers", alg); break;
      case "mac": s.setConfig("cipher.s2c", "aes128-ctr"); s.setConfig("cipher.c2s", "aes128-ctr");
        s.setConfig("mac.s2c", alg); s.setConfig("mac.c2s", alg); s.setConfig("CheckMacs", alg); break;
      case "hostkey": s.setConfig("server_host_key", alg); s.setConfig("CheckSignatures", alg); break;
      case "userkey": s.setConfig("PubkeyAcceptedAlgorithms", alg); break;
    }
    try {
      s.connect(15000);
      String hk = s.getHostKey().getType() + " " + s.getHostKey().getFingerPrint(new JSch());
      String out = exec(s, "echo ok-$((6*7))");
      return "OK out=" + out.trim() + " hostkey=" + hk;
    } finally { s.disconnect(); }
  }

  static String exec(Session s, String cmd) throws Exception {
    ChannelExec ch = (ChannelExec) s.openChannel("exec");
    ch.setCommand(cmd);
    InputStream in = ch.getInputStream();
    ch.connect(10000);
    ByteArrayOutputStream bo = new ByteArrayOutputStream();
    byte[] b = new byte[8192]; int n;
    while ((n = in.read(b)) >= 0) bo.write(b, 0, n);
    while (!ch.isClosed()) Thread.sleep(5);
    String r = bo.toString("UTF-8") + " exit=" + ch.getExitStatus();
    ch.disconnect();
    return r;
  }

  // Feature checks with the default (preferred) algorithm lists: PTY shell + resize, exec exit code, SFTP, keepalive,
  // local port forward, direct-tcpip stream, throughput.
  static void features() throws Exception {
    Session s = session("id_ed25519", null);
    long t0 = System.nanoTime();
    s.connect(15000);
    System.out.printf("FEATURE jsch %s connect-ms %d kex-negotiated hostkey=%s%n", label, (System.nanoTime() - t0) / 1_000_000, s.getHostKey().getType());
    // exec exit code
    System.out.println("FEATURE jsch " + label + " exec-exit " + exec(s, "sh -c 'exit 7'").trim());
    // PTY shell + resize
    ChannelShell sh = (ChannelShell) s.openChannel("shell");
    sh.setPtyType("xterm-256color", 80, 24, 640, 480);
    InputStream in = sh.getInputStream(); OutputStream out = sh.getOutputStream();
    sh.connect(10000);
    out.write("stty size; echo MARK1\n".getBytes()); out.flush();
    String got = ProbeUtil.readUntil(in, "MARK1\r\n", 10000);
    sh.setPtySize(132, 43, 1320, 860);
    Thread.sleep(300);
    out.write("stty size; echo MARK2\n".getBytes()); out.flush();
    String got2 = ProbeUtil.readUntil(in, "MARK2\r\n", 10000);
    System.out.println("FEATURE jsch " + label + " pty-before " + ProbeUtil.lastSize(got) + " after-resize " + ProbeUtil.lastSize(got2));
    out.write("exit\n".getBytes()); out.flush();
    long w = System.currentTimeMillis(); while (!sh.isClosed() && System.currentTimeMillis() - w < 5000) Thread.sleep(20);
    System.out.println("FEATURE jsch " + label + " shell-exit status=" + sh.getExitStatus() + " closed=" + sh.isClosed());
    sh.disconnect();
    // SFTP v3
    ChannelSftp sftp = (ChannelSftp) s.openChannel("sftp");
    sftp.connect(10000);
    String home = sftp.pwd();
    sftp.put(new ByteArrayInputStream("hello-sftp\n".getBytes()), "consolu-spike.txt");
    ByteArrayOutputStream bo = new ByteArrayOutputStream(); sftp.get("consolu-spike.txt", bo);
    int ls = sftp.ls(".").size();
    sftp.rm("consolu-spike.txt");
    System.out.println("FEATURE jsch " + label + " sftp version=" + sftp.getServerVersion() + " pwd=" + home + " roundtrip=" + bo.toString().trim() + " ls=" + ls);
    sftp.disconnect();
    // keepalive
    s.sendKeepAliveMsg();
    System.out.println("FEATURE jsch " + label + " keepalive-sent ok; still-connected=" + s.isConnected());
    // direct-tcpip stream (jump-host primitive): connect to the same sshd and read its banner
    ChannelDirectTCPIP d = (ChannelDirectTCPIP) s.openChannel("direct-tcpip");
    d.setHost("127.0.0.1"); d.setPort(port);
    InputStream din = d.getInputStream();
    d.connect(10000);
    String banner = ProbeUtil.readLine(din, 5000);
    System.out.println("FEATURE jsch " + label + " direct-tcpip banner=" + banner);
    d.disconnect();
    // local port forward
    int lp = s.setPortForwardingL(0, "127.0.0.1", port);
    try (java.net.Socket so = new java.net.Socket("127.0.0.1", lp)) {
      so.setSoTimeout(5000);
      System.out.println("FEATURE jsch " + label + " local-forward port=" + lp + " banner=" + ProbeUtil.readLine(so.getInputStream(), 5000));
    }
    s.delPortForwardingL(lp);
    // throughput: 10 MB through exec stdout
    ChannelExec ch = (ChannelExec) s.openChannel("exec");
    ch.setCommand("head -c 10485760 /dev/zero");
    InputStream ein = ch.getInputStream();
    long t1 = System.nanoTime();
    ch.connect(10000);
    long total = 0; byte[] b = new byte[65536]; int n;
    while ((n = ein.read(b)) >= 0) total += n;
    double sec = (System.nanoTime() - t1) / 1e9;
    System.out.printf("FEATURE jsch %s throughput bytes=%d sec=%.2f MBps=%.2f%n", label, total, sec, total / 1048576.0 / sec);
    ch.disconnect();
    s.disconnect();
  }

}
