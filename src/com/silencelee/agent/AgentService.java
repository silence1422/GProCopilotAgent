package com.silencelee.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * GPro Copilot Agent: 设备端常驻控制代理。
 *
 * 处理高频音量/背光、Settings 读写，以及通过 MtkDaemon 执行白名单 JNI 读写。
 * JNI key、数值和 update 在 Agent 侧按白名单校验。
 *
 * 协议 v3：Release TCP 39876、Debug TCP 39877，每行一个 JSON 对象。
 * - 服务端先发 hello（deviceId + nonce + caps），客户端回 HMAC 挑战响应；
 * - 认证后使用嵌套 JSON 的 req/res/ev 帧；
 * - 凭据只来自 TokenStore（由 DUMP 保护的 PairingReceiver 写入）。
 */
public class AgentService extends Service {
    public static final String TAG = "GProCopilotAgent";
    public static final int PORT = 39876;
    private static final String CHANNEL_ID = "agent";

    private static volatile AgentService instance;

    private volatile ServerSocket server;
    private Thread acceptThread;
    private volatile boolean running;
    private Thread volumePollThread;
    private final AtomicInteger activeConnections = new AtomicInteger();
    private final Set<AgentSession> sessions = ConcurrentHashMap.newKeySet();
    private TokenStore tokenStore;
    private DeviceIdentity deviceIdentity;
    private SessionRegistry sessionRegistry;
    private final TvServiceExecutor tvServiceExecutor = new TvServiceExecutor();
    private TvServiceJni tvServiceJni;
    private com.silencelee.agent.mtk.MtkDaemonClient mtkDaemon;
    private AudioManager audio;

    /** 亮屏空闲期反向 UDP 探测的持久化与调度状态。 */
    private static final String KEEPALIVE_PREFS = "agent_lan_keepalive";
    private static final String KEY_RECENT_CLIENT_IPS = "recent_client_ips";
    private final Object keepAliveLock = new Object();
    private SharedPreferences keepAlivePrefs;
    private List<String> recentClientIps = new ArrayList<>();
    private ScheduledExecutorService keepAliveExecutor;
    private ScheduledFuture<?> keepAliveFuture;
    private volatile boolean screenOn = true;
    private boolean screenReceiverRegistered = false;
    private BroadcastReceiver screenReceiver;
    private final AtomicLong lastKeepAliveErrorLogMs = new AtomicLong(0L);

    /** 只读 UDP 发现监听（与 TCP 同端口），用于已配对设备 IP 漂移定位。 */
    private volatile DatagramSocket discoverySocket;
    private volatile boolean discoveryRunning;
    private Thread discoveryThread;

    /** 背光变化的 ContentObserver 和事件去抖都跑在这个线程上。 */
    private HandlerThread stateThread;
    private Handler stateHandler;
    private ContentObserver backlightObserver;

    private final AtomicLong eventSeq = new AtomicLong();
    /** 串行化音频写入/读取与三字段状态更新，避免轮询与命令交错。 */
    private final Object volumeStateLock = new Object();
    private volatile int lastVolume = -1;
    private volatile int lastNonZeroVolume = -1;
    private volatile boolean lastMuted;
    private volatile boolean backlightRampActive;
    private volatile long lastAgentBacklightWriteAt;
    /**
     * 桌面态探测缓存快照：dumpsys 需要几百毫秒，state 又不能太慢。
     * 每次成功/失败/失效都整体替换快照，读取方一次拿到一致三元组。
     */
    private final AtomicReference<DesktopCache> desktopCache =
            new AtomicReference<>(DesktopCache.EMPTY);
    /** power.sleep 的 3 秒防重入冷却（STR 唤醒后进程存活，不能用持久布尔锁）。 */
    private final PowerSleepSpec.Cooldown powerSleepCooldown = new PowerSleepSpec.Cooldown();

    private final Runnable backlightEventRunnable =
            () -> broadcastState("device", false, true);
    private final Runnable agentBacklightEventRunnable =
            () -> broadcastState("agent", false, true);

