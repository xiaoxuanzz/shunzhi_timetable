package cn.edu.sdpt.kebiao.core;

import java.math.BigInteger;
import java.security.SecureRandom;

/**
 * SM3 摘要 + SM2 加密（国密），纯 Java 实现。
 *
 * 由桌面版 sm2.py 逐行移植，算法与测试向量完全一致：
 *   · SM3 通过 GB/T 32905 标准测试向量（abc / abcd*16 / 空串）
 *   · SM2 曲线参数取 GB/T 32918.5
 *   · 密文格式 C1‖C2‖C3，C1 = 0x04‖X1‖Y1，最终 base64
 *
 * ⚠ 顺序是 C1‖C2‖C3（旧式），不是 GB/T 32918 的 C1‖C3‖C2 —— 详见下面 encrypt() 的说明。
 *
 * 学校统一认证的 /rest_token 要求 password 字段就是这个格式。
 * 之所以自己实现而不用 BouncyCastle：BC 的 SM2 默认输出 ASN.1 DER，
 * 与学校要的裸拼接格式不同，还要额外做编码转换 —— 反而更容易出错。
 */
public final class Sm2 {

    private Sm2() {}

    // ---------------------------------------------------------------- SM3

    private static final int[] SM3_IV = {
            0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600,
            0xA96F30BC, 0x163138AA, 0xE38DEE4D, 0xB0FB0E4E,
    };
    private static final int MASK32 = 0xFFFFFFFF;

    private static int rotl32(int x, int n) {
        n &= 31;
        return (x << n) | (x >>> (32 - n));
    }

    private static int p0(int x) {
        return x ^ rotl32(x, 9) ^ rotl32(x, 17);
    }

    private static int p1(int x) {
        return x ^ rotl32(x, 15) ^ rotl32(x, 23);
    }

    private static int[] cf(int[] v, byte[] block, int off) {
        int[] w = new int[68];
        for (int j = 0; j < 16; j++) {
            w[j] = ((block[off + j * 4] & 0xFF) << 24)
                    | ((block[off + j * 4 + 1] & 0xFF) << 16)
                    | ((block[off + j * 4 + 2] & 0xFF) << 8)
                    | (block[off + j * 4 + 3] & 0xFF);
        }
        for (int j = 16; j < 68; j++) {
            w[j] = p1(w[j - 16] ^ w[j - 9] ^ rotl32(w[j - 3], 15))
                    ^ rotl32(w[j - 13], 7) ^ w[j - 6];
        }
        int[] w1 = new int[64];
        for (int j = 0; j < 64; j++) w1[j] = w[j] ^ w[j + 4];

        int a = v[0], b = v[1], c = v[2], d = v[3], e = v[4], f = v[5], g = v[6], h = v[7];
        for (int j = 0; j < 64; j++) {
            int ff, gg, tj;
            if (j < 16) {
                ff = a ^ b ^ c;
                gg = e ^ f ^ g;
                tj = 0x79CC4519;
            } else {
                ff = (a & b) | (a & c) | (b & c);
                gg = (e & f) | ((~e) & g);
                tj = 0x7A879D8A;
            }
            int ss1 = rotl32(rotl32(a, 12) + e + rotl32(tj, j), 7);
            int ss2 = ss1 ^ rotl32(a, 12);
            int tt1 = ff + d + ss2 + w1[j];
            int tt2 = gg + h + ss1 + w[j];
            d = c;
            c = rotl32(b, 9);
            b = a;
            a = tt1;
            h = g;
            g = rotl32(f, 19);
            f = e;
            e = p0(tt2);
        }
        return new int[]{v[0] ^ a, v[1] ^ b, v[2] ^ c, v[3] ^ d,
                         v[4] ^ e, v[5] ^ f, v[6] ^ g, v[7] ^ h};
    }

