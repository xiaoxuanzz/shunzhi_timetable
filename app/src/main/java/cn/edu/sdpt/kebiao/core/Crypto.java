package cn.edu.sdpt.kebiao.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 本机加密的唯一出口 —— 令牌保险库与课表磁盘缓存都走这里。
 *
 * 防护设计（对应"拒绝被抓包、拆包获取"）：
 *
 *  1. 密钥在 Android Keystore 里生成，**不可导出**（KeyGenParameterSpec 默认
 *     就是 non-exportable，setKeyExportable 早已废弃），明文密钥任何时刻
 *     都不进 Java 堆，因此：
 *       · 拆 APK 拿不到密钥 —— 密钥根本不在包里
 *       · 内存 dump 拿不到密钥 —— 只在 TEE/TrustZone 内部使用
 *       · root 后拷走数据文件也没用 —— 没有密钥，AES-256-GCM 不可暴破
 *     密钥还与应用签名绑定：换签名重打包，Keystore 条目直接不可见。
 *
 *  2. AES-256-GCM 自带完整性校验：改一个 bit 就解密失败，
 *     攻击者无法篡改密文字段。
 *
 *  3. AAD 绑定"用途标签"：把课表密文冒充成令牌、或把 A 周课表搬到 B 周，
 *     解密都会失败，防同文件内的字段重放/错位。
 *
 *  4. **IV 由 Keystore 自己生成**（c.getIV() 取回后与密文一起存）。
 *     注意：Android Keystore 明确拒绝外部传入的 IV，
 *     传了会抛 InvalidAlgorithmParameterException
 *     "Caller-provided IV not permitted" —— 这一点已在真机/模拟器上踩过。
 *
 *  5. Keystore 不可用的极少数定制 ROM 上，退回到"设备本地随机 seed 派生密钥"，
 *     仍然不存明文；两条路径都记日志，便于排查。
 */
public final class Crypto {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "kb_data_key_v1";
    private static final String PREF = "kb_vault_meta";
    private static final String SEED_KEY = "kb_fallback_seed";

    private static volatile SecretKey cachedKey;
    private static volatile boolean usingKeystore;

    private Crypto() { }

    // ------------------------------------------------------------ 密钥

    private static SecretKey key(Context ctx) {
        SecretKey k = cachedKey;
        if (k != null) return k;
        synchronized (Crypto.class) {
            if (cachedKey != null) return cachedKey;
            SecretKey made = keystoreKey();
            if (made == null) made = fallbackKey(ctx);
            cachedKey = made;
            return cachedKey;
        }
    }

    private static SecretKey keystoreKey() {
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            KeyStore.Entry existing = ks.getEntry(KEY_ALIAS, null);
            if (existing instanceof KeyStore.SecretKeyEntry) {
                usingKeystore = true;
                return ((KeyStore.SecretKeyEntry) existing).getSecretKey();
            }
            KeyGenerator kg = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            kg.init(new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            usingKeystore = true;
            Logx.i(Logx.CAT_DATA, "已生成 Keystore 硬件级加密密钥");
            return kg.generateKey();
        } catch (Throwable t) {
            Logx.e(Logx.CAT_DATA, "Keystore 不可用，退回设备绑定派生密钥", t);
            usingKeystore = false;
            return null;
        }
    }

    /**
     * 兜底密钥：由首次生成的本地随机 seed 派生。
     * 强度不如 Keystore，但绝不存明文，且 seed 在应用私有目录里。
     */
    private static SecretKey fallbackKey(Context ctx) {
        try {
            SharedPreferences sp =
                    ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String seed = sp.getString(SEED_KEY, null);
            if (seed == null) {
                byte[] r = new byte[32];
                new java.security.SecureRandom().nextBytes(r);
                seed = Base64.encodeToString(r, Base64.NO_WRAP);
                sp.edit().putString(SEED_KEY, seed).apply();
            }
            byte[] k = Sm2.sm3((seed + "|cn.edu.sdpt.kebiao/vault")
                    .getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(k, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("无法初始化加密密钥", e);
        }
    }

    public static boolean isHardwareBacked() { return usingKeystore; }

    // ------------------------------------------------------------ 加解密

    /** @return [iv, 密文] */
    public static byte[][] encrypt(Context ctx, String purposeTag, byte[] plain)
            throws GeneralSecurity {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key(ctx));            // IV 交给 Keystore 生成
            c.updateAAD(purposeTag.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plain);
            return new byte[][]{c.getIV(), ct};
        } catch (Exception e) {
            throw new GeneralSecurity("加密失败(" + purposeTag + "): " + e.getMessage(), e);
        }
    }

    public static byte[] decrypt(Context ctx, String purposeTag, byte[] iv, byte[] cipherText)
            throws GeneralSecurity {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(ctx), new GCMParameterSpec(128, iv));
            c.updateAAD(purposeTag.getBytes(StandardCharsets.UTF_8));
            return c.doFinal(cipherText);
        } catch (Exception e) {
            // 密文被改过 / 换设备 / 换签名 —— 一律当作不可用，不回退明文
            throw new GeneralSecurity("解密失败(" + purposeTag + ")，视为无数据", e);
        }
    }

    public static String enc64(Context ctx, String tag, String plain) throws GeneralSecurity {
        byte[][] out = encrypt(ctx, tag, plain.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(out[0], Base64.NO_WRAP) + "$"
                + Base64.encodeToString(out[1], Base64.NO_WRAP);
    }

    public static String dec64(Context ctx, String tag, String packed) throws GeneralSecurity {
        int i = packed.indexOf('$');
        if (i <= 0) throw new GeneralSecurity("密文格式不对", null);
        byte[] iv = Base64.decode(packed.substring(0, i), Base64.NO_WRAP);
        byte[] ct = Base64.decode(packed.substring(i + 1), Base64.NO_WRAP);
        return new String(decrypt(ctx, tag, iv, ct), StandardCharsets.UTF_8);
    }

    /** 让密钥失效（退出登录/自毁时可选调用） */
    public static void destroyKey() {
        cachedKey = null;
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS);
            Logx.w(Logx.CAT_DATA, "已删除加密密钥，本机数据不可再解密");
        } catch (Exception e) {
            Logx.e(Logx.CAT_DATA, "删除密钥失败", e);
        }
    }

    /** 统一异常类型，调用方好处理 */
    public static class GeneralSecurity extends Exception {
        public GeneralSecurity(String msg, Throwable cause) { super(msg, cause); }
    }
}
