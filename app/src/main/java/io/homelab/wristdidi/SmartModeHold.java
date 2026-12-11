package io.homelab.wristdidi;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 有进行中行程时，让手表抬腕显示 Android 表盘，而不是低功耗芯片画的表盘。
 *
 * 背景：OWW212 开着「智能模式」（smart_mode_switch=1）时，息屏后显示交给低功耗芯片（MCU），
 * 抬腕看到的是芯片画的相册表盘，只有照片和时间，没有相册表盘行程卡和右上支付宝（两者都由 Android 画），
 * 点一下屏幕才切回 Android。
 *
 * 系统服务 bm.manager（wear-services.jar BmManagerService）给第三方应用留了
 * setStandardState(true)：登记后 BmState.getBmState() 返回 Android 状态，系统不切到芯片，
 * 和充电、通话、运动时一样，抬腕由 Android 点亮屏幕。条件只是清单里声明
 * com.heytap.accessory.permission.ACCESSORY_FRAMEWORK（系统只查是否声明）。
 * 系统按包名列表登记，同一包登记两次就要撤两次，所以撤销时按 getStandardState 循环撤到为止；
 * 进程被杀时系统 AppStrategy 发现进程不在会自动撤销。
 *
 * 代价：行程期间息屏不进低功耗芯片显示，耗电比平时多；只在 RideMonitor 运行（有进行中行程）时登记。
 * 接口不存在或调用失败只记日志，不影响打车主流程。
 */
final class SmartModeHold {
    private static final String TAG = "SmartModeHold";
    private static final String DESCRIPTOR = "android.os.IBmManager";
    /** 交易号取自手表 wear-framework.jar 的 IBmManager.Stub（OWW212 A.90）。 */
    private static final int SET_STANDARD_STATE = 30, GET_STANDARD_STATE = 31;

    /** 所有登记／撤销都在同一条后台线程上按调用顺序执行：避免乱序把状态锁在开启，也不在主线程做跨进程调用。 */
    private static final ExecutorService SERIAL = Executors.newSingleThreadExecutor();

    private SmartModeHold() { }

    static void request(boolean on) {
        SERIAL.execute(() -> set(on));
    }

    private static void set(boolean on) {
        try {
            IBinder b = binder();
            if (b == null) { Log.w(TAG, "bm.manager 不存在"); return; }
            if (on) {
                if (!get(b)) call(b, true);
            } else {
                for (int i = 0; i < 5 && get(b); i++) call(b, false);
            }
            Log.i(TAG, "standard state " + on + " -> " + get(b));
        } catch (Throwable t) {
            Log.w(TAG, "set " + on + " failed", t);
        }
    }

    private static IBinder binder() throws Exception {
        return (IBinder) Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "bm.manager");
    }

    private static void call(IBinder b, boolean on) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            data.writeInt(on ? 1 : 0);
            b.transact(SET_STANDARD_STATE, data, reply, 0);
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static boolean get(IBinder b) throws Exception {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            b.transact(GET_STANDARD_STATE, data, reply, 0);
            reply.readException();
            return reply.readInt() != 0;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
