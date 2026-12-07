// Lane net — SSH library spike probe for sshj. Pure JVM, no secrets in source.
// Usage: java -cp sshj.jar:bcprov:bcpkix:bcutil:slf4j-api:asn-one:. ProbeSshj <host> <port> <user> <keydir> <label>
import net.schmizz.sshj.*;
import net.schmizz.sshj.common.Factory;
import net.schmizz.sshj.connection.channel.direct.Session;
import net.schmizz.sshj.transport.verification.PromiscuousVerifier;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class ProbeSshj {
  static String host, user, keydir, label; static int port;

  public static void main(String[] a) throws Exception {
    host = a[0]; port = Integer.parseInt(a[1]); user = a[2]; keydir = a[3]; label = a[4];
    DefaultConfig d = new DefaultConfig();
    System.out.println("# ProbeSshj " + label + " java=" + System.getProperty("java.version"));
    System.out.println("# kex=" + names(d.getKeyExchangeFactories()));
    System.out.println("# ciphers=" + names(d.getCipherFactories()));
    System.out.println("# macs=" + names(d.getMACFactories()));
    System.out.println("# keyalgs=" + names(d.getKeyAlgorithms()));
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
      System.out.printf("RESULT sshj %s %-8s %-40s %5d ms  %s%n", label, t[0], t[1], (System.nanoTime() - t0) / 1_000_000, res);
    }
    System.out.println("SUMMARY sshj " + label + " ok=" + ok + " fail=" + fail);
    try { features(); } catch (Throwable e) { System.out.println("FEATURE sshj " + label + " FAIL " + e); }
  }

  static String names(List<? extends Factory.Named<?>> l) { StringBuilder sb = new StringBuilder(); for (Factory.Named<?> f : l) sb.append(f.getName()).append(','); return sb.toString(); }

  @SuppressWarnings({"unchecked", "rawtypes"})
  static List filter(List l, String name) {
    List out = new ArrayList();
    for (Object o : l) if (((Factory.Named) o).getName().equals(name)) out.add(o);
    if (out.isEmpty()) throw new IllegalStateException("not offered by sshj: " + name);
    return out;
  }

  @SuppressWarnings("unchecked")
  static String one(String cat, String alg) throws Exception {
    DefaultConfig cfg = new DefaultConfig();
    String key = "id_ed25519"; char[] pass = null;
    switch (cat) {
      case "kex": cfg.setKeyExchangeFactories(filter(cfg.getKeyExchangeFactories(), alg)); break;
      case "cipher": cfg.setCipherFactories(filter(cfg.getCipherFactories(), alg)); break;
      case "mac": cfg.setCipherFactories(filter(cfg.getCipherFactories(), "aes128-ctr")); cfg.setMACFactories(filter(cfg.getMACFactories(), alg)); break;
      case "hostkey": cfg.setKeyAlgorithms(filter(cfg.getKeyAlgorithms(), alg)); break;
      case "userkey": key = alg; if (key.endsWith("_pass")) pass = "spike-pass-123".toCharArray(); break;
    }
    SSHClient ssh = new SSHClient(cfg);
    ssh.addHostKeyVerifier(new PromiscuousVerifier());
    try {
      ssh.connect(host, port);
      ssh.authPublickey(user, ssh.loadKeys(Paths.get(keydir, key).toString(), pass));
      try (Session s = ssh.startSession()) {
        Session.Command c = s.exec("echo ok-$((6*7))");
        String out = new String(readAll(c.getInputStream()), "UTF-8");
        c.join(5, TimeUnit.SECONDS);
        return "OK out=" + out.trim() + " exit=" + c.getExitStatus();
      }
    } finally { ssh.disconnect(); }
  }

  static byte[] readAll(InputStream in) throws IOException {
    ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] b = new byte[65536]; int n;
    while ((n = in.read(b)) >= 0) bo.write(b, 0, n);
    return bo.toByteArray();
  }

  static void features() throws Exception {
    SSHClient ssh = new SSHClient(new DefaultConfig());
    ssh.addHostKeyVerifier(new PromiscuousVerifier());
    long t0 = System.nanoTime();
    ssh.connect(host, port);
    ssh.authPublickey(user, ssh.loadKeys(Paths.get(keydir, "id_ed25519").toString(), (char[]) null));
    System.out.printf("FEATURE sshj %s connect-ms %d%n", label, (System.nanoTime() - t0) / 1_000_000);
    try (Session s = ssh.startSession()) {
      s.allocatePTY("xterm-256color", 80, 24, 640, 480, Collections.emptyMap());
      Session.Shell sh = s.startShell();
      OutputStream o = sh.getOutputStream(); InputStream in = sh.getInputStream();
      o.write("stty size; echo MARK1\n".getBytes()); o.flush(); String g1 = ProbeUtil.readUntil(in, "MARK1", 10000);
      sh.changeWindowDimensions(132, 43, 1320, 860); Thread.sleep(300);
      o.write("stty size; echo MARK2\n".getBytes()); o.flush(); String g2 = ProbeUtil.readUntil(in, "MARK2", 10000);
      System.out.println("FEATURE sshj " + label + " pty-before " + ProbeUtil.lastSize(g1) + " after-resize " + ProbeUtil.lastSize(g2));
    }
    try (Session s = ssh.startSession()) {
      Session.Command c = s.exec("head -c 10485760 /dev/zero");
      long t1 = System.nanoTime(); long total = readAll(c.getInputStream()).length; double sec = (System.nanoTime() - t1) / 1e9;
      System.out.printf("FEATURE sshj %s throughput bytes=%d sec=%.2f MBps=%.2f%n", label, total, sec, total / 1048576.0 / sec);
    }
    ssh.disconnect();
  }
}
