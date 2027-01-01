package org.androidkvm.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Saved KVMs. Only encrypted passwords are written to app preferences. */
final class ProfileStore {
    static final class Profile {
        final String id, type, address, user, pin, iv, encryptedPassword, wolMac, wolGpioChannel;

        Profile(String id, String type, String address, String user, String pin, String iv, String encryptedPassword,
                String wolMac, String wolGpioChannel) {
            this.id = id;
            this.type = type;
            this.address = address;
            this.user = user;
            this.pin = pin;
            this.iv = iv;
            this.encryptedPassword = encryptedPassword;
            this.wolMac = wolMac;
            this.wolGpioChannel = wolGpioChannel;
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject().put("id", id).put("type", type).put("address", address).put("user", user)
                    .put("pin", pin).put("iv", iv).put("password", encryptedPassword)
                    .put("wolMac", wolMac).put("wolGpioChannel", wolGpioChannel);
        }
    }

    private static final String ALIAS = "org.androidkvm.app.profiles.v1";
    private final SharedPreferences preferences;

    ProfileStore(Context context) {
        preferences = context.getSharedPreferences("saved_kvms", Context.MODE_PRIVATE);
    }

    List<Profile> list() {
        List<Profile> profiles = new ArrayList<>();
        try {
            JSONArray data = new JSONArray(preferences.getString("profiles", "[]"));
            for (int n = 0; n < data.length(); n++) {
                JSONObject item = data.getJSONObject(n);
                profiles.add(new Profile(item.getString("id"), item.optString("type", "pikvm"), item.getString("address"),
                        item.getString("user"), item.optString("pin"), item.getString("iv"),
                        item.getString("password"), item.optString("wolMac"),
                        item.optString("wolGpioChannel")));
            }
        } catch (JSONException ignored) {
            // Invalid saved data is never used as a credential.
        }
        return profiles;
    }

    synchronized void save(String type, String address, String user, String pin, String password) throws Exception {
        List<Profile> profiles = list();
        int position = profiles.size();
        String id = UUID.randomUUID().toString();
        String wolMac = "", wolGpioChannel = "";
        for (int n = 0; n < profiles.size(); n++) {
            Profile existing = profiles.get(n);
            if (existing.type.equals(type) && existing.address.equals(address) && existing.user.equals(user)) {
                id = existing.id;
                wolMac = existing.wolMac;
                wolGpioChannel = existing.wolGpioChannel;
                position = n;
                profiles.remove(n);
                break;
            }
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key());
        cipher.updateAAD(aad(id, address, user));
        String iv = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP);
        String encrypted = Base64.encodeToString(
                cipher.doFinal(password.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        profiles.add(position, new Profile(id, type, address, user, pin, iv, encrypted,
                wolMac, wolGpioChannel));
        write(profiles);
    }

    synchronized void setWakeOnLan(String id, String mac, String gpioChannel) throws Exception {
        List<Profile> profiles = list();
        for (int n = 0; n < profiles.size(); n++) {
            Profile old = profiles.get(n);
            if (!old.id.equals(id)) continue;
            profiles.set(n, new Profile(old.id, old.type, old.address, old.user, old.pin, old.iv,
                    old.encryptedPassword, mac, gpioChannel));
            write(profiles);
            return;
        }
        throw new IOException("Saved KVM was not found.");
    }

    String password(Profile profile) throws Exception {
        byte[] iv = Base64.decode(profile.iv, Base64.DEFAULT);
        if (iv.length != 12) throw new IOException("Saved password is unavailable.");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
        cipher.updateAAD(aad(profile.id, profile.address, profile.user));
        return new String(cipher.doFinal(Base64.decode(profile.encryptedPassword, Base64.DEFAULT)),
                StandardCharsets.UTF_8);
    }

    synchronized void remove(String id) throws Exception {
        List<Profile> profiles = list();
        profiles.removeIf(profile -> profile.id.equals(id));
        write(profiles);
    }

    private void write(List<Profile> profiles) throws JSONException, IOException {
        JSONArray data = new JSONArray();
        for (Profile profile : profiles) data.put(profile.toJson());
        if (!preferences.edit().putString("profiles", data.toString()).commit()) {
            throw new IOException("Could not save KVM profiles.");
        }
    }

    private static byte[] aad(String id, String address, String user) {
        return (id + "\n" + address + "\n" + user).getBytes(StandardCharsets.UTF_8);
    }

    private static SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
