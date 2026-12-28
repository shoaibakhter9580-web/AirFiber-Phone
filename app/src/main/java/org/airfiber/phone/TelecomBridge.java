package org.airfiber.phone;

import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.telecom.CallAudioState;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;

public final class TelecomBridge extends ConnectionService {
    static PhoneAccountHandle handle(Context context) {
        return new PhoneAccountHandle(new ComponentName(context, TelecomBridge.class), "airfiber-sip");
    }

    static void register(Context context) {
        TelecomManager telecom = context.getSystemService(TelecomManager.class);
        telecom.registerPhoneAccount(PhoneAccount.builder(handle(context), "AirFiber Phone")
                .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                .build());
    }

    @Override
    public Connection onCreateIncomingConnection(PhoneAccountHandle account, ConnectionRequest request) {
        VoiceService voice = VoiceService.instance;
        return voice == null ? failed() : voice.attachIncoming(request.getAddress());
    }

    @Override
    public void onCreateIncomingConnectionFailed(PhoneAccountHandle account, ConnectionRequest request) {
        VoiceService voice = VoiceService.instance;
        if (voice != null) voice.rejectUnshownCall();
    }

    @Override
    public Connection onCreateOutgoingConnection(PhoneAccountHandle account, ConnectionRequest request) {
        VoiceService voice = VoiceService.instance;
        if (voice == null || request.getAddress() == null) return failed();
        return voice.startCall(request.getAddress().getSchemeSpecificPart());
    }

    @Override
    public void onCreateOutgoingConnectionFailed(PhoneAccountHandle account, ConnectionRequest request) {
        VoiceService voice = VoiceService.instance;
        if (voice != null) voice.updateStatus("Android could not start this call.");
    }

    static Connection failed() {
        return Connection.createFailedConnection(new DisconnectCause(DisconnectCause.ERROR));
    }

    static final class Line extends Connection {
        final VoiceService voice;

        Line(VoiceService voice, Uri address) {
            this.voice = voice;
            setConnectionProperties(PROPERTY_SELF_MANAGED);
            setConnectionCapabilities(CAPABILITY_MUTE);
            setAudioModeIsVoip(true);
            if (address != null) setAddress(address, TelecomManager.PRESENTATION_ALLOWED);
        }

        @Override public void onShowIncomingCallUi() { voice.showIncoming(); }
        @Override public void onAnswer() { voice.answer(); }
        @Override public void onAnswer(int videoState) { voice.answer(); }
        @Override public void onReject() { voice.endCall(); }
        @Override public void onAbort() { voice.endCall(); }
        @Override public void onDisconnect() { voice.endCall(); }
        @Override public void onSilence() { voice.silence(); }
        @Override public void onPlayDtmfTone(char digit) { voice.dtmf(digit); }
        @Override public void onCallAudioStateChanged(CallAudioState state) {
            voice.setMicrophoneMuted(state.isMuted());
        }
    }
}
