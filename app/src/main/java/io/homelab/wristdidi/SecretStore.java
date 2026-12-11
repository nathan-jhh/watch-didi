package io.homelab.wristdidi;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** 滴滴 MCP Key 与滴图地图 Key 的本机加密存储：AES-GCM，密钥保存在 Android Keystore，不可导出。 */
final class SecretStore {
    private static final String ALIAS = "wrist_didi_sandbox_v1", PREF = "encrypted_sandbox_key";
    /** 滴图地图 Key，与滴滴 Key 共用同一个 Keystore 密钥加密，分开存放。 */
    private static final String MAP_PREF = "encrypted_didimap_key";

    static boolean validMapKey(String key) {
        // 滴图控制台给出的 Key 是数百字符的 Base64 串（常见约 700 字符）。
        return key != null && key.matches("[A-Za-z0-9_.~+/-]{16,2048}={0,2}");
    }

    static boolean mapConfigured(Context c) {
        return GatewayClient.prefs(c).contains(MAP_PREF);
    }

    static synchronized void saveMap(Context c, String value) throws Exception {
        if (!validMapKey(value)) throw new IllegalArgumentException();
        store(c, MAP_PREF, value);
    }

    static synchronized String loadMap(Context c) throws Exception {
        return read(c, MAP_PREF, "请先设置滴图地图 Key（可用电脑运行 scripts/set-keys.sh）", "手表无法读取地图 Key，请重新设置");
    }

    static boolean valid(String key) {
        return key != null && key.matches("[A-Za-z0-9_.~+/-]{16,256}={0,2}");
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return (SecretKey) ks.getKey(ALIAS, null);
    }

    static synchronized void save(Context c, String value) throws Exception {
        if (!valid(value)) throw new IllegalArgumentException();
        store(c, PREF, value);
    }

    private static void store(Context c, String pref, String value) throws Exception {
        SecretKey key = key();
        if (key == null) {
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            key = gen.generateKey();
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        String packed = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":" +
                Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        if (!GatewayClient.prefs(c).edit().putString(pref, packed).commit()) throw new java.io.IOException();
    }

    static boolean configured(Context c) {
        return GatewayClient.prefs(c).contains(PREF);
    }

    static synchronized String load(Context c) throws Exception {
        return read(c, PREF, "请先设置滴滴 MCP Key（可用电脑运行 scripts/set-keys.sh）", "手表无法读取已保存的 Key，请重新设置");
    }

    private static String read(Context c, String pref, String missing, String broken) throws Exception {
        String packed = GatewayClient.prefs(c).getString(pref, "");
        String[] parts = packed.split(":", 2);
        if (parts.length != 2) throw new GatewayClient.Rejected(missing);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new GatewayClient.Rejected(broken);
        }
    }
}