    /** 背光渐变的代际号：新目标/瞬时写入会 +1，旧线程看到不一致就退出。 */
    private final BacklightRampGate rampGate = new BacklightRampGate();
    /** 最近一次写入的背光值；Settings 读不到时用它兜底。 */
    private volatile int currentBacklight = 50;

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        // JNI 读写走常驻 MtkDaemon（system uid，本地 TCP）。端口按变体偏移，
        // Debug 39877+2=39879，Release 39876+2=39878；daemon 用它做单实例绑定。
        int versionCode = 0;
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            versionCode = Build.VERSION.SDK_INT >= 28
                    ? (int) info.getLongVersionCode() : info.versionCode;
        } catch (Exception ignored) {
        }
        // 构建身份同时包含 APK 修改时间：同 versionCode 的开发期重装也会替换旧侧车，
        // 否则 app_process 会继续跑已加载的旧代码。
        long apkModified = new java.io.File(getApplicationInfo().sourceDir).lastModified();
        int build = versionCode ^ (int) (apkModified ^ (apkModified >>> 32));
        mtkDaemon = new com.silencelee.agent.mtk.MtkDaemonClient(
                tvServiceExecutor, PORT + 2, getApplicationInfo().sourceDir,
                Process.myUid(), build);
        tvServiceJni = new TvServiceJni(tvServiceExecutor,
                (request, timeoutMs) -> mtkDaemonRequest(request, timeoutMs));
        currentBacklight = readBacklight();
        lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (lastVolume > 0) lastNonZeroVolume = lastVolume;
        lastMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
        tokenStore = new TokenStore(getFilesDir());
        deviceIdentity = new DeviceIdentity(getFilesDir());
        sessionRegistry = new SessionRegistry();
        instance = this;
        createChannel();
        startForeground(1, buildNotification());
        initLanKeepAlive();
        startLanDiscovery();
    }

    /** 配对成功后由 PairingReceiver 调用：踢掉所有旧连接，强制用新 Token 重认证。 */
    static void invalidateSessions() {
        AgentService current = instance;
        if (current != null) {
            current.tokenStore.invalidateCache();
            current.sessionRegistry.invalidateAll();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!running) {
            startServer();
        }
        startStateObservers();
        startVolumePolling();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        ServerSocket listener = server;
        if (listener != null) {
            try {
                listener.close();
            } catch (Exception ignored) {
            }
        }
        server = null;
        rampGate.begin(() -> { backlightRampActive = false; });
        if (volumePollThread != null) volumePollThread.interrupt();
        if (backlightObserver != null) {
            try {
                getContentResolver().unregisterContentObserver(backlightObserver);
            } catch (Throwable ignored) {
            }
        }
        if (stateHandler != null) stateHandler.removeCallbacksAndMessages(null);
        if (stateThread != null) stateThread.quitSafely();
        for (AgentSession session : sessions) session.markDeadAndClose();
        sessions.clear();
        instance = null;
        if (mtkDaemon != null) {
            // 后台请求关闭侧车；未响应时由侧车空闲超时回收。
            daemon(mtkDaemon::shutdown, "mtk-daemon-shutdown").start();
        }
        shutdownLanDiscovery();
        shutdownLanKeepAlive();
        tvServiceExecutor.shutdown();
        super.onDestroy();
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "GPro Copilot Agent", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("GPro Copilot Agent")
                .setContentText("Listening on tcp:" + PORT)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setOngoing(true)
                .build();
    }

    private void startServer() {
        running = true;
        acceptThread = new Thread(() -> {
            try {
                ServerSocket listener = new ServerSocket();
                listener.setReuseAddress(true);
                listener.bind(new InetSocketAddress(PORT));
                server = listener;
                if (!running) {
                    try { listener.close(); } catch (Exception ignored) { }
                    return;
                }
                Log.i(TAG, "listening on " + PORT);
                while (running) {
                    Socket socket = listener.accept();
                    if (!running) {
                        try { socket.close(); } catch (Exception ignored) { }
                        return;
                    }
                    if (activeConnections.get() >= SessionRegistry.MAX_CONNECTIONS) {
                        try { socket.close(); } catch (Exception ignored) { }
                        continue;
                    }
                    socket.setTcpNoDelay(true);
                    activeConnections.incrementAndGet();
                    updateKeepAliveSchedule();
                    try {
                        LineTransport transport = new SocketLineTransport(socket);
                        AgentSession session = new AgentSession(
                                transport, tokenStore, deviceIdentity,
                                buildCaps(), this::execute, sessionRegistry,
                                this::onClientAuthenticated);
                        sessions.add(session);
                        new Thread(() -> {
                            try {
                                session.run();
                            } finally {
                                sessions.remove(session);
                                activeConnections.decrementAndGet();
                                updateKeepAliveSchedule();
                            }
                        }, "agent-session").start();
                    } catch (Exception e) {
                        activeConnections.decrementAndGet();
                        updateKeepAliveSchedule();
                        try { socket.close(); } catch (Exception ignored) { }
                    }
                }
            } catch (Exception e) {
                if (running) {
                    running = false;
                    Log.e(TAG, "server error: " + e, e);
                }
            }
        }, "agent-accept");
        acceptThread.start();
    }

    /** hello 里的 caps：只保留有开关意义的能力位和版本元信息。 */
    private String buildCaps() {
        int versionCode = 0;
        String versionName = "";
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            versionCode = Build.VERSION.SDK_INT >= 28
                    ? (int) info.getLongVersionCode() : info.versionCode;
            versionName = info.versionName == null ? "" : info.versionName;
        } catch (Exception ignored) {
        }
        try {
            JSONObject caps = new JSONObject();
            for (String flag : AgentFeatureFlags.FLAGS) {
                caps.put(flag, 1);
            }
            return caps
                    .put("versionCode", versionCode)
                    .put("sdk", Build.VERSION.SDK_INT)
                    .put("versionName", versionName)
                    .put("model", Build.MODEL)
                    .toString();
        } catch (Exception e) {
            return "{\"versionCode\":0}";
        }
    }

    /**
     * 背光变化用 ContentObserver 推事件；音量没有公开观察者，用 200ms 轮询。
     * 音量轮询仅在有订阅者时读取设备状态。
     */
    private void startStateObservers() {
        if (stateThread != null) return;
        stateThread = new HandlerThread("agent-state");
        stateThread.start();
        stateHandler = new Handler(stateThread.getLooper());
        backlightObserver = new ContentObserver(stateHandler) {
            @Override
            public void onChange(boolean selfChange) {
                onBacklightSettingsChanged();
            }

            @Override
            public void onChange(boolean selfChange, android.net.Uri uri) {
                onBacklightSettingsChanged();
            }
        };
        try {
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor("picture_backlight"), false, backlightObserver);
            getContentResolver().registerContentObserver(
                    Settings.Global.getUriFor("xiaomi_picture_backlight"), false, backlightObserver);
        } catch (Throwable e) {
            Log.w(TAG, "backlight observer failed: " + e);
        }
    }

    private void onBacklightSettingsChanged() {
        // ramp 期间 60Hz 写 Settings，不能每帧推事件；结束时会主动广播最终值。
        if (backlightRampActive) return;
        // Agent 自己刚写完时，避免 observer 和主动广播重复。
        if (System.currentTimeMillis() - lastAgentBacklightWriteAt < 300) return;
        if (stateHandler == null) return;
        stateHandler.removeCallbacks(backlightEventRunnable);
        stateHandler.postDelayed(backlightEventRunnable, 60);
    }

    private void scheduleBacklightEvent(String source) {
        if (stateHandler == null) return;
        Runnable runnable = "agent".equals(source)
                ? agentBacklightEventRunnable : backlightEventRunnable;
        stateHandler.removeCallbacks(runnable);
        stateHandler.postDelayed(runnable, 30);
    }

    private void startVolumePolling() {
        if (volumePollThread != null && volumePollThread.isAlive()) return;
        volumePollThread = new Thread(() -> {
            while (running) {
                try {
                    if (StateSubscriptionSpec.shouldPoll(
                            hasSubscribers("volume"), hasSubscribers("muted"))) {
                        int changedVolume = -1;
                        boolean changedMuted = false;
                        int changedLastNonZero = -1;
                        boolean changed;
                        synchronized (volumeStateLock) {
                            int volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                            boolean muted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
                            lastNonZeroVolume = UnmuteRestore.onPolledVolume(
                                    volume, muted, lastNonZeroVolume);
                            changed = volume != lastVolume || muted != lastMuted;
                            if (changed) {
                                lastVolume = volume;
                                lastMuted = muted;
                                changedVolume = volume;
                                changedMuted = muted;
                                changedLastNonZero = lastNonZeroVolume;
                            }
                        }
                        if (changed) {
                            broadcastState("device", true, false,
                                    changedVolume, changedMuted, changedLastNonZero);
                        }
                    }
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable e) {
                    Log.w(TAG, "volume poll failed: " + e);
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }
        }, "agent-volume-poll");
        volumePollThread.setDaemon(true);
        volumePollThread.start();
    }

    private boolean hasSubscribers(String key) {
        for (AgentSession session : sessions) {
            if (session.isAuthenticated() && session.wants(key)) return true;
        }
        return false;
    }

    /** 把当前状态推给所有已鉴权、且订阅了对应 key 的会话。 */
    private void broadcastState(String source, boolean includeVolume, boolean includeBacklight) {
        VolumeSnapshot snapshot = VolumeSnapshot.EMPTY;
        if (includeVolume) {
            synchronized (volumeStateLock) {
                snapshot = readVolumeSnapshotLocked();
            }
        }
        broadcastState(source, includeVolume, includeBacklight,
                snapshot.volume, snapshot.muted, snapshot.lastNonZero);
    }

    /** 使用调用方在锁内捕获的音量快照广播，网络 I/O 在锁外执行。 */
    private void broadcastState(String source, boolean includeVolume, boolean includeBacklight,
                                int volume, boolean muted, int lastNonZero) {
        int backlight = includeBacklight ? readBacklight() : -1;
        long seq = eventSeq.incrementAndGet();
        long ts = System.currentTimeMillis();
        String effectiveSource = source;
        if (includeBacklight && "device".equals(source)
                && ts - lastAgentBacklightWriteAt < 300) {
            effectiveSource = "agent";
        }
        for (AgentSession session : sessions) {
            if (!session.isAuthenticated()) continue;
            boolean sendVolume = StateSubscriptionSpec.shouldSendVolume(
                    includeVolume, session.wants("volume"));
            boolean sendMuted = StateSubscriptionSpec.shouldSendMuted(
                    includeVolume, session.wants("volume"), session.wants("muted"));
            boolean sendBacklight = includeBacklight && session.wants("backlight");
            if (!sendVolume && !sendMuted && !sendBacklight) continue;
            try {
                JSONObject values = new JSONObject();
                if (sendVolume) {
                    values.put("volume", volume);
                    values.put("muted", muted);
                    int reportedLastNonZero = UnmuteRestore.reportedLastNonZero(lastNonZero);
                    if (reportedLastNonZero > 0) {
                        values.put("lastNonZeroVolume", reportedLastNonZero);
                    }
                } else if (sendMuted) {
                    values.put("muted", muted);
                }
                if (sendBacklight) {
                    values.put("backlight", backlight);
                }
                JSONObject body = new JSONObject()
                        .put("seq", seq)
                        .put("ts", ts)
                        .put("source", effectiveSource)
                        .put("values", values);
                session.sendEvent("state", body.toString());
            } catch (Exception ignored) {
            }
        }
    }

    /** 订阅成功后立刻给这个会话一份当前快照，重连后不用等下一次变化。 */
    private String stateEvent(AgentSession session, String source) {
        try {
            JSONObject values = new JSONObject();
            boolean wantsVolume = StateSubscriptionSpec.shouldSendVolume(
                    true, session.wants("volume"));
            boolean wantsMuted = StateSubscriptionSpec.shouldSendMuted(
                    true, session.wants("volume"), session.wants("muted"));
            if (wantsVolume || wantsMuted) {
                VolumeSnapshot snapshot;
                synchronized (volumeStateLock) {
                    snapshot = readVolumeSnapshotLocked();
                }
                if (wantsVolume) {
                    values.put("volume", snapshot.volume);
                }
                values.put("muted", snapshot.muted);
                if (wantsVolume) {
                    int reportedLastNonZero = UnmuteRestore.reportedLastNonZero(
                            snapshot.lastNonZero);
                    if (reportedLastNonZero > 0) {
                        values.put("lastNonZeroVolume", reportedLastNonZero);
                    }
                }
            }
            if (session.wants("backlight")) {
                values.put("backlight", readBacklight());
            }
            return new JSONObject()
                    .put("seq", eventSeq.incrementAndGet())
                    .put("ts", System.currentTimeMillis())
                    .put("source", source)
                    .put("values", values)
                    .toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** AgentSession 的命令入口：返回业务体 JSON 文本，异常交给会话层转成错误帧。 */
    private String execute(String cmd, String paramsJson, AgentSession session) throws Exception {
        JSONObject req = paramsJson.isEmpty() ? new JSONObject() : new JSONObject(paramsJson);
        if ("subscribe".equals(cmd)) return subscribe(req, session).toString();
        if ("unsubscribe".equals(cmd)) {
            session.subscriptions().clear();
            return new JSONObject().put("subscribed", new JSONArray()).toString();
        }
        long started = System.currentTimeMillis();
        try {
            JSONObject body = dispatch(cmd, req);
            Log.i(TAG, cmd + " done in " + (System.currentTimeMillis() - started) + "ms");
            return body.toString();
        } catch (SecurityException e) {
            Log.i(TAG, cmd + " failed in " + (System.currentTimeMillis() - started) + "ms");
            throw new IllegalArgumentException("security: " + e.getMessage());
        } catch (Throwable e) {
            Log.i(TAG, cmd + " failed in " + (System.currentTimeMillis() - started) + "ms");
            throw e;
        }
    }

    private JSONObject subscribe(JSONObject req, AgentSession session) throws Exception {
        JSONArray keys = req.optJSONArray("keys");
        Set<String> subs = session.subscriptions();
        subs.clear();
        if (keys == null) {
            subs.add("volume");
            subs.add("backlight");
        } else {
            for (int i = 0; i < keys.length(); i++) {
                String key = keys.optString(i, "");
                if ("volume".equals(key) || "muted".equals(key)
                        || "backlight".equals(key) || "state".equals(key)
                        || "all".equals(key)) {
                    subs.add(key);
                }
            }
        }
        String snapshot = stateEvent(session, "snapshot");
        if (snapshot != null) session.sendEvent("state", snapshot);
        return new JSONObject().put("subscribed", new JSONArray(subs));
    }

    // MARK: - 只读 UDP 发现响应

    private void startLanDiscovery() {
        if (discoveryThread != null && discoveryThread.isAlive()) return;
        discoveryRunning = true;
        discoveryThread = daemon(() -> {
            DatagramSocket socket = null;
            try {
                socket = new DatagramSocket(null);
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(PORT));
                discoverySocket = socket;
                Log.i(TAG, "lan discovery listening on udp:" + PORT);
                byte[] buffer = new byte[LanDiscoverySpec.MAX_PACKET_BYTES + 1];
                while (discoveryRunning) {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(packet);
                    } catch (Throwable t) {
                        if (!discoveryRunning) break;
                        continue;
                    }
                    if (packet.getLength() > LanDiscoverySpec.MAX_PACKET_BYTES) {
                        continue;
                    }
                    String payload = new String(packet.getData(), packet.getOffset(),
                            packet.getLength(), StandardCharsets.UTF_8);
                    LanDiscoverySpec.Request request = LanDiscoverySpec.parseRequest(payload);
                    if (request == null) continue;
                    boolean paired = tokenStore != null && tokenStore.isPaired();
                    String localDeviceId = null;
                    try {
                        if (paired && deviceIdentity != null) {
                            localDeviceId = deviceIdentity.getOrCreate();
                        }
                    } catch (Throwable t) {
                        continue;
                    }
                    if (!LanDiscoverySpec.shouldReply(paired, localDeviceId, request)) continue;
                    try {
                        byte[] response = LanDiscoverySpec.responseJson(
                                localDeviceId, PORT).getBytes(StandardCharsets.UTF_8);
                        socket.send(new DatagramPacket(response, response.length,
                                packet.getSocketAddress()));
                    } catch (Throwable t) {
                        Log.d(TAG, "lan discovery reply failed: " + t.getClass().getSimpleName());
                    }
                }
            } catch (Throwable t) {
                if (discoveryRunning) {
                    Log.w(TAG, "lan discovery failed: " + t.getClass().getSimpleName());
                }
            } finally {
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (discoverySocket == socket) discoverySocket = null;
            }
        }, "agent-lan-discovery");
        discoveryThread.start();
    }

    private void shutdownLanDiscovery() {
        discoveryRunning = false;
        DatagramSocket socket = discoverySocket;
        discoverySocket = null;
        if (socket != null) {
            try {
                socket.close();
            } catch (Throwable ignored) {
            }
        }
        Thread thread = discoveryThread;
        discoveryThread = null;
        if (thread != null) {
            thread.interrupt();
        }
    }

    // MARK: - 亮屏空闲期定向反向 UDP 探测

    private void initLanKeepAlive() {
        keepAlivePrefs = getSharedPreferences(KEEPALIVE_PREFS, MODE_PRIVATE);
        synchronized (keepAliveLock) {
            recentClientIps = LanKeepAliveSpec.parseStored(
                    keepAlivePrefs.getString(KEY_RECENT_CLIENT_IPS, ""));
        }
        keepAliveExecutor = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "agent-lan-keepalive");
                thread.setDaemon(true);
                return thread;
            }
        });
        // 先注册广播再读取初始屏幕状态，避免两者之间发生的熄屏事件被遗漏。
        registerScreenReceiver();
        PowerManager power = getSystemService(PowerManager.class);
        screenOn = power == null || power.isInteractive();
        updateKeepAliveSchedule();
    }

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) return;
        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent == null ? null : intent.getAction();
                if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    handleScreenInteractiveChanged(true, true);
                } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    handleScreenInteractiveChanged(false, false);
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, filter);
            }
            screenReceiverRegistered = true;
        } catch (Throwable t) {
            screenReceiverRegistered = false;
            screenReceiver = null;
            Log.w(TAG, "register screen receiver failed: " + t.getClass().getSimpleName());
        }
    }

    private void handleScreenInteractiveChanged(boolean nowOn, boolean sendImmediately) {
        boolean sendNow;
        synchronized (keepAliveLock) {
            screenOn = nowOn;
            if (!nowOn) {
                cancelKeepAliveFutureLocked();
                sendNow = false;
            } else {
                sendNow = sendImmediately && canProbeLocked();
            }
        }
        if (nowOn) {
            updateKeepAliveSchedule();
            if (sendNow) submitProbeRound();
        }
    }

    private void updateKeepAliveSchedule() {
        synchronized (keepAliveLock) {
            if (!canProbeLocked()) {
                cancelKeepAliveFutureLocked();
                return;
            }
            if (keepAliveExecutor == null || keepAliveExecutor.isShutdown()) return;
            if (keepAliveFuture != null && !keepAliveFuture.isCancelled() && !keepAliveFuture.isDone()) {
                return;
            }
            try {
                keepAliveFuture = keepAliveExecutor.scheduleWithFixedDelay(
                        this::runProbeRoundIfEligible,
                        LanKeepAliveSpec.PROBE_INTERVAL_MS,
                        LanKeepAliveSpec.PROBE_INTERVAL_MS,
                        TimeUnit.MILLISECONDS);
            } catch (Throwable t) {
                keepAliveFuture = null;
            }
        }
    }

    private void cancelKeepAliveFutureLocked() {
        if (keepAliveFuture != null) {
            keepAliveFuture.cancel(false);
            keepAliveFuture = null;
        }
    }

    /** 调用方必须持有 keepAliveLock。 */
    private boolean canProbeLocked() {
        return LanKeepAliveSpec.shouldProbe(
                screenOn, activeConnections.get(), recentClientIps.size());
    }

    private void submitProbeRound() {
        ScheduledExecutorService executor;
        synchronized (keepAliveLock) {
            executor = keepAliveExecutor;
        }
        if (executor == null || executor.isShutdown()) return;
        try {
            executor.execute(this::runProbeRoundIfEligible);
        } catch (Throwable ignored) {
        }
    }

    private void runProbeRoundIfEligible() {
        List<String> targets;
        synchronized (keepAliveLock) {
            if (!canProbeLocked()) {
                return;
            }
            targets = new ArrayList<>(recentClientIps);
        }
        for (String ip : targets) {
            if (!screenOn || activeConnections.get() != 0) {
                return;
            }
            sendKeepAliveProbe(ip);
        }
    }

    private void sendKeepAliveProbe(String ip) {
        try (DatagramSocket socket = new DatagramSocket()) {
            byte[] payload = new byte[]{1};
            socket.send(new DatagramPacket(payload, payload.length,
                    InetAddress.getByName(ip), LanKeepAliveSpec.PROBE_PORT));
        } catch (Throwable t) {
            long now = SystemClock.elapsedRealtime();
            long last = lastKeepAliveErrorLogMs.get();
            if (now - last >= LanKeepAliveSpec.ERROR_LOG_MIN_INTERVAL_MS
                    && lastKeepAliveErrorLogMs.compareAndSet(last, now)) {
                Log.d(TAG, "lan keepalive probe failed ip=" + ip
                        + " err=" + t.getClass().getSimpleName());
            }
        }
    }

    private void onClientAuthenticated(String remoteAddress) {
        String ip = LanKeepAliveSpec.normalizeIpv4(remoteAddress);
        if (ip == null) return;
        synchronized (keepAliveLock) {
            recentClientIps = LanKeepAliveSpec.recordRecentClient(recentClientIps, ip);
            if (keepAlivePrefs != null) {
                keepAlivePrefs.edit()
                        .putString(KEY_RECENT_CLIENT_IPS, LanKeepAliveSpec.encode(recentClientIps))
                        .apply();
            }
        }
    }

    private void shutdownLanKeepAlive() {
        if (screenReceiverRegistered && screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Throwable ignored) {
            }
        }
        screenReceiverRegistered = false;
        screenReceiver = null;
        ScheduledExecutorService executor;
        synchronized (keepAliveLock) {
            cancelKeepAliveFutureLocked();
            executor = keepAliveExecutor;
            keepAliveExecutor = null;
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    /** 返回命令业务体，异常由 {@link AgentSession} 转成错误响应。 */
    private JSONObject dispatch(String cmd, JSONObject req) throws Exception {
        Log.i(TAG, "cmd " + cmd);
        switch (cmd) {
            case "ping":
                return new JSONObject().put("pong", System.currentTimeMillis());
            case "state":
                return state(req);
            case "volume.set": {
                VolumeSnapshot snapshot;
                synchronized (volumeStateLock) {
                    if (req.optBoolean("unmute", false)) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                    }
                    int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int value = Math.max(0, Math.min(max, req.getInt("value")));
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0);
                    lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                    lastNonZeroVolume = UnmuteRestore.afterExplicitVolumeSet(value, lastVolume);
                    lastMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
                    snapshot = readVolumeSnapshotLocked();
                }
                broadcastState("agent", true, false,
                        snapshot.volume, snapshot.muted, snapshot.lastNonZero);
                return state(null);
            }
            case "volume.mute": {
                boolean muted = req.getBoolean("muted");
                VolumeSnapshot snapshot;
                synchronized (volumeStateLock) {
                    if (muted) {
                        int currentVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                        boolean currentlyMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
                        lastNonZeroVolume = UnmuteRestore.beforeMute(
                                currentlyMuted, currentVolume, lastNonZeroVolume);
                    }
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                            muted ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
                    if (!muted) {
                        // 固件/Android AudioManager 在解除静音后异步恢复音量：
                        // 这里短轮询直到拿到真实音量，再在首包返回中带上恢复后的值。
                        try {
                            UnmuteRestore.awaitRestored(
                                    () -> audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                                    () -> audio.isStreamMute(AudioManager.STREAM_MUSIC),
                                    lastNonZeroVolume > 0,
                                    Thread::sleep);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    lastVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                    lastMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC);
                    lastNonZeroVolume = UnmuteRestore.onPolledVolume(
                            lastVolume, lastMuted, lastNonZeroVolume);
                    snapshot = readVolumeSnapshotLocked();
                }
                broadcastState("agent", true, false,
                        snapshot.volume, snapshot.muted, snapshot.lastNonZero);
                return state(null);
            }
            case "backlight.set": {
                int value = clampBacklight(req.getInt("value"));
                rampGate.begin(() -> {
                    lastAgentBacklightWriteAt = System.currentTimeMillis();
                    backlightRampActive = false;
                    putBacklight(value);
                    scheduleBacklightEvent("agent");
                });
                return new JSONObject().put("backlight", value);
            }
            case "backlight.ramp": {
                int value = clampBacklight(req.getInt("value"));
                int durationMs = Math.max(0, Math.min(2000, req.optInt("durationMs", 220)));
                int from = readBacklight();
                startBacklightRamp(value, durationMs);
                return new JSONObject()
                        .put("from", from)
                        .put("to", value)
                        .put("durationMs", durationMs);
            }
            case "setting.get": {
                String key = req.getString("key");
                return new JSONObject()
                        .put("key", key)
                        .put("value", settingsGet(req.optString("ns", "global"), key));
            }
            case "setting.getBatch": {
                JSONArray keys = req.optJSONArray("keys");
                JSONObject values = new JSONObject();
                String namespace = req.optString("ns", "global");
                if (keys != null) {
                    for (int i = 0; i < keys.length(); i++) {
                        String key = keys.optString(i, "");
                        if (!key.isEmpty()) {
                            values.put(key, settingsGet(namespace, key));
                        }
                    }
                }
                return new JSONObject().put("values", values);
            }
            case "setting.set": {
                String key = req.getString("key");
                String value = req.get("value").toString();
                String namespace = req.optString("ns", "global");
                if ("system".equals(namespace)) {
                    Settings.System.putString(getContentResolver(), key, value);
                } else if ("global".equals(namespace)) {
                    Settings.Global.putString(getContentResolver(), key, value);
                } else {
                    throw new IllegalArgumentException("bad settings namespace: " + namespace);
                }
                return new JSONObject().put("key", key).put("value", value);
            }
            case "soundEffectGet": {
                JSONObject response = daemonRequest(
                        new JSONObject().put("op", "soundEffectGet"),
                        MtkDaemonRequestSpec.SOUND_GET_TIMEOUT_MS);
                response.remove("ok");
                response.put("outputDevice", Settings.Global.getInt(
                        getContentResolver(), SoundEffectSpec.OUTPUT_DEVICE_SETTING, 0));
                return response;
            }
            case "soundEffectSet": {
                JSONObject request = new JSONObject().put("op", "soundEffectSet");
                for (String key : new String[]{
                        "modeId", "dapSurround", "dapDialogueEnhance", "dapBassEnhance",
                        "eqLevels", "outputDevice", "resetCustom"}) {
                    if (req.has(key)) request.put(key, req.get(key));
                }
                JSONObject response = daemonRequest(request, MtkDaemonRequestSpec.SOUND_SET_TIMEOUT_MS);
                JSONObject state = response.optJSONObject("state");
                if (state == null) {
                    throw new IllegalStateException("sound effect state missing");
                }

                // 细节编辑一律落到自定义预设；Settings 只是 OSD 镜像。
                boolean detailEdited = req.has("dapSurround")
                        || req.has("dapDialogueEnhance") || req.has("dapBassEnhance")
                        || req.has("eqLevels") || req.optBoolean("resetCustom", false);
                if (detailEdited) {
                    Settings.Global.putString(getContentResolver(),
                            SoundEffectSpec.MISOUND_STYLE_SETTING,
                            String.valueOf(SoundEffectSpec.CUSTOM_MODE_ID));
                } else if (req.has("modeId")) {
                    Settings.Global.putString(getContentResolver(),
                            SoundEffectSpec.MISOUND_STYLE_SETTING,
                            String.valueOf(req.getInt("modeId")));
                }
                if (req.has("outputDevice")) {
                    int device = req.getInt("outputDevice");
                    JSONObject manager = SoundManagerBridge.setOutputDevice(device);
                    if (!manager.optBoolean("soundManager", false)) {
                        // 侧车以 system uid 运行，具备 MODIFY_AUDIO_ROUTING 权限。
                        Object daemonResult = response.opt("soundManager");
                        if (daemonResult instanceof JSONObject) {
                            manager = (JSONObject) daemonResult;
                        }
                    }
                    state.put("soundManager", manager);
                    Settings.Global.putInt(getContentResolver(),
                            SoundEffectSpec.OUTPUT_DEVICE_SETTING, device);
                }
                state.put("outputDevice", Settings.Global.getInt(
                        getContentResolver(), SoundEffectSpec.OUTPUT_DEVICE_SETTING, 0));
                return state;
            }
            case "usbCSet": {
                JSONObject request = new JSONObject().put("op", "usbCSet");
                boolean hasType = UsbCSpec.hasValue(
                        req.has("usbCType"), req.isNull("usbCType"));
                boolean hasPower = UsbCSpec.hasValue(
                        req.has("usbPowerSupply"), req.isNull("usbPowerSupply"));
                if (hasType) request.put("usbCType", req.getInt("usbCType"));
                if (hasPower) request.put("usbPowerSupply", req.getInt("usbPowerSupply"));
                JSONObject response = daemonRequest(request, MtkDaemonRequestSpec.USB_C_TIMEOUT_MS);
                // HAL 与 Settings.System 镜像都由 sidecar 完成并回读校验。
                response.remove("ok");
                return response;
            }
            case "jni.get": {
                String key = req.getString("key");
                String mode = req.optString("mode", "binder");
                TvServiceJni.Result result = tvServiceJni.get(key, mode);
                return new JSONObject()
                        .put("key", key)
                        .put("value", result.raw)
                        .put("via", result.via)
                        .put("transact", result.transact)
                        .put("note", result.note);
            }
            case "jni.set": {
                String key = req.getString("key");
                int value = req.getInt("value");
                int update = req.optInt("upd", JniWriteWhitelist.DEFAULT_UPDATE);
                String mode = req.optString("mode", "binder");
                TvServiceJni.Result result = tvServiceJni.set(key, value, update, mode);
                return new JSONObject()
                        .put("key", key)
                        .put("value", value)
                        .put("upd", update)
                        .put("raw", result.raw)
                        .put("via", result.via)
                        .put("transact", result.transact)
                        .put("note", result.note);
            }
            case "jni.colorGains": {
                int red = req.getInt("red");
                int green = req.getInt("green");
                int blue = req.getInt("blue");
                String mode = req.optString("mode", "binder");
                TvServiceJni.Result result = tvServiceJni.setColorGains(red, green, blue, mode);
                return new JSONObject()
                        .put("red", red)
                        .put("green", green)
                        .put("blue", blue)
                        .put("raw", result.raw)
                        .put("via", result.via)
                        .put("transact", result.transact)
                        .put("note", result.note);
            }
            case "jni.hdrToneMapping": {
                int value = req.getInt("value");
                int update = req.optInt("upd", JniWriteWhitelist.DEFAULT_UPDATE);
                String mode = req.optString("mode", "binder");
                TvServiceJni.Result result = tvServiceJni.setHdrToneMapping(value, update, mode);
                return new JSONObject()
                        .put("value", value)
                        .put("upd", update)
                        .put("raw", result.raw)
                        .put("via", result.via)
                        .put("transact", result.transact)
                        .put("note", result.note);
            }
            case "light.set": {
                String mode = req.optString("mode", "");
                int illumination = Math.max(0, Math.min(14, req.optInt("illumination", 9)));
                int colorTemp = Math.max(0, Math.min(2, req.optInt("colorTemp", 1)));
                int colorValue = Math.max(0, Math.min(4, req.optInt("colorValue", 0)));
                com.silencelee.agent.mtk.ColorfulLedSpec.resolve(
                        mode, illumination, colorTemp, colorValue);
                JSONObject response = daemonRequest(new JSONObject()
                        .put("op", "colorfulLed")
                        .put("mode", mode)
                        .put("illumination", illumination)
                        .put("colorTemp", colorTemp)
                        .put("colorValue", colorValue),
                        MtkDaemonRequestSpec.LIGHT_TIMEOUT_MS);
                return new JSONObject()
                        .put("mode", mode)
                        .put("raw", response.optString("raw", ""))
                        .put("via", "daemon")
                        .put("transact", true)
                        .put("note", "");
            }
            case "pq.refresh": {
                String mode = req.optString("mode", "binder");
                TvServiceJni.Result result = tvServiceJni.refreshPq(mode);
                return new JSONObject()
                        .put("via", result.via)
                        .put("transact", result.transact)
                        .put("note", result.note);
            }
            case FrontSightRefreshSpec.COMMAND: {
                // 目标固定，不接受 action/package/extra：仅让 tvplayer 重读 front_sight_index
                // 并刷新准星悬浮层，不触碰画面模式。
                Intent frontSight = new Intent(FrontSightRefreshSpec.ACTION);
                frontSight.setPackage(FrontSightRefreshSpec.PACKAGE);
                sendBroadcast(frontSight);
                return new JSONObject().put("ok", true);
            }
            case "video.info": {
                JSONObject response = daemonRequest(
                        new JSONObject().put("op", "videoInfo"),
                        MtkDaemonRequestSpec.VIDEO_INFO_TIMEOUT_MS);
                VideoSignalSpec.Signal signal = VideoSignalSpec.parse(
                        true, response.optString("raw", ""), "");
                return new JSONObject()
                        .put("hdrType", signal.hdrType)
                        .put("isHDR", signal.isHDR)
                        .put("via", "daemon");
            }
            case "jni.batchGet": {
                JSONArray array = req.getJSONArray("keys");
                List<String> keys = new ArrayList<>();
                for (int i = 0; i < array.length(); i++) {
                    keys.add(array.getString(i));
                }
                String mode = req.optString("mode", "binder");
                TvServiceJni.Result result = tvServiceJni.batchGet(keys, mode);
                JSONObject values = new JSONObject();
                if (result.raw != null && !result.raw.isEmpty()) {
                    for (String entry : result.raw.split("\n")) {
                        int eq = entry.indexOf('=');
                        if (eq > 0) {
                            String key = entry.substring(0, eq);
                            if (!"__elapsed_ms".equals(key)) {
                                values.put(key, entry.substring(eq + 1));
                            }
                        }
                    }
                }
                return new JSONObject()
                        .put("values", values)
                        .put("raw", result.raw)
                        .put("via", result.via)
                        .put("transact", result.transact)
                        .put("note", result.note);
            }
            case "power.sleep": {
                Integer requireInputSource = null;
                if (req.has("requireInputSource") && !req.isNull("requireInputSource")) {
                    Object rawRequired = req.opt("requireInputSource");
                    if (rawRequired == null || !(rawRequired instanceof Number)) {
                        Log.i(TAG, "power.sleep skipped: invalid requireInputSource");
                        return new JSONObject().put("ok", true).put("skipped", true);
                    }
                    requireInputSource = ((Number) rawRequired).intValue();
                }
                if (requireInputSource != null) {
                    try {
                        String currentSource = Settings.System.getString(
                                getContentResolver(), PowerSleepSpec.KEY_CURRENT_SOURCE);
                        String castState = Settings.Global.getString(
                                getContentResolver(), PowerSleepSpec.KEY_CAST_STATE);
                        if (PowerSleepSpec.decide(currentSource, castState, requireInputSource)
                                != PowerSleepSpec.Decision.ALLOW) {
                            Log.i(TAG, "power.sleep skipped: currentSource=" + currentSource
                                    + " castState=" + castState
                                    + " require=" + requireInputSource);
                            return new JSONObject().put("ok", true).put("skipped", true);
                        }
                    } catch (Throwable e) {
                        Log.w(TAG, "power.sleep skipped: settings read failed", e);
                        return new JSONObject().put("ok", true).put("skipped", true);
                    }
                }
                long nowElapsed = SystemClock.elapsedRealtime();
                if (!powerSleepCooldown.tryAcquire(nowElapsed)) {
                    Log.i(TAG, "power.sleep cooldown active");
                    return new JSONObject().put("ok", true);
                }
                Log.i(TAG, "power.sleep scheduled requireInputSource=" + requireInputSource);
                // 立即返回 ACK，避免会话侧等待；延迟后在独立 daemon 线程触发 STR。
                Thread powerSleepThread = daemon(() -> {
                    try {
                        Thread.sleep(PowerSleepSpec.SLEEP_DELAY_MS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    try {
                        tvServiceExecutor.transactStrSleep();
                    } catch (Throwable e) {
                        Log.e(TAG, "power.sleep execution failed", e);
                    }
                }, "power-sleep");
                try {
                    powerSleepThread.start();
                } catch (Throwable e) {
                    powerSleepCooldown.reset();
                    Log.e(TAG, "power.sleep thread start failed", e);
                    return new JSONObject().put("ok", true).put("skipped", true);
                }
                return new JSONObject().put("ok", true);
            }
            case "source.switch": {
                int input = req.getInt("input");
                com.silencelee.agent.mtk.SourceSwitchSpec.validateInput(input);
                // 下沉到 system uid 的 MtkDaemon，由 sidecar 反射 ActivityManager 拉起 tvplayer；
                // 超时覆盖 daemon 冷启动 + 执行预算。
                daemonRequest(new JSONObject()
                        .put("op", com.silencelee.agent.mtk.SourceSwitchSpec.OP)
                        .put("input", input),
                        MtkDaemonRequestSpec.SOURCE_SWITCH_TIMEOUT_MS);
                // 切源成功后立即失效桌面态缓存，下一次 state(desktop:true) 重新探测。
                // 原子递增代际并清空命中信息，在途旧探测无法回写新代际。
                desktopCache.updateAndGet(prev -> new DesktopCache(prev.gen + 1, 0L, null));
                return new JSONObject().put("input", input).put("started", true);
            }
            default:
                throw new IllegalArgumentException("unknown cmd: " + cmd);
        }
    }

    private static int clampBacklight(int value) {
        return Math.max(1, Math.min(100, value));
    }

    private int readBacklight() {
        int value = Settings.Global.getInt(getContentResolver(), "picture_backlight", -1);
        if (value < 1 || value > 100) {
            value = currentBacklight >= 1 && currentBacklight <= 100 ? currentBacklight : 50;
        }
        return value;
    }

    /** 副背光键与主键保持同一回读口径：缺失/越界时回退到主键有效值。 */
    private int readMirrorBacklight() {
        int value = Settings.Global.getInt(getContentResolver(), "xiaomi_picture_backlight", -1);
        if (value < 1 || value > 100) {
            value = readBacklight();
        }
        return value;
    }

    /** 音频三字段不可变快照；调用方必须先持有 volumeStateLock。 */
    private static final class VolumeSnapshot {
        static final VolumeSnapshot EMPTY = new VolumeSnapshot(-1, false, -1);

        final int volume;
        final boolean muted;
        final int lastNonZero;

        VolumeSnapshot(int volume, boolean muted, int lastNonZero) {
            this.volume = volume;
            this.muted = muted;
            this.lastNonZero = lastNonZero;
        }
    }

    /** 在 volumeStateLock 内读取音量/静音/静音前音量快照。 */
    private VolumeSnapshot readVolumeSnapshotLocked() {
        return new VolumeSnapshot(
                audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                audio.isStreamMute(AudioManager.STREAM_MUSIC),
                lastNonZeroVolume);
    }

    private void putPrimaryBacklight(int value) {
        int v = clampBacklight(value);
        Settings.Global.putInt(getContentResolver(), "picture_backlight", v);
        currentBacklight = v;
    }

    private void putMirrorBacklight(int value) {
        int v = clampBacklight(value);
        Settings.Global.putInt(getContentResolver(), "xiaomi_picture_backlight", v);
    }

    private void putBacklight(int value) {
        putPrimaryBacklight(value);
        putMirrorBacklight(value);
    }

    /**
     * 在设备本地做柔和缓动渐变，命令本身立即返回。
     * 新目标会通过 generation 取消旧线程，并从当前 Settings 值重新起步；
     * 渐变期仅在整数变化时写主驱动键 picture_backlight，收尾时单次同步副键 xiaomi_picture_backlight。
     */
    private void startBacklightRamp(int targetValue, int durationMs) {
        final int target = clampBacklight(targetValue);
        final int duration = Math.max(0, Math.min(2000, durationMs));
        final int generation = rampGate.begin(() -> {
            backlightRampActive = duration > 0;
            if (duration == 0) {
                lastAgentBacklightWriteAt = System.currentTimeMillis();
                putBacklight(target);
                broadcastState("agent", false, true);
            }
        });
        if (duration == 0) return;
        Thread thread = new Thread(() -> {
            int lastWrittenValue = readBacklight();
            boolean completed = false;
            try {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
                } catch (Throwable ignored) {
                }
                int from = lastWrittenValue;
                if (from == target) {
                    completed = true;
                    return;
                }
                long start = System.nanoTime();
                long durationNs = duration * 1_000_000L;
                long frameNs = 1_000_000_000L / 60L;
                long frame = 0;
                while (rampGate.isCurrent(generation)) {
                    long elapsed = System.nanoTime() - start;
                    double t = Math.min(1.0, (double) elapsed / durationNs);
                    int nextValue = BacklightRampCurve.interpolate(from, target, t);
                    if (nextValue != lastWrittenValue) {
                        if (!rampGate.runIfCurrent(generation, () -> putPrimaryBacklight(nextValue))) return;
                        lastWrittenValue = nextValue;
                    }
                    if (t >= 1.0) {
                        completed = true;
                        return;
                    }
                    frame++;
                    long next = start + frame * frameNs;
                    long sleep = next - System.nanoTime();
                    if (sleep > 0) {
                        LockSupport.parkNanos(sleep);
                    }
                }
            } finally {
                // The check, mirror, flag and timestamp share the same lock as
                // replacement/direct writes; no old generation can finish over a new one.
                final int finalValue = lastWrittenValue;
                final boolean normalCompletion = completed;
                rampGate.runIfCurrent(generation, () -> {
                    if (normalCompletion) putMirrorBacklight(finalValue);
                    lastAgentBacklightWriteAt = System.currentTimeMillis();
                    backlightRampActive = false;
                    broadcastState("agent", false, true);
                });
            }
        }, "backlight-ramp");
        thread.setDaemon(true);
        thread.start();
    }

    private JSONObject state(JSONObject req) throws Exception {
        VolumeSnapshot snapshot;
        int max;
        synchronized (volumeStateLock) {
            snapshot = readVolumeSnapshotLocked();
            max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        }
        int reportedLastNonZero = UnmuteRestore.reportedLastNonZero(snapshot.lastNonZero);
        JSONObject body = new JSONObject()
                .put("volume", snapshot.volume)
                .put("max", max)
                .put("muted", snapshot.muted)
                .put("backlight", readBacklight())
                .put("xiaomi_backlight", readMirrorBacklight());
        if (reportedLastNonZero > 0) {
            body.put("lastNonZeroVolume", reportedLastNonZero);
        }
        // 只有信号源刷新会请求桌面态：dumpsys 需要几百毫秒，不能让音量轮询也承担。
        if (req != null && req.optBoolean("desktop", false)) {
            boolean freshDesktop = DesktopProbeCacheSpec.shouldForceRefresh(
                    true, req.optBoolean("freshDesktop", false));
            DesktopProbe probe = probeDesktop(freshDesktop);
            if (probe.value != null) {
                body.put("desktopActive", probe.value);
            }
            if (probe.error != null) {
                body.put("desktopError", probe.error);
            }
        }
        return body;
    }

    private String settingsGet(String namespace, String key) {
        if ("system".equals(namespace)) {
            return Settings.System.getString(getContentResolver(), key);
        }
        if ("global".equals(namespace)) {
            return Settings.Global.getString(getContentResolver(), key);
        }
        throw new IllegalArgumentException("bad settings namespace: " + namespace);
    }

    /** 所有 Agent → MtkDaemon 请求的唯一底层出口。 */
    private JSONObject mtkDaemonRequest(JSONObject request, long timeoutMs) throws Exception {
        return mtkDaemon.request(request, timeoutMs);
    }

    private JSONObject daemonRequest(JSONObject request, long timeoutMs) throws Exception {
        JSONObject response = mtkDaemonRequest(request, timeoutMs);
        if (!response.optBoolean("ok", false)) {
            String error = response.optString("error", "");
            throw new IllegalStateException(error.isEmpty() ? "device daemon failed" : error);
        }
        if (response.has("transact") && !response.optBoolean("transact", true)) {
            String note = response.optString("note", "");
            if (note.isEmpty()) note = response.optString("error", "");
            throw new IllegalStateException(
                    note.isEmpty() ? "device daemon did not transact" : note);
        }
        return response;
    }

    /** 桌面态探测结果：value 为 null 表示探测失败（区别于明确的「非桌面」）。 */
    private static final class DesktopProbe {
        final Boolean value;
        final String error;

        private DesktopProbe(Boolean value, String error) {
            this.value = value;
            this.error = error;
        }

        static DesktopProbe ok(boolean value) {
            return new DesktopProbe(value, null);
        }

        static DesktopProbe failed(String error) {
            return new DesktopProbe(null, clipDesktopError(error));
        }
    }

    private static String clipDesktopError(String error) {
        if (error == null) return "desktop probe failed";
        String trimmed = error.trim();
        if (trimmed.isEmpty()) return "desktop probe failed";
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200);
    }

    /** 桌面态不可变缓存快照；probe 为 null 表示尚未探测/已失效。 */
    private static final class DesktopCache {
        static final DesktopCache EMPTY = new DesktopCache(0L, 0L, null);

        final long gen;
        final long checkedAt;
        final DesktopProbe probe;

        DesktopCache(long gen, long checkedAt, DesktopProbe probe) {
            this.gen = gen;
            this.checkedAt = checkedAt;
            this.probe = probe;
        }
    }

    /**
     * 探测顶层 Activity 是否桌面（带 2 秒缓存，成功与失败都缓存）。
     *
     * 失败时返回 value=null + error，不再静默回退到陈旧布尔值，Mac 端据此区分
     * 「明确非桌面」与「探测失败」。切源成功会递增代际号，在途旧探测不得回写缓存。
     */
    private DesktopProbe probeDesktop(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        DesktopCache snapshot = desktopCache.get();
        if (DesktopProbeCacheSpec.shouldUseCache(snapshot.checkedAt,
                snapshot.probe != null, now, forceRefresh)) {
            return snapshot.probe;
        }
        long gen = snapshot.gen;
        try {
            JSONObject response = mtkDaemonRequest(
                    new JSONObject().put("op", "desktopActive"),
                    MtkDaemonRequestSpec.DESKTOP_PROBE_TIMEOUT_MS);
            if (!response.optBoolean("ok", false)) {
                String error = response.optString("error", "");
                if (error.isEmpty()) error = "desktop probe failed";
                Log.w(TAG, "desktopActive probe failed: " + error);
                return failedDesktopProbe(error, gen);
            }
            boolean value = response.optBoolean("desktopActive", false);
            DesktopProbe probe = DesktopProbe.ok(value);
            publishDesktopProbe(gen, probe);
            return probe;
        } catch (Throwable t) {
            String error = t.getClass().getSimpleName();
            if (t.getMessage() != null && !t.getMessage().isEmpty()) {
                error += ": " + t.getMessage();
            }
            Log.w(TAG, "desktopActive probe failed: " + error);
            return failedDesktopProbe(error, gen);
        }
    }

    /** 失败也记入 2 秒负缓存，避免 daemon 异常时每次 state(desktop:true) 反复触发数秒重连。 */
    private DesktopProbe failedDesktopProbe(String error, long gen) {
        DesktopProbe probe = DesktopProbe.failed(error);
        // 用失败写入时刻计时，避免探测本身耗时 ≥2s 时负缓存写入即过期。
        publishDesktopProbe(gen, probe);
        return probe;
    }

    /** 仅当缓存代际仍等于探测开始时捕获的代际时才整体写回。 */
    private void publishDesktopProbe(long gen, DesktopProbe probe) {
        while (true) {
            DesktopCache current = desktopCache.get();
            if (current.gen != gen) return;
            DesktopCache updated = new DesktopCache(gen, System.currentTimeMillis(), probe);
            if (desktopCache.compareAndSet(current, updated)) return;
        }
    }
}