    /** SM3 摘要，32 字节 */
    public static byte[] sm3(byte[] data) {
        int bitLen = data.length * 8;
        int padLen = 64 - ((data.length + 9) % 64);
        if (padLen == 64) padLen = 0;
        byte[] padded = new byte[data.length + 1 + padLen + 8];
        System.arraycopy(data, 0, padded, 0, data.length);
        padded[data.length] = (byte) 0x80;
        long bl = bitLen & 0xFFFFFFFFL;
        for (int i = 0; i < 8; i++) {
            padded[padded.length - 1 - i] = (byte) (bl >>> (8 * i));
        }
        int[] v = SM3_IV.clone();
        for (int off = 0; off < padded.length; off += 64) {
            v = cf(v, padded, off);
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            out[i * 4] = (byte) (v[i] >>> 24);
            out[i * 4 + 1] = (byte) (v[i] >>> 16);
            out[i * 4 + 2] = (byte) (v[i] >>> 8);
            out[i * 4 + 3] = (byte) v[i];
        }
        return out;
    }

    // ---------------------------------------------------------------- 曲线

    private static final BigInteger P = new BigInteger(
            "FFFFFFFEFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF00000000FFFFFFFFFFFFFFFF", 16);
    private static final BigInteger A = new BigInteger(
            "FFFFFFFEFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF00000000FFFFFFFFFFFFFFFC", 16);
    private static final BigInteger B = new BigInteger(
            "28E9FA9E9D9F5E344D5A9E4BCF6509A7F39789F515AB8F92DDBCBD414D940E93", 16);
    private static final BigInteger N = new BigInteger(
            "FFFFFFFEFFFFFFFFFFFFFFFFFFFFFFFF7203DF6B21C6052B53BBF40939D54123", 16);
    private static final BigInteger GX = new BigInteger(
            "32C4AE2C1F1981195F9904466A39C9948FE30BBFF2660BE1715A4589334C74C7", 16);
    private static final BigInteger GY = new BigInteger(
            "BC3736A2F4F6779C59BDCEE36B692153D0A9877CC62A474002DF32E52139F0A0", 16);

    /** 仿射坐标点；null 表示无穷远点 */
    private static final class Pt {
        final BigInteger x, y;
        Pt(BigInteger x, BigInteger y) { this.x = x; this.y = y; }
    }

    private static final Pt G = new Pt(GX, GY);

    private static Pt add(Pt p1, Pt p2) {
        if (p1 == null) return p2;
        if (p2 == null) return p1;
        BigInteger x1 = p1.x, y1 = p1.y, x2 = p2.x, y2 = p2.y;
        BigInteger lam;
        if (x1.equals(x2)) {
            if (y1.add(y2).mod(P).signum() == 0) return null;
            lam = x1.multiply(x1).multiply(BigInteger.valueOf(3)).add(A)
                    .multiply(y1.shiftLeft(1).modInverse(P)).mod(P);
        } else {
            lam = y2.subtract(y1).multiply(x2.subtract(x1).modInverse(P)).mod(P);
        }
        BigInteger x3 = lam.multiply(lam).subtract(x1).subtract(x2).mod(P);
        BigInteger y3 = lam.multiply(x1.subtract(x3)).subtract(y1).mod(P);
        return new Pt(x3, y3);
    }

    private static Pt mul(BigInteger k, Pt pt) {
        Pt r = null, a = pt;
        BigInteger kk = k;
        while (kk.signum() > 0) {
            if (kk.testBit(0)) r = add(r, a);
            a = add(a, a);
            kk = kk.shiftRight(1);
        }
        return r;
    }

