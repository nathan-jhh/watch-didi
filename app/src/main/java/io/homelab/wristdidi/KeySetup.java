package io.homelab.wristdidi;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

/**
 * 用电脑经 ADB 写入 Key（手表上很难输入几百字符的 Key）。
 *
 * 只接受 adb shell（uid 2000）和 root 调用，手表上的其他应用调用会被拒绝。
 * 电脑端用 scripts/set-keys.sh，它最终执行：
 *   adb shell content call --uri content://io.homelab.wristdidi.setup --method mcp --arg <Key>
 * 方法：
 *   mcp    先向滴滴验证，通过后加密保存滴滴 MCP Key（有进行中行程时拒绝更换）
 *   map    加密保存滴图地图 Key（地图 Key 只能在手表上实际加载地图时验证）
 *   status 返回两个 Key 是否已设置，不返回 Key 本身
 * 结果放在返回 Bundle 的 ok（布尔）和 message（文字）里。
 */
public final class KeySetup extends ContentProvider {
    private static final int SHELL_UID = 2000;

    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        int uid = Binder.getCallingUid();
        if (uid != SHELL_UID && uid != 0 && uid != Process.myUid())
            throw new SecurityException("只允许 adb shell 调用");
        long token = Binder.clearCallingIdentity();
        try {
            switch (method == null ? "" : method) {
                case "status":
                    return reply(true, "mcp=" + SecretStore.configured(getContext())
                            + " map=" + SecretStore.mapConfigured(getContext()));
                case "mcp": {
                    String key = arg == null ? "" : arg.trim();
                    if (!SecretStore.valid(key)) return reply(false, "Key 格式不对：请复制滴滴控制台里完整的 MCP Key");
                    GatewayClient.test(getContext(), key);
                    GatewayClient.replaceKey(getContext(), key);
                    return reply(true, "滴滴 MCP Key 验证通过，已保存");
                }
                case "map": {
                    String key = arg == null ? "" : arg.trim();
                    if (!SecretStore.validMapKey(key)) return reply(false, "地图 Key 格式不对：请复制滴图控制台里完整的 Key");
                    SecretStore.saveMap(getContext(), key);
                    return reply(true, WatchMap.privacyAgreed(getContext())
                            ? "滴图地图 Key 已保存，打开地图选点即可验证"
                            : "滴图地图 Key 已保存。首次使用前请在手表「设置 › 滴图地图」同意隐私说明");
                }
                default:
                    return reply(false, "未知方法：" + method);
            }
        } catch (GatewayClient.Rejected e) {
            return reply(false, e.getMessage());
        } catch (Exception e) {
            return reply(false, "保存失败，请重试（" + e.getClass().getSimpleName() + "）");
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    private static Bundle reply(boolean ok, String message) {
        Bundle b = new Bundle();
        b.putBoolean("ok", ok);
        b.putString("message", message);
        return b;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { return 0; }
}
