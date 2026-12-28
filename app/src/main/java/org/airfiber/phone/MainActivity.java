package org.airfiber.phone;

import android.Manifest;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;

import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.provider.CallLog;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.BaseAdapter;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends PhoneActivity {
    private enum Page { HOME, CONTACTS, KEYPAD }
    private enum Filter { ALL, MISSED, CONTACTS, BLOCKED }

    private PhoneData data;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private List<PhoneData.Contact> contacts = java.util.Collections.emptyList();
    private List<PhoneData.Entry> history = java.util.Collections.emptyList();
    private List<PhoneData.Contact> visibleContacts = java.util.Collections.emptyList();
    private final Runnable reload = this::loadData;
    private final Runnable voiceChanged = () -> {
        updateStatus();
        scheduleReload();
    };
    private final ContentObserver contactObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { scheduleReload(); }
    };
    private boolean observing;
    private boolean pickingFavorite;
    private boolean favoritesExpanded = true;
    private boolean monitoring;
    private Page page = Page.HOME;
    private Filter filter = Filter.ALL;
    private String number = "";
    private TextView statusText;
    private TextView callBadge;
    private LinearLayout root;
    private LinearLayout body;
    private LinearLayout nav;
    private EditText search;
    private LinearLayout searchBar;
    private EditText dialField;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        data = new PhoneData(this);
        if (state != null) {
            page = Page.valueOf(state.getString("page", "HOME"));
            filter = Filter.valueOf(state.getString("filter", "ALL"));
            number = state.getString("number", "");
            favoritesExpanded = state.getBoolean("favorites", true);
        }
        root = screen();
        LinearLayout account = row();
        account.setPadding(dp(4), dp(6), 0, dp(6));
        LinearLayout lineInfo = column();
        TextView title = text("AirFiber Phone", 16, ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        lineInfo.addView(title);
        statusText = text("", 12, secondary);
        statusText.setMaxLines(2);
        lineInfo.addView(statusText);
        account.addView(lineInfo, new LinearLayout.LayoutParams(0, -2, 1));
        callBadge = action("Open call", soft, accent, () -> startActivity(new Intent(this, CallActivity.class)));
        account.addView(callBadge);
        root.addView(account);
        space(root, 10);

        search = new EditText(this);
        search.setSingleLine();
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setTextSize(16);
        search.setTextColor(ink);
        search.setHintTextColor(secondary);
        search.setHint("Search contacts");
        search.setPadding(dp(17), 0, dp(17), 0);
        search.setBackground(shape(surface, 22));
        if (state != null) search.setText(state.getString("search", ""));
        searchBar = row();
        searchBar.setBackground(shape(surface, 24));
        TextView menu = action("☰", surface, accent, this::lineSetup);
        menu.setContentDescription("AirFiber line setup");
        searchBar.addView(menu, new LinearLayout.LayoutParams(dp(50), dp(51)));
        search.setPadding(dp(3), 0, dp(12), 0);
        searchBar.addView(search, new LinearLayout.LayoutParams(0, dp(52), 1));
        root.addView(searchBar, 0, new LinearLayout.LayoutParams(-1, dp(56)));
        search.addTextChangedListener(watch(() -> {
            if (page != Page.CONTACTS) page = Page.CONTACTS;
            render();
        }));
        body = column();
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        nav = row();
        root.addView(nav);
        render();
        updateStatus();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("page", page.name());
        state.putString("filter", filter.name());
        state.putString("number", number);
        state.putString("search", search.getText().toString());
        state.putBoolean("favorites", favoritesExpanded);
    }

    @Override protected void onStart() {
        super.onStart();
        VoiceService.observers.add(voiceChanged);
        monitoring = true;
        observeContacts();
        observeHistory();
        loadData();
        updateStatus();
    }

    @Override protected void onResume() {
        super.onResume();
        if (VoiceService.instance == null && VoiceService.shouldReconnect(this)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            connect();
        }
    }

    @Override protected void onStop() {
        VoiceService.observers.remove(voiceChanged);
        monitoring = false;
        main.removeCallbacks(reload);
        if (observing) {
            getContentResolver().unregisterContentObserver(contactObserver);
            observing = false;
        }
        if (observingHistory) {
            getContentResolver().unregisterContentObserver(historyObserver);
            observingHistory = false;
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        worker.execute(data::close);
        worker.shutdown();
        super.onDestroy();
    }

    private void observeContacts() {
        if (!observing && hasContacts()) {
            try {
                getContentResolver().registerContentObserver(ContactsContract.AUTHORITY_URI, true, contactObserver);
                observing = true;
            } catch (SecurityException ignored) {
                observing = false;
            }
        }
    }

    private boolean hasContacts() {
        return checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    private void scheduleReload() {
        main.removeCallbacks(reload);
        main.postDelayed(reload, 220);
    }

    private boolean observingHistory;
    private final ContentObserver historyObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { scheduleReload(); }
    };

    private void observeHistory() {
        if (observingHistory || checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                != PackageManager.PERMISSION_GRANTED) return;
        try {
            getContentResolver().registerContentObserver(CallLog.Calls.CONTENT_URI, true, historyObserver);
            observingHistory = true;
        } catch (SecurityException ignored) { }
    }

    private void loadData() {
        if (!monitoring) return;
        worker.execute(() -> {
            List<PhoneData.Contact> loadedContacts = data.contacts();
            List<PhoneData.Entry> loadedHistory;
            try {
                loadedHistory = data.calls();
            } catch (android.database.sqlite.SQLiteException failure) {
                loadedHistory = java.util.Collections.emptyList();
            }
            List<PhoneData.Entry> result = loadedHistory;
            main.post(() -> {
                if (!monitoring || isFinishing()) return;
                contacts = loadedContacts;
                history = result;
                if (page != Page.KEYPAD) render();
            });
        });
    }

    private void updateStatus() {
        VoiceService voice = VoiceService.instance;
        statusText.setText(VoiceService.status);
        statusText.setTextColor(voice != null && voice.isOnline() ? accent : secondary);
        callBadge.setVisibility(voice != null && voice.hasCall() ? View.VISIBLE : View.GONE);
    }

    private void go(Page destination) {
        page = destination;
        pickingFavorite = false;
        search.clearFocus();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        render();
    }

    private void render() {
        body.removeAllViews();
        nav.removeAllViews();
        searchBar.setVisibility(page == Page.KEYPAD ? View.GONE : View.VISIBLE);
        for (Page tab : Page.values()) {
            String label = switch (tab) {
                case HOME -> "Home";
                case CONTACTS -> "Contacts";
                case KEYPAD -> "Keypad";
            };
            LinearLayout destination = column();
            destination.setGravity(Gravity.CENTER);
            boolean active = page == tab;
            String icon = switch (tab) {
                case HOME -> "⌂";
                case CONTACTS -> "◉";
                case KEYPAD -> "⠿";
            };
            TextView symbol = text(icon, 23, active ? accent : secondary);
            symbol.setGravity(Gravity.CENTER);
            symbol.setBackground(shape(active ? soft : surface, 16));
            destination.addView(symbol, new LinearLayout.LayoutParams(dp(57), dp(33)));
            TextView caption = text(label, 12, active ? accent : secondary);
            caption.setGravity(Gravity.CENTER);
            destination.addView(caption, new LinearLayout.LayoutParams(-1, dp(22)));
            View.OnClickListener open = view -> go(tab);
            destination.setOnClickListener(open);
            caption.setOnClickListener(open);
            symbol.setOnClickListener(open);
            destination.setSelected(active);
            weighted(nav, destination);
        }
        switch (page) {
            case HOME -> home();
            case CONTACTS -> contactsPage();
            case KEYPAD -> keypad();
        }
    }

    private ScrollView verticalPane() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return scroll;
    }

    private void home() {
        ScrollView pane = verticalPane();
        LinearLayout content = column();
        pane.addView(content);
        space(content, 12);
        LinearLayout filters = horizontal(content);
        for (Filter option : Filter.values()) {
            String label = switch (option) {
                case ALL -> "All";
                case MISSED -> "Missed";
                case CONTACTS -> "Contacts";
                case BLOCKED -> "Blocked";
            };
            TextView chip = action(label, filter == option ? soft : surface,
                    filter == option ? accent : secondary, () -> {
                        filter = option;
                        render();
                    });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.rightMargin = dp(6);
            filters.addView(chip, params);
        }
        LinearLayout favoritesHeader = row();
        TextView favoritesTitle = text("Favorites", 18, ink);
        favoritesTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        favoritesHeader.addView(favoritesTitle, new LinearLayout.LayoutParams(0, dp(60), 1));
        favoritesHeader.addView(action(favoritesExpanded ? "Hide" : "Show", background, accent, () -> {
            favoritesExpanded = !favoritesExpanded;
            render();
        }));
        content.addView(favoritesHeader);

        if (favoritesExpanded) {
            LinearLayout favorites = horizontal(content);
            for (PhoneData.Contact contact : contacts) {
                if (!data.isFavorite(contact)) continue;
                LinearLayout item = column();
                item.setGravity(Gravity.CENTER);
                item.addView(avatar(contact.name(), contact.photo(), 52));
                TextView name = text(contact.name(), 13, ink);
                name.setGravity(Gravity.CENTER);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                item.addView(name, new LinearLayout.LayoutParams(-1, dp(36)));
                favorites.addView(item, new LinearLayout.LayoutParams(dp(84), -2));
                item.setOnClickListener(view -> openNumber(contact.number()));
                item.setOnLongClickListener(view -> {
                    contactActions(contact);
                    return true;
                });
            }
            favorites.addView(action("+ Add", surface, accent, () -> {
                go(Page.CONTACTS);
                pickingFavorite = true;
                render();
            }));
        }

        heading(content, "Recent calls");
        if (checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            content.addView(action("Import phone recents", soft, accent,
                    () -> requestPermissions(new String[]{Manifest.permission.READ_CALL_LOG}, 3)));
        }
        long lastDay = Long.MIN_VALUE;
        int count = 0;
        for (PhoneData.Entry item : history) {
            PhoneData.Contact contact = find(item.number());
            if (filter == Filter.MISSED && !item.direction().equals("Missed")) continue;
            if (filter == Filter.CONTACTS && contact == null) continue;
            if (filter == Filter.BLOCKED && !item.direction().equals("Blocked")) continue;
            java.util.Calendar calendar = java.util.Calendar.getInstance();
            calendar.setTimeInMillis(item.time());
            long day = calendar.get(java.util.Calendar.YEAR) * 366L + calendar.get(java.util.Calendar.DAY_OF_YEAR);
            if (day != lastDay) {
                heading(content, DateUtils.isToday(item.time()) ? "Today"
                        : DateUtils.formatDateTime(this, item.time(), DateUtils.FORMAT_SHOW_DATE));
                lastDay = day;
            }
            String date = DateUtils.getRelativeTimeSpanString(item.time(), System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS).toString();
            String label = contact == null ? item.number() : contact.name();
            LinearLayout card = entry(label, item.direction() + " · " + date,
                    contact == null ? null : contact.photo(), item.direction().equals("Missed"));
            card.setOnClickListener(view -> openNumber(item.number()));
            card.setOnLongClickListener(view -> {
                blockDialog(item.number());
                return true;
            });
            content.addView(card, cardSpacing());
            if (++count == 75) break;
        }
        if (count == 0) message(content, "No calls to show");
        space(content, 12);
    }

    private LinearLayout horizontal(LinearLayout parent) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout content = row();
        scroll.addView(content);
        parent.addView(scroll);
        return content;
    }

    private PhoneData.Contact find(String caller) {
        String key = PhoneData.key(caller);
        for (PhoneData.Contact contact : contacts) {
            if (PhoneData.key(contact.number()).equals(key)) return contact;
        }
        return null;
    }

    private void contactsPage() {
        heading(body, pickingFavorite ? "Choose a favorite" : "Contacts");
        if (!hasContacts()) {
            message(body, "Allow contact access to show names, photos and numbers from your phone.");
            body.addView(action("Allow contacts", soft, accent,
                    () -> requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 1)));
            return;
        }
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        String digits = PhoneData.key(query);
        visibleContacts = new ArrayList<>();
        for (PhoneData.Contact contact : contacts) {
            if (contact.name().toLowerCase(Locale.ROOT).contains(query)
                    || (!digits.isEmpty() && PhoneData.key(contact.number()).contains(digits))) {
                visibleContacts.add(contact);
            }
        }
        if (visibleContacts.isEmpty()) {
            message(body, query.isEmpty() ? "No contacts with phone numbers" : "No matching contacts");
            return;
        }
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return visibleContacts.size(); }
            @Override public PhoneData.Contact getItem(int position) { return visibleContacts.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View unused, android.view.ViewGroup parent) {
                PhoneData.Contact contact = getItem(position);
                LinearLayout item = entry(contact.name(), contact.number(), contact.photo(), false);
                LinearLayout spacing = column();
                spacing.addView(item, cardSpacing());
                return spacing;
            }
        });
        list.setOnItemClickListener((parent, item, position, id) -> {
            PhoneData.Contact contact = visibleContacts.get(position);
            if (pickingFavorite) {
                data.setFavorite(contact, true);
                go(Page.HOME);
            } else {
                openNumber(contact.number());
            }
        });
        list.setOnItemLongClickListener((parent, item, position, id) -> {
            contactActions(visibleContacts.get(position));
            return true;
        });
        body.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private LinearLayout.LayoutParams cardSpacing() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(6);
        return params;
    }

    private LinearLayout entry(String title, String subtitle, String photo, boolean missed) {
        LinearLayout card = row();
        card.setBackground(shape(surface, 18));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        card.addView(avatar(title, photo, 44));
        LinearLayout labels = column();
        labels.setPadding(dp(12), 0, dp(10), 0);
        TextView name = text(title, 16, ink);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(name);
        labels.addView(text(subtitle, 13, missed ? red : secondary));
        card.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_phone);
        icon.setColorFilter(accent);
        card.addView(icon, new LinearLayout.LayoutParams(dp(21), dp(21)));
        return card;
    }

    private View avatar(String label, String photo, int size) {
        LinearLayout.LayoutParams dimensions = new LinearLayout.LayoutParams(dp(size), dp(size));
        if (photo != null) {
            ImageView view = new ImageView(this);
            view.setBackground(shape(soft, 28));
            view.setClipToOutline(true);
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            view.setLayoutParams(dimensions);
            try {
                view.setImageURI(Uri.parse(photo));
                if (view.getDrawable() != null) return view;
            } catch (SecurityException ignored) { }
        }
        int end = label.isEmpty() ? 0 : label.offsetByCodePoints(0, 1);
        TextView letter = text(end == 0 ? "?" : label.substring(0, end).toUpperCase(Locale.ROOT), 20, accent);
        letter.setGravity(Gravity.CENTER);
        letter.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        letter.setBackground(shape(soft, 28));
        letter.setLayoutParams(dimensions);
        return letter;
    }

    private void contactActions(PhoneData.Contact contact) {
        boolean favorite = data.isFavorite(contact);
        new AlertDialog.Builder(this).setTitle(contact.name())
                .setItems(new String[]{favorite ? "Remove from favorites" : "Add to favorites",
                        data.isBlocked(contact.number()) ? "Unblock number" : "Block number"}, (dialog, item) -> {
                    if (item == 0) {
                        data.setFavorite(contact, !favorite);
                        render();
                    } else blockDialog(contact.number());
                }).show();
    }

    private void blockDialog(String phone) {
        boolean blocked = data.isBlocked(phone);
        new AlertDialog.Builder(this).setTitle(blocked ? "Unblock this number?" : "Block this number?")
                .setMessage(phone).setNegativeButton("Cancel", null)
                .setPositiveButton(blocked ? "Unblock" : "Block",
                        (dialog, button) -> data.setBlocked(phone, !blocked)).show();
    }

    private void openNumber(String phone) {
        number = phone;
        go(Page.KEYPAD);
    }

    private void keypad() {
        ScrollView scroll = verticalPane();
        LinearLayout keys = column();
        scroll.addView(keys);
        space(keys, 10);
        dialField = new EditText(this);
        dialField.setSingleLine();
        dialField.setText(number);
        dialField.setTextSize(32);
        dialField.setTextColor(ink);
        dialField.setHintTextColor(secondary);
        dialField.setGravity(Gravity.CENTER);
        dialField.setInputType(InputType.TYPE_CLASS_PHONE);
        dialField.setShowSoftInputOnFocus(false);
        dialField.setHint("Enter number");
        dialField.setBackground(shape(surface, 20));
        dialField.setSelection(dialField.length());
        dialField.addTextChangedListener(watch(() -> number = dialField.getText().toString()));
        keys.addView(dialField, new LinearLayout.LayoutParams(-1, dp(66)));
        space(keys, 12);
        String[] captions = {"", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ", "", "+", ""};
        String digits = "123456789*0#";
        for (int i = 0; i < digits.length();) {
            LinearLayout line = row();
            keys.addView(line);
            for (int column = 0; column < 3; column++, i++) {
                char digit = digits.charAt(i);
                String label = captions[i].isEmpty() ? String.valueOf(digit) : digit + "\n" + captions[i];
                TextView key = action(label, surface, ink, () -> insertDigit(digit));
                key.setMinHeight(dp(62));
                key.setTextSize(20);
                key.setContentDescription(String.valueOf(digit));
                if (digit == '0') key.setOnLongClickListener(v -> {
                    insertDigit('+');
                    return true;
                });
                weighted(line, key);
            }
        }
        space(keys, 8);
        LinearLayout controls = row();
        weighted(controls, action("Call over Wi-Fi", accent, background, this::placeCall));
        TextView erase = action("Delete", soft, accent, this::deleteDigit);
        erase.setOnLongClickListener(view -> {
            dialField.getText().clear();
            return true;
        });
        controls.addView(erase);
        keys.addView(controls);
        space(keys, 12);
    }

    private void insertDigit(char digit) {
        int start = Math.max(0, dialField.getSelectionStart());
        int end = Math.max(0, dialField.getSelectionEnd());
        dialField.getText().replace(Math.min(start, end), Math.max(start, end), String.valueOf(digit));
    }

    private void deleteDigit() {
        int start = Math.max(0, dialField.getSelectionStart());
        int end = Math.max(0, dialField.getSelectionEnd());
        if (start != end) dialField.getText().delete(Math.min(start, end), Math.max(start, end));
        else if (start > 0) dialField.getText().delete(start - 1, start);
    }

    private void placeCall() {
        if (VoiceService.dialable(number).isEmpty()) {
            toast("Enter a valid phone number.");
            return;
        }
        if (VoiceService.dialable(number).matches("112|100|101|102|108|1098")) {
            toast("Use your regular phone app for emergency calls.");
            return;
        }
        VoiceService voice = VoiceService.instance;
        if (voice == null || !voice.isOnline()) {
            new AlertDialog.Builder(this).setMessage("Connect your SIP account before placing a call.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("SIP settings", (dialog, item) -> accountDialog()).show();
            return;
        }
        if (!voice.hasCall()) voice.requestCall(number);
        startActivity(new Intent(this, CallActivity.class));
    }

    private void lineSetup() {
        android.net.ConnectivityManager networks = getSystemService(android.net.ConnectivityManager.class);
        boolean onWifi = false;
        for (android.net.Network network : networks.getAllNetworks()) {
            android.net.NetworkCapabilities capabilities = networks.getNetworkCapabilities(network);
            if (capabilities != null && capabilities.hasTransport(
                    android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                onWifi = true;
                break;
            }
        }
        AlertDialog.Builder setup = new AlertDialog.Builder(this)
                .setTitle("Set up your AirFiber line")
                .setMessage(onWifi
                        ? "Wi-Fi detected. This app needs a SIP profile provisioned for your line. Once the profile is saved, it can reconnect automatically."
                        : "Connect to your home AirFiber Wi-Fi, then enter a SIP profile provisioned for your line.")
                .setPositiveButton("SIP settings", (dialog, item) -> accountDialog())
                .setNegativeButton("Close", null);
        if (!onWifi) setup.setNeutralButton("Wi-Fi", (dialog, item) ->
                startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)));
        setup.show();
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        VoiceService voice = VoiceService.instance;
        int code = event.getKeyCode();
        if (voice != null && voice.isRinging() && (code == android.view.KeyEvent.KEYCODE_VOLUME_UP
                || code == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) voice.silence();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void accountDialog() {
        if (VoiceService.instance != null && VoiceService.instance.hasCall()) {
            toast("End the current call before editing SIP settings.");
            return;
        }
        SipProfile existing = null;
        try { existing = SipProfile.load(this); }
        catch (Exception failure) { toast("The saved profile could not be read. Re-enter your SIP settings."); }
        LinearLayout form = column();
        form.setPadding(dp(22), dp(6), dp(22), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        message(form, "Enter a SIP profile already provisioned for this client. Connect to your AirFiber Wi-Fi first.");
        EditText user = field(form, "SIP identity user", existing == null ? "" : existing.user, false);
        EditText login = field(form, "Auth username (optional)", existing == null ? "" : existing.login, false);
        EditText password = field(form, "SIP password", existing == null ? "" : existing.password, true);
        EditText domain = field(form, "SIP domain", existing == null ? "" : existing.domain, false);
        EditText registrar = field(form, "Registrar host:port (optional)", existing == null ? "" : existing.registrar, false);
        EditText proxy = field(form, "Outbound proxy host:port (optional)", existing == null ? "" : existing.proxy, false);
        EditText instance = field(form, "Provisioned device UUID (optional)", existing == null ? "" : existing.instance, false);
        String[] transportValues = {"tls", "tcp", "udp"};
        Spinner transport = spinner(form, "Transport", new String[]{"TLS", "TCP", "UDP"},
                existing == null ? 0 : java.util.Arrays.asList(transportValues).indexOf(existing.transport));
        String[] dnsValues = {"wifi", "system", "custom"};
        Spinner dnsMode = spinner(form, "SIP DNS", new String[]{"Wi-Fi DNS", "System DNS", "Custom DNS"},
                existing == null ? 0 : java.util.Arrays.asList(dnsValues).indexOf(existing.dnsMode));
        EditText dns = field(form, "Custom DNS IP addresses", existing == null ? "" : existing.dns, false);
        message(form, "Wi-Fi and Custom DNS apply inside this app. You can leave AdGuard Private DNS enabled.");
        form.addView(text("Trusted SIP TLS certificate (optional PEM)", 13, secondary));
        EditText ca = new EditText(this);
        ca.setContentDescription("Trusted SIP TLS certificate");
        ca.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ca.setMaxLines(5);
        ca.setText(existing == null ? "" : existing.caPem);
        form.addView(ca);
        VoiceService voice = VoiceService.instance;
        if (voice != null && !voice.codecs().isEmpty()) message(form, "Audio codecs: " + voice.codecs());
        if (Build.VERSION.SDK_INT >= 34
                && !getSystemService(NotificationManager.class).canUseFullScreenIntent()) {
            form.addView(action("Allow full-screen incoming calls", soft, accent, () ->
                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                            Uri.parse("package:" + getPackageName())))));
        }
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("SIP settings").setView(scroll)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Disconnect", (d, which) -> {
                    VoiceService.rememberConnection(this, false);
                    stopService(new Intent(this, VoiceService.class));
                    VoiceService.status = "Disconnected";
                    updateStatus();
                })
                .setPositiveButton("Save & connect", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                SipProfile profile = new SipProfile(value(user), value(login), value(password),
                        value(domain), value(registrar), value(proxy),
                        transportValues[transport.getSelectedItemPosition()],
                        dnsValues[dnsMode.getSelectedItemPosition()], value(dns), value(instance), value(ca));
                profile.validate();
                profile.save(this);
                dialog.dismiss();
                requestVoicePermissions();
            } catch (IllegalArgumentException invalid) {
                toast(invalid.getMessage());
            } catch (Exception failure) {
                toast("Could not save SIP settings.");
            }
        }));
        dialog.show();
    }

    private EditText field(LinearLayout form, String label, String content, boolean secret) {
        TextView title = text(label, 13, secondary);
        form.addView(title);
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | (secret ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        input.setSingleLine();
        input.setId(secret ? R.id.sip_password : View.generateViewId());
        title.setLabelFor(input.getId());
        if (secret) {
            input.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        }
        input.setText(content);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        form.addView(input);
        return input;
    }

    private Spinner spinner(LinearLayout form, String label, String[] items, int index) {
        form.addView(text(label, 13, secondary));
        Spinner control = new Spinner(this);
        control.setContentDescription(label);
        ArrayAdapter<String> values = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        values.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        control.setAdapter(values);
        control.setSelection(Math.max(0, index));
        form.addView(control, new LinearLayout.LayoutParams(-1, dp(48)));
        return control;
    }

    private void requestVoicePermissions() {
        List<String> permissions = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.RECORD_AUDIO);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (permissions.isEmpty()) connect();
        else requestPermissions(permissions.toArray(new String[0]), 2);
    }

    private void connect() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Allow microphone access to use SIP calling.");
            return;
        }
        try {
            startForegroundService(new Intent(this, VoiceService.class).setAction(VoiceService.CONNECT));
            VoiceService.rememberConnection(this, true);
        } catch (RuntimeException unavailable) {
            toast("Could not start the SIP service.");
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(request, permissions, result);
        if (request == 1) {
            observeContacts();
            loadData();
        } else if (request == 3) {
            observeHistory();
            loadData();
        } else if (request == 2) {
            connect();
        }
    }

    private void message(LinearLayout parent, String message) {
        TextView text = text(message, 14, secondary);
        text.setPadding(dp(12), dp(13), dp(12), dp(13));
        parent.addView(text);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private static String value(EditText control) {
        return control.getText().toString();
    }

    private static TextWatcher watch(Runnable callback) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                callback.run();
            }
            @Override public void afterTextChanged(Editable text) {}
        };
    }
}
