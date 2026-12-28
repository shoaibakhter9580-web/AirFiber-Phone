package org.airfiber.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.system.Os;
import android.system.OsConstants;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Locale;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class SipProfile {
    private static final String KEY_ALIAS = "airfiber-sip-profile-v1";

    final String user;
    final String login;
    final String password;
    final String domain;
    final String registrar;
    final String proxy;
    final String transport;
    final String dnsMode;
    final String dns;
    final String instance;
    final String caPem;

    SipProfile(String user, String login, String password, String domain, String registrar,
               String proxy, String transport, String dnsMode, String dns, String instance, String caPem) {
        this.user = user.trim();
        this.login = login.trim().isEmpty() ? this.user : login.trim();
        this.password = password;
        this.domain = domain.trim().toLowerCase(Locale.ROOT);
        this.registrar = registrar.trim().isEmpty() ? this.domain : registrar.trim();
        this.proxy = proxy.trim();
        this.transport = transport.toLowerCase(Locale.ROOT);
        this.dnsMode = dnsMode;
        this.dns = dns.trim();
        this.instance = instance.trim();
        this.caPem = caPem.trim();
    }

    void validate() {
        if (!user.matches("[a-zA-Z0-9_.+%~-]+") || password.isEmpty()) {
            throw new IllegalArgumentException("Enter your provisioned SIP user and password.");
        }
        if (!domain.matches("[a-zA-Z0-9.-]+") || !endpoint(registrar)
                || (!proxy.isEmpty() && !endpoint(proxy))) {
            throw new IllegalArgumentException("Use a SIP domain and host names, with an optional port.");
        }
        if (!transport.matches("tls|tcp|udp") || !dnsMode.matches("system|wifi|custom")) {
            throw new IllegalArgumentException("Choose a transport and DNS mode.");
        }
        if (dnsMode.equals("custom")) {
            if (dns.isEmpty()) throw new IllegalArgumentException("Enter at least one DNS IP address.");
            for (String ip : dns.split("[ ,]+")) {
                if (Os.inet_pton(OsConstants.AF_INET, ip) == null
                        && Os.inet_pton(OsConstants.AF_INET6, ip) == null) {
                    throw new IllegalArgumentException("Custom DNS must contain numeric IP addresses.");
                }
            }
        }
        if (!caPem.isEmpty()) {
            if (caPem.length() > 32768 || !caPem.startsWith("-----BEGIN CERTIFICATE-----")) {
                throw new IllegalArgumentException("Enter a trusted certificate in PEM format.");
            }
            try {
                CertificateFactory.getInstance("X.509").generateCertificates(
                        new ByteArrayInputStream(caPem.getBytes(StandardCharsets.US_ASCII)));
            } catch (CertificateException invalid) {
                throw new IllegalArgumentException("The SIP TLS certificate could not be read.");
            }
        }
        if (!instance.isEmpty()) {
            try {
                if (!UUID.fromString(instance).toString().equalsIgnoreCase(instance)) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Enter the SIP instance UUID from your provisioned account.");
            }
        }
    }

    private static boolean endpoint(String value) {
        if (!value.matches("([a-zA-Z0-9.-]+|\\[[0-9a-fA-F:]+\\])(:[0-9]{1,5})?")) {
            return false;
        }
        int port = value.lastIndexOf(':');
        return port <= value.lastIndexOf(']') || port == -1
                || (Integer.parseInt(value.substring(port + 1)) > 0
                && Integer.parseInt(value.substring(port + 1)) <= 65535);
    }

    String serverUri(String host) {
        return "sip:" + host + ";transport=" + transport;
    }

    void save(Context context) throws GeneralSecurityException, JSONException {
        JSONObject values = new JSONObject()
                .put("user", user).put("login", login).put("password", password)
                .put("domain", domain).put("registrar", registrar).put("proxy", proxy)
                .put("transport", transport).put("dnsMode", dnsMode).put("dns", dns)
                .put("instance", instance).put("caPem", caPem);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        byte[] data = cipher.doFinal(values.toString().getBytes(StandardCharsets.UTF_8));
        if (!prefs(context).edit().putString("iv", encode(cipher.getIV()))
                .putString("profile", encode(data)).commit()) {
            throw new GeneralSecurityException("Unable to save SIP settings");
        }
    }

    static SipProfile load(Context context) throws GeneralSecurityException, JSONException {
        SharedPreferences storage = prefs(context);
        String data = storage.getString("profile", null);
        if (data == null) return null;
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(),
                new GCMParameterSpec(128, decode(storage.getString("iv", ""))));
        JSONObject values = new JSONObject(new String(cipher.doFinal(decode(data)), StandardCharsets.UTF_8));
        return new SipProfile(values.getString("user"), values.getString("login"),
                values.getString("password"), values.getString("domain"),
                values.getString("registrar"), values.getString("proxy"),
                values.getString("transport"), values.getString("dnsMode"),
                values.getString("dns"), values.optString("instance"), values.optString("caPem"));
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("sip-account", Context.MODE_PRIVATE);
    }

    private static SecretKey key() throws GeneralSecurityException {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(KEY_ALIAS)) return (SecretKey) store.getKey(KEY_ALIAS, null);
        } catch (java.io.IOException failure) {
            throw new GeneralSecurityException(failure);
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return generator.generateKey();
    }

    private static String encode(byte[] data) {
        return Base64.encodeToString(data, Base64.NO_WRAP);
    }

    private static byte[] decode(String data) {
        return Base64.decode(data, Base64.NO_WRAP);
    }
}
