package org.airfiber.phone;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class CallActivity extends PhoneActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable update = this::display;
    private LinearLayout frame;
    private boolean seenCall;
    private boolean keypad;
    private PhoneData contacts;

    @Override protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        frame = screen();
        frame.setGravity(Gravity.CENTER);
        contacts = new PhoneData(this);
        main.postDelayed(() -> {
            VoiceService voice = VoiceService.instance;
            if (!seenCall && (voice == null || !voice.hasCall())) finish();
        }, 5000);
    }

    @Override protected void onStart() {
        super.onStart();
        VoiceService.observers.add(update);
        display();
    }

    @Override protected void onStop() {
        VoiceService.observers.remove(update);
        super.onStop();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        contacts.close();
        super.onDestroy();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        VoiceService voice = VoiceService.instance;
        if (voice != null && voice.isRinging() && (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) voice.silence();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void display() {
        if (isFinishing()) return;
        VoiceService voice = VoiceService.instance;
        frame.removeAllViews();
        if (voice == null || !voice.hasCall()) {
            if (seenCall) finish();
            else frame.addView(text("Starting call…", 22, ink));
            return;
        }
        seenCall = true;
        String name = contacts.displayName(voice.number());
        TextView phase = text(voice.phase(), 16, accent);
        frame.addView(phase);
        space(frame, 12);
        TextView caller = text(name, 38, ink);
        caller.setGravity(Gravity.CENTER);
        frame.addView(caller);
        if (!name.equals(voice.number())) frame.addView(text(voice.number(), 16, secondary));
        space(frame, 28);
        if (voice.isRinging()) {
            LinearLayout controls = row();
            weighted(controls, action("Decline", red, 0xffffffff, voice::endCall));
            weighted(controls, action("Answer", accent, background, voice::answer));
            frame.addView(controls);
            space(frame, 12);
            frame.addView(action("Silence", soft, accent, voice::silence));
            return;
        }
        LinearLayout controls = row();
        weighted(controls, action(voice.microphoneMuted() ? "Unmute" : "Mute", soft, accent,
                () -> voice.setMicrophoneMuted(!voice.microphoneMuted())));
        weighted(controls, action(voice.speakerEnabled() ? "Earpiece" : "Speaker", soft, accent,
                voice::toggleSpeaker));
        weighted(controls, action(keypad ? "Hide keypad" : "Keypad", soft, accent, () -> {
            keypad = !keypad;
            display();
        }));
        frame.addView(controls);
        if (keypad) {
            for (String digits : new String[]{"123", "456", "789", "*0#"}) {
                LinearLayout line = row();
                for (char digit : digits.toCharArray()) {
                    weighted(line, action(String.valueOf(digit), surface, ink, () -> voice.dtmf(digit)));
                }
                frame.addView(line);
            }
        }
        space(frame, 12);
        frame.addView(action("End call", red, 0xffffffff, voice::endCall));
    }
}