    private static byte[] kdf(byte[] z, int klen) {
        if (klen <= 0) return new byte[0];
        byte[] out = new byte[klen];
        int done = 0, ct = 1;
        while (done < klen) {
            byte[] c = new byte[]{(byte) (ct >>> 24), (byte) (ct >>> 16),
                                  (byte) (ct >>> 8), (byte) ct};
            byte[] t = sm3(concat(z, c));
            int n = Math.min(t.length, klen - done);
            System.arraycopy(t, 0, out, done, n);
            done += n;
            ct++;
        }
        return out;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static byte[] concat3(byte[] a, byte[] b, byte[] c) {
        byte[] r = new byte[a.length + b.length + c.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        System.arraycopy(c, 0, r, a.length + b.length, c.length);
        return r;
    }

    private static byte[] be32(BigInteger v) {
        byte[] out = new byte[32];
        byte[] raw = v.toByteArray();
        int src = 0;
        if (raw.length > 32) src = raw.length - 32;          // 去掉符号位补的 0x00
        int len = Math.min(raw.length - src, 32);
        System.arraycopy(raw, src, out, 32 - len, len);
        return out;
    }

    /**
     * 解析公钥：接受 130 位 HEX（"04" 开头）或 Base64，统一成 65 字节 04‖X‖Y。
     * 与 Python 版 _parse_public_key 一致。
     */
    static byte[] parsePublicKey(String key) {
        String s = key.replaceAll("\\s", "");
        byte[] raw;
        if (s.length() == 130 && s.startsWith("04") && s.matches("[0-9a-fA-F]+")) {
            raw = hex(s);
        } else {
            raw = android.util.Base64.decode(s, android.util.Base64.DEFAULT);
        }
        if (raw == null || raw.length != 65 || raw[0] != 0x04) {
            throw new IllegalArgumentException("SM2 公钥格式无法识别");
        }
        return raw;
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static final SecureRandom RNG = new SecureRandom();

    /**
     * SM2 加密，返回 C1‖C2‖C3（C1 = 04‖X1Y1）。
     *
     * ⚠ 拼接顺序必须是 C1‖C2‖C3。学校统一认证前端用的是一套 jsbn 老实现
     * （IDaaS 的 sm2_all.js，注释 "SM2 v1.0 ct 20170215"），它的输出是
     * `hex2b64(c1 + c2 + c3)`；校园助手 App 用的 dart_sm 是同一份代码的 Dart 移植，
     * 输出同样是 c1+c2+c3。官方 GB/T 32918 的 C1‖C3‖C2 在这里**服务端不认**：
     * 服务端会按 C1‖C2‖C3 去切分，把 32 字节的 C3 当成密码正文，
     * 解出来必然对不上 → /rest_token 回 invalid_grant → 前端显示"学号或密码错误"。
     *
     * 与 sm2.py 的 sm2_encrypt 行为一致：KDF 全零时换随机数重来。
     */
    public static byte[] encrypt(String publicKey, byte[] message) {
        byte[] raw = parsePublicKey(publicKey);
        BigInteger pbx = new BigInteger(1, java.util.Arrays.copyOfRange(raw, 1, 33));
        BigInteger pby = new BigInteger(1, java.util.Arrays.copyOfRange(raw, 33, 65));
        Pt pb = new Pt(pbx, pby);

        // 校验公钥确实在曲线上（防恶意公钥）
        BigInteger lhs = pby.multiply(pby).mod(P);
        BigInteger rhs = pbx.modPow(BigInteger.valueOf(3), P)
                .add(A.multiply(pbx)).add(B).mod(P);
        if (!lhs.equals(rhs)) throw new IllegalArgumentException("公钥不在 SM2 曲线上");

        while (true) {
            BigInteger k;
            do {
                k = new BigInteger(256, RNG);
            } while (k.signum() == 0 || k.compareTo(N.subtract(BigInteger.ONE)) >= 0);

            Pt c1 = mul(k, G);
            if (c1 == null) continue;
            Pt s = mul(k, pb);
            byte[] x2 = be32(s.x), y2 = be32(s.y);
            byte[] t = kdf(concat(x2, y2), message.length);

            if (message.length > 0) {
                boolean allZero = true;
                for (byte value : t) { if (value != 0) { allZero = false; break; } }
                if (allZero) continue;                    // 极少见，换 k 重来
            }

            byte[] c2 = new byte[message.length];
            for (int i = 0; i < message.length; i++) c2[i] = (byte) (message[i] ^ t[i]);
            byte[] c3 = sm3(concat3(x2, message, y2));

            byte[] c1b = new byte[65];
            c1b[0] = 0x04;
            System.arraycopy(be32(c1.x), 0, c1b, 1, 32);
            System.arraycopy(be32(c1.y), 0, c1b, 33, 32);
            // C1‖C2‖C3：学校（IDaaS 前端 / 校园助手）用的都是这个旧式顺序，别改成 C1‖C3‖C2
            return concat3(c1b, c2, c3);
        }
    }

    /** 登录接口要的格式：base64(C1‖C2‖C3) */
    public static String encryptB64(String publicKey, String plaintext) {
        byte[] ct = encrypt(publicKey, plaintext.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return android.util.Base64.encodeToString(ct, android.util.Base64.NO_WRAP);
    }
}
