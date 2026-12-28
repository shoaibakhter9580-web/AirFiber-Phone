package org.airfiber.phone;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.PhoneLookup;
import android.provider.CallLog;
import android.telephony.PhoneNumberUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class PhoneData extends SQLiteOpenHelper {
    record Contact(String name, String number, String photo, boolean starred) {}
    record Entry(String number, String direction, long time) {}

    private final Context context;

    PhoneData(Context context) {
        super(context.getApplicationContext(), "calls.db", null, 1);
        this.context = context.getApplicationContext();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE calls (_id INTEGER PRIMARY KEY, number TEXT NOT NULL,"
                + " direction TEXT NOT NULL, time INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {}

    void addCall(String number, String direction) {
        ContentValues row = new ContentValues();
        row.put("number", number);
        row.put("direction", direction);
        row.put("time", System.currentTimeMillis());
        getWritableDatabase().insertOrThrow("calls", null, row);
    }

    List<Entry> calls() {
        List<Entry> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("calls",
                new String[]{"number", "direction", "time"}, null, null, null, null,
                "time DESC, _id DESC", "250")) {
            while (cursor.moveToNext()) {
                result.add(new Entry(cursor.getString(0), cursor.getString(1), cursor.getLong(2)));
            }
        }
        if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
            try (Cursor cursor = context.getContentResolver().query(
                    CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "250").build(),
                    new String[]{CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE},
                    null, null, CallLog.Calls.DEFAULT_SORT_ORDER)) {
                while (cursor != null && cursor.moveToNext()) {
                    String number = cursor.getString(0);
                    if (number == null || number.isEmpty()) continue;
                    String direction = switch (cursor.getInt(1)) {
                        case CallLog.Calls.MISSED_TYPE -> "Missed";
                        case CallLog.Calls.OUTGOING_TYPE -> "Outgoing";
                        case CallLog.Calls.BLOCKED_TYPE -> "Blocked";
                        case CallLog.Calls.REJECTED_TYPE -> "Declined";
                        case CallLog.Calls.INCOMING_TYPE -> "Incoming";
                        default -> "Phone";
                    };
                    result.add(new Entry(number, direction, cursor.getLong(2)));
                }
            } catch (SecurityException ignored) { }
        }
        result.sort(java.util.Comparator.comparingLong(Entry::time).reversed());
        return result;
    }

    List<Contact> contacts() {
        List<Contact> result = new ArrayList<>();
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) return result;
        try (Cursor cursor = context.getContentResolver().query(Phone.CONTENT_URI,
                new String[]{Phone.DISPLAY_NAME, Phone.NUMBER, Phone.PHOTO_THUMBNAIL_URI, Phone.STARRED},
                null, null, Phone.SORT_KEY_PRIMARY)) {
            Set<String> seen = new HashSet<>();
            while (cursor != null && cursor.moveToNext()) {
                String number = cursor.getString(1);
                String name = cursor.getString(0);
                if (number == null || key(number).isEmpty()) continue;
                if (name == null || name.isEmpty()) name = number;
                if (seen.add(name + "\n" + key(number))) {
                    result.add(new Contact(name, number, cursor.getString(2), cursor.getInt(3) == 1));
                }
            }
        } catch (SecurityException ignored) {
            // Permission can be revoked while the provider is being queried.
        }
        return result;
    }

    String displayName(String number) {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) return number;
        Uri lookup = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number));
        try (Cursor cursor = context.getContentResolver().query(lookup,
                new String[]{PhoneLookup.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) {
                return cursor.getString(0);
            }
        } catch (SecurityException ignored) { }
        return number;
    }

    static String key(String number) {
        return PhoneNumberUtils.normalizeNumber(number).replaceFirst("^\\+91(?=\\d{10}$)", "")
                .replaceFirst("^0(?=\\d{10}$)", "");
    }

    boolean isFavorite(Contact contact) {
        return choices().getBoolean("favorite:" + key(contact.number()), contact.starred());
    }

    void setFavorite(Contact contact, boolean value) {
        choices().edit().putBoolean("favorite:" + key(contact.number()), value).apply();
    }

    boolean isBlocked(String number) {
        return choices().getBoolean("blocked:" + key(number), false);
    }

    void setBlocked(String number, boolean value) {
        choices().edit().putBoolean("blocked:" + key(number), value).apply();
    }

    private SharedPreferences choices() {
        return context.getSharedPreferences("phone-choices", Context.MODE_PRIVATE);
    }
}
