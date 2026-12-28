package org.airfiber.phone;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.app.Service;
import android.content.Intent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.telecom.CallAudioState;
import android.telecom.Connection;
import android.telecom.DisconnectCause;
import android.telecom.TelecomManager;

import org.linphone.core.Account;
import org.linphone.core.AccountParams;
import org.linphone.core.Address;
import org.linphone.core.AuthInfo;
import org.linphone.core.Call;
import org.linphone.core.CallParams;
import org.linphone.core.Core;
import org.linphone.core.CoreListenerStub;
import org.linphone.core.Factory;
import org.linphone.core.Reason;
import org.linphone.core.RegistrationState;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VoiceService extends Service {
    static final String CONNECT = "org.airfiber.phone.CONNECT";
    static final String ANSWER = "org.airfiber.phone.ANSWER";
    static final String END = "org.airfiber.phone.END";
    static final String STOP = "org.airfiber.phone.STOP";
    private static final String SERVICE_CHANNEL = "connection-v1";
    private static final String INCOMING_CHANNEL = "incoming-v1";
    private static final int SERVICE_NOTICE = 21;
    private static final int CALL_NOTICE = 22;
    private static final String SDK_ROOT_CA = "org.linphone.core/share/linphone/rootca.pem";

    static void rememberConnection(Context context, boolean connect) {
        context.getSharedPreferences("voice-connection", MODE_PRIVATE)
                .edit().putBoolean("resume", connect).apply();
    }

    static boolean shouldReconnect(Context context) {
        return context.getSharedPreferences("voice-connection", MODE_PRIVATE)
                .getBoolean("resume", false);
    }

    static VoiceService instance;
    static String status = "Disconnected";
    static final List<Runnable> observers = new CopyOnWriteArrayList<>();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService database = Executors.newSingleThreadExecutor();
    private final Map<Network, LinkProperties> wifiLinks = new LinkedHashMap<>();
    private ConnectivityManager connectivity;
    private NotificationManager notifications;
    private PhoneData data;
    private Core core;
    private SipProfile profile;
    private Account account;
    private AuthInfo auth;
    private Network wifi;
    private String[] dns = {};
    private boolean networkCallbackRegistered;
    private boolean online;
    private long lastRegistrationRetry;
    private boolean registrationFailed;
    private final Runnable checkWifi = new Runnable() {
        @Override public void run() {
            refreshNetwork();
            long now = android.os.SystemClock.elapsedRealtime();
            if (registrationFailed && wifi != null && account != null && call == null
                    && now - lastRegistrationRetry >= 30_000) {
                lastRegistrationRetry = now;
                core.refreshRegisters();
            }
            main.postDelayed(this, 10_000);
        }
    };
    private Ringtone ringtone;

    private Call call;
    private TelecomBridge.Line line;
    private String number = "";
    private boolean incoming;
    private boolean answered;
    private boolean muted;
    private boolean speaker;
    private String phase = "";
    private int callVersion;

    static void signal() {
        for (Runnable observer : observers) observer.run();
    }

    private final ConnectivityManager.NetworkCallback networkCallback =
            new ConnectivityManager.NetworkCallback() {
        @Override
        public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
            wifiLinks.put(network, properties);
            refreshNetwork();
        }

        @Override
        public void onLost(Network network) {
            wifiLinks.remove(network);
            refreshNetwork();
        }
    };

    private final CoreListenerStub listener = new CoreListenerStub() {
        @Override
        public void onAccountRegistrationStateChanged(Core source, Account changed,
                                                      RegistrationState state, String message) {
            if (source != core || account == null || !account.equals(changed) || wifi == null) return;
            online = state == RegistrationState.Ok;
            if (state == RegistrationState.Ok) registrationFailed = false;
            else if (state == RegistrationState.Failed) registrationFailed = true;
            String label = switch (state) {
                case Ok -> "Connected to SIP";
                case Progress, Refreshing -> "Registering on Wi-Fi…";
                case Failed -> "Registration failed. Check the SIP account, proxy and DNS.";
                default -> "Waiting for SIP registration…";
            };
            updateStatus(label);
        }

        @Override
        public void onCallStateChanged(Core source, Call changed, Call.State state, String message) {
            if (source != core) return;
            if (state == Call.State.IncomingReceived) {
                receive(changed);
                return;
            }
            if (call == null || !changed.equals(call)) return;
            switch (state) {
                case Connected, StreamsRunning -> {
                    answered = true;
                    phase = "On call";
                    if (line != null) line.setActive();
                    silence();
                    showOngoing();
                    signal();
                }
                case OutgoingRinging, OutgoingEarlyMedia -> {
                    phase = "Ringing…";
                    signal();
                }
                case Error, End, Released -> completeCall(state == Call.State.Error, null);
                default -> { }
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        data = new PhoneData(this);
        connectivity = getSystemService(ConnectivityManager.class);
        notifications = getSystemService(NotificationManager.class);
        NotificationChannel service = new NotificationChannel(SERVICE_CHANNEL, "SIP connection",
                NotificationManager.IMPORTANCE_LOW);
        notifications.createNotificationChannel(service);
        NotificationChannel calls = new NotificationChannel(INCOMING_CHANNEL, "Incoming calls",
                NotificationManager.IMPORTANCE_HIGH);
        calls.setSound(null, null);
        calls.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        notifications.createNotificationChannel(calls);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (STOP.equals(action)) {
            rememberConnection(this, false);
            endCall();
            stopSelf();
        } else if (intent.getIntExtra("callVersion", -1) == callVersion && ANSWER.equals(action)) {
            answer();
        } else if (intent.getIntExtra("callVersion", -1) == callVersion && END.equals(action)) {
            endCall();
        } else if (CONNECT.equals(action)) {
            begin();
        }
        return START_NOT_STICKY;
    }

    private void begin() {
        if (call != null) return;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(SERVICE_NOTICE, connectionNotice(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                                | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else {
                startForeground(SERVICE_NOTICE, connectionNotice());
            }
        } catch (RuntimeException unavailable) {
            stopWithStatus("Open the app and allow microphone access to connect.");
            return;
        }
        try {
            profile = SipProfile.load(this);
            if (profile == null) {
                stopWithStatus("Set up your SIP account first.");
                return;
            }
            profile.validate();
            TelecomBridge.register(this);
            if (core == null) {
                Factory factory = Factory.instance();
                core = factory.createCoreWithConfig(factory.createConfigFromString(
                        "[net]\nauto_net_state_mon=0\n[sip]\nregister_only_when_network_is_up=1\n"),
                        getApplicationContext());
                core.addListener(listener);
                core.setNativeRingingEnabled(false);
                core.verifyServerCertificates(true);
                core.verifyServerCn(true);
                core.setRing(null);
                core.setAutoIterateEnabled(true);
                core.setNetworkReachable(false);
                if (core.start() != 0) throw new IllegalStateException();
            }
            if (profile.caPem.isEmpty()) {
                core.setRootCaData(null);
            } else {
                try (java.io.InputStream roots = getAssets().open(SDK_ROOT_CA);
                     java.io.BufferedReader reader = new java.io.BufferedReader(
                             new java.io.InputStreamReader(roots, java.nio.charset.StandardCharsets.US_ASCII))) {
                    StringBuilder trust = new StringBuilder();
                    String text;
                    while ((text = reader.readLine()) != null) trust.append(text).append('\n');
                    core.setRootCaData(trust.append(profile.caPem).append('\n').toString());
                }
            }
            online = false;
            if (account != null) core.removeAccount(account);
            if (auth != null) core.removeAuthInfo(auth);
            account = null;
            auth = null;
            if (!networkCallbackRegistered) {
                connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
                        networkCallback, main);
                networkCallbackRegistered = true;
            }
            refreshNetwork();
            main.removeCallbacks(checkWifi);
            main.postDelayed(checkWifi, 10_000);
        } catch (Exception | LinkageError failure) {
            stopWithStatus("Could not start SIP. Check or re-enter your account settings.");
        }
    }

    private void stopWithStatus(String message) {
        updateStatus(message);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void refreshNetwork() {
        if (core == null || profile == null) return;
        Network active = connectivity.getActiveNetwork();
        Network selected = wifiLinks.containsKey(active) ? active
                : wifiLinks.keySet().stream().findFirst().orElse(null);
        if (selected == null) {
            core.setNetworkReachable(false);
            connectivity.bindProcessToNetwork(null);
            wifi = null;
            online = false;
            updateStatus("Waiting for AirFiber Wi-Fi…");
            return;
        }
        String[] servers = switch (profile.dnsMode) {
            case "wifi" -> wifiLinks.get(selected).getDnsServers().stream()
                    .map(InetAddress::getHostAddress).toArray(String[]::new);
            case "custom" -> profile.dns.split("[ ,]+");
            default -> new String[0];
        };
        if (profile.dnsMode.equals("wifi") && servers.length == 0) {
            core.setNetworkReachable(false);
            connectivity.bindProcessToNetwork(null);
            wifi = null;
            online = false;
            updateStatus("Wi-Fi has no DNS addresses. Choose Custom DNS in SIP settings.");
            return;
        }
        boolean changed = !selected.equals(wifi) || !Arrays.equals(dns, servers);
        if (!changed && account != null) return;
        if (!connectivity.bindProcessToNetwork(selected)) {
            core.setNetworkReachable(false);
            wifi = null;
            online = false;
            updateStatus("Could not use the Wi-Fi network. Reconnect to AirFiber.");
            return;
        }
        wifi = selected;
        dns = servers;
        online = false;
        core.setNetworkReachable(false);
        core.setDnsServersApp(servers.length == 0 ? null : servers);
        updateStatus("Registering on Wi-Fi…");
        if (account == null && !configureAccount()) {
            updateStatus("Invalid SIP server, identity or outbound proxy.");
            return;
        }
        core.setNetworkReachable(true);
        lastRegistrationRetry = android.os.SystemClock.elapsedRealtime();
        core.refreshRegisters();
    }

    private boolean configureAccount() {
        Factory factory = Factory.instance();
        Address identity = factory.createAddress("sip:" + profile.user + "@" + profile.domain);
        Address server = factory.createAddress(profile.serverUri(profile.registrar));
        Address route = profile.proxy.isEmpty() ? null
                : factory.createAddress(profile.serverUri(profile.proxy) + ";lr");
        if (identity == null || server == null || (!profile.proxy.isEmpty() && route == null)) return false;

        AccountParams parameters = core.createAccountParams();
        if (parameters.setIdentityAddress(identity) != 0 || parameters.setServerAddress(server) != 0) {
            return false;
        }
        if (route != null && parameters.setRoutesAddresses(new Address[]{route}) != 0) return false;
        if (!profile.instance.isEmpty()) {
            parameters.setContactParameters("+sip.instance=\"<urn:uuid:" + profile.instance + ">\"");
        }
        parameters.setRegisterEnabled(true);
        auth = factory.createAuthInfo(profile.user, profile.login, profile.password, null, null, null);
        if (auth == null) return false;
        core.addAuthInfo(auth);
        account = core.createAccount(parameters);
        if (core.addAccount(account) != 0) {
            core.removeAuthInfo(auth);
            auth = null;
            account = null;
            return false;
        }
        core.setDefaultAccount(account);
        return true;
    }

    boolean isOnline() { return online; }
    String codecs() {
        if (core == null) return "";
        return Arrays.stream(core.getAudioPayloadTypes())
                .filter(org.linphone.core.PayloadType::enabled)
                .map(org.linphone.core.PayloadType::getMimeType)
                .distinct().collect(java.util.stream.Collectors.joining(", "));
    }
    boolean hasCall() { return call != null; }
    boolean isRinging() { return call != null && incoming && !answered && phase.equals("Incoming call"); }
    String number() { return number; }
    String phase() { return phase; }
    boolean microphoneMuted() { return muted; }
    boolean speakerEnabled() { return speaker; }

    static String dialable(String input) {
        String cleaned = input.replaceAll("[\\s().-]", "");
        return cleaned.matches("\\+?[0-9*#]{2,32}") ? cleaned : "";
    }

    void requestCall(String rawNumber) {
        String destination = dialable(rawNumber);
        if (!online || call != null || destination.isEmpty()) return;
        Bundle extras = new Bundle();
        extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, TelecomBridge.handle(this));
        try {
            getSystemService(TelecomManager.class).placeCall(Uri.fromParts("tel", destination, null), extras);
        } catch (RuntimeException denied) {
            updateStatus("Android could not start this call.");
        }
    }

    Connection startCall(String rawNumber) {
        String destination = dialable(rawNumber);
        if (!online || call != null || destination.isEmpty()) return TelecomBridge.failed();
        Address address = Factory.instance().createAddress("sip:"
                + destination.replace("#", "%23") + "@" + profile.domain);
        if (address == null) return TelecomBridge.failed();
        CallParams options = core.createCallParams(null);
        if (options == null) return TelecomBridge.failed();
        options.setVideoEnabled(false);
        Call created = core.inviteAddressWithParams(address, options);
        if (created == null) return TelecomBridge.failed();
        call = created;
        callVersion++;
        number = destination;
        incoming = false;
        phase = "Calling…";
        line = new TelecomBridge.Line(this, Uri.fromParts("tel", number, null));
        line.setDialing();
        showOngoing();
        signal();
        return line;
    }

    private void receive(Call received) {
        Address remote = received.getRemoteAddress();
        String username = remote == null ? null : remote.getUsername();
        String caller = username == null || username.isEmpty() ? "Unknown number" : username;
        if (call != null) {
            received.decline(Reason.Busy);
            return;
        }
        if (data.isBlocked(caller)) {
            received.decline(Reason.Declined);
            logCall(caller, "Blocked");
            return;
        }
        call = received;
        callVersion++;
        number = caller;
        incoming = true;
        phase = "Incoming call";
        Bundle extras = new Bundle();
        if (!dialable(caller).isEmpty()) {
            extras.putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                    Uri.fromParts("tel", caller, null));
        }
        try {
            getSystemService(TelecomManager.class).addNewIncomingCall(TelecomBridge.handle(this), extras);
        } catch (RuntimeException denied) {
            rejectUnshownCall();
        }
    }

    Connection attachIncoming(Uri address) {
        if (!isRinging() || line != null) return TelecomBridge.failed();
        line = new TelecomBridge.Line(this, address);
        line.setRinging();
        return line;
    }

    void rejectUnshownCall() {
        if (isRinging()) endCall();
    }

    void answer() {
        if (!isRinging()) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            updateStatus("Allow microphone access before answering.");
            return;
        }
        CallParams options = core.createCallParams(call);
        if (options == null) return;
        options.setVideoEnabled(false);
        if (call.acceptWithParams(options) == 0) {
            silence();
            if (!answered) phase = "Connecting…";
            showOngoing();
            signal();
        }
    }

    void endCall() {
        if (call == null) return;
        Call ending = call;
        boolean ringing = isRinging();
        completeCall(false, new DisconnectCause(ringing ? DisconnectCause.REJECTED : DisconnectCause.LOCAL));
        if (ringing) ending.decline(Reason.Declined);
        else ending.terminate();
    }

    private void completeCall(boolean error, DisconnectCause requestedCause) {
        logCall(number, incoming ? (answered ? "Incoming" : "Missed") : (error ? "Failed" : "Outgoing"));
        call = null;
        silence();
        if (line != null) {
            line.setDisconnected(requestedCause != null ? requestedCause
                    : new DisconnectCause(error ? DisconnectCause.ERROR
                    : incoming && !answered ? DisconnectCause.MISSED : DisconnectCause.REMOTE));
            line.destroy();
            line = null;
        }
        number = "";
        phase = "";
        incoming = false;
        answered = false;
        speaker = false;
        muted = false;
        if (core != null) core.setMicEnabled(true);
        notifications.cancel(CALL_NOTICE);
        signal();
    }

    private void logCall(String calledNumber, String direction) {
        database.execute(() -> {
            try {
                data.addCall(calledNumber, direction);
                main.post(VoiceService::signal);
            } catch (android.database.sqlite.SQLiteException ignored) {
                main.post(() -> updateStatus("The call finished. Call history could not be saved."));
            }
        });
    }

    void setMicrophoneMuted(boolean value) {
        if (call == null || muted == value) return;
        muted = value;
        core.setMicEnabled(!value);
        signal();
    }

    @SuppressWarnings("deprecation")
    void toggleSpeaker() {
        if (line == null) return;
        speaker = !speaker;
        line.setAudioRoute(speaker ? CallAudioState.ROUTE_SPEAKER : CallAudioState.ROUTE_WIRED_OR_EARPIECE);
        signal();
    }

    void dtmf(char digit) {
        if (call != null && answered && "0123456789*#".indexOf(digit) >= 0) {
            call.sendDtmf(digit);
        }
    }

    void silence() {
        if (ringtone != null) {
            ringtone.stop();
            ringtone = null;
        }
    }

    void showIncoming() {
        if (!isRinging()) return;
        Notification.Builder notice = new Notification.Builder(this, INCOMING_CHANNEL)
                .setSmallIcon(R.drawable.ic_phone)
                .setContentTitle("Incoming AirFiber call")
                .setContentText(data.displayName(number))
                .setContentIntent(callScreen())
                .setCategory(Notification.CATEGORY_CALL)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOngoing(true);
        if (Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent()) {
            notice.setFullScreenIntent(callScreen(), true);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            Person caller = new Person.Builder().setName(data.displayName(number)).build();
            notice.setStyle(Notification.CallStyle.forIncomingCall(caller,
                    command(END, 2), command(ANSWER, 3)));
        } else {
            notice.addAction(new Notification.Action.Builder(0, "Answer", command(ANSWER, 3)).build());
            notice.addAction(new Notification.Action.Builder(0, "Decline", command(END, 2)).build());
        }
        notifications.notify(CALL_NOTICE, notice.build());
        AudioManager audio = getSystemService(AudioManager.class);
        if (audio.getRingerMode() == AudioManager.RINGER_MODE_NORMAL) {
            ringtone = RingtoneManager.getRingtone(this,
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));
            if (ringtone != null) {
                ringtone.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
                ringtone.setLooping(true);
                ringtone.play();
            }
        }
        signal();
    }

    private void showOngoing() {
        Notification.Builder notice = new Notification.Builder(this, SERVICE_CHANNEL)
                .setSmallIcon(R.drawable.ic_phone).setContentTitle("AirFiber call")
                .setContentText(number).setContentIntent(callScreen())
                .setCategory(Notification.CATEGORY_CALL).setOnlyAlertOnce(true).setOngoing(true);
        if (Build.VERSION.SDK_INT >= 31) {
            notice.setStyle(Notification.CallStyle.forOngoingCall(
                    new Person.Builder().setName(data.displayName(number)).build(), command(END, 2)));
        } else {
            notice.addAction(new Notification.Action.Builder(0, "End", command(END, 2)).build());
        }
        notifications.notify(CALL_NOTICE, notice.build());
    }

    private PendingIntent callScreen() {
        return PendingIntent.getActivity(this, 1, new Intent(this, CallActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent command(String action, int requestCode) {
        Intent intent = new Intent(this, VoiceService.class).setAction(action)
                .putExtra("callVersion", callVersion);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification connectionNotice() {
        PendingIntent open = PendingIntent.getActivity(this, 4, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, SERVICE_CHANNEL).setSmallIcon(R.drawable.ic_phone)
                .setContentTitle("AirFiber Phone").setContentText(status)
                .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
                .addAction(new Notification.Action.Builder(0, "Disconnect", command(STOP, 5)).build())
                .build();
    }

    void updateStatus(String message) {
        status = message;
        notifications.notify(SERVICE_NOTICE, connectionNotice());
        signal();
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(checkWifi);
        silence();
        if (networkCallbackRegistered) connectivity.unregisterNetworkCallback(networkCallback);
        if (call != null) completeCall(false, null);
        if (core != null) {
            core.removeListener(listener);
            core.stop();
            core = null;
        }
        connectivity.bindProcessToNetwork(null);
        database.execute(data::close);
        database.shutdown();
        notifications.cancel(CALL_NOTICE);
        notifications.cancel(SERVICE_NOTICE);
        instance = null;
        if (online) status = "Disconnected";
        signal();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
