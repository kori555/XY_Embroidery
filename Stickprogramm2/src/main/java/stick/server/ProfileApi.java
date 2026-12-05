package stick.server;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import stick.settings.LegacyProfile;
import stick.settings.Profiles;
import stick.settings.Settings;
import stick.settings.SettingsJson;
import stick.util.Json;

/**
 * Profile (eingebaute Vorlagen und eigene), Import alter Profile und die automatisch
 * gesicherten letzten Einstellungen.
 *
 * <p>Profile wirken auf die zuletzt von der Seite gesendeten Einstellungen: bildbezogene Werte
 * (Größe, Ebenen) bleiben, wie sie gerade sind — siehe {@link Profiles#load}. Mit
 * {@code ?imageId=…} sind es die zuletzt zu diesem Bild gesendeten (ein Fenster je Bild).</p>
 */
final class ProfileApi {

    private static final int MAX_PROFILE = 1 << 20;
    /** Längster Dateiname beim Import (wie beim Export): passt in jeden Temp-Ordner. */
    private static final int MAX_FILE_NAME = 200;

    private final Session session;

    ProfileApi(Session session) {
        this.session = session;
    }

    Object list() throws IOException {
        List<Object> out = new ArrayList<>();
        for (Profiles.Info i : session.profiles.list()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", i.name());
            m.put("builtin", i.builtIn());
            out.add(m);
        }
        return out;
    }

    /**
     * Antwortet mit den Einstellungen selbst (wie gespeichert, angewandt auf die aktuellen);
     * Hinweise zu geklemmten oder unbekannten Werten stehen in der Kopfzeile
     * {@code X-Stick-Warnings} (JSON-Liste, prozentkodiert).
     */
    void load(HttpExchange ex, String name) throws IOException {
        if (!exists(name)) {
            throw new Http.Failure(404, Http.PROFILE_NOT_FOUND, "Das Profil „" + name + "“ gibt es nicht.");
        }
        List<String> warnings = new ArrayList<>();
        Settings s;
        try {
            s = session.profiles.load(name, session.lastSettings(Http.query(ex, "imageId")), warnings);
        } catch (IOException | IllegalArgumentException e) {
            // Beschädigte oder von Hand geänderte Profildatei: die Meldung nennt die Stelle.
            throw new Http.Failure(400, Http.BAD_PROFILE, e.getMessage());
        }
        if (!warnings.isEmpty()) {
            ex.getResponseHeaders().set("X-Stick-Warnings", StickServer.percentEncode(Json.write(warnings, false)));
        }
        Http.json(ex, 200, SettingsJson.toJson(s));
    }

    Object save(HttpExchange ex, String name) throws IOException {
        Settings s = Api.settings(Http.jsonBody(ex), new ArrayList<>());
        try {
            session.profiles.save(name, s);
        } catch (IllegalArgumentException e) {
            throw new Http.Failure(400, Http.BAD_PROFILE, e.getMessage());
        }
        return Http.obj("saved", name.strip(), "profiles", list());
    }

    Object delete(String name) throws IOException {
        boolean deleted;
        try {
            deleted = session.profiles.delete(name);
        } catch (IllegalArgumentException e) {
            throw new Http.Failure(400, Http.BAD_PROFILE, e.getMessage());
        }
        if (!deleted) {
            throw new Http.Failure(404, Http.PROFILE_NOT_FOUND, "Das Profil „" + name + "“ gibt es nicht.");
        }
        return Http.obj("deleted", name.strip(), "profiles", list());
    }

    /** Altes {@code .stickprofil} oder ein JSON-Profil/-Einstellungsstand, angewandt auf die aktuellen. */
    Object importFile(HttpExchange ex) throws IOException {
        byte[] data = Http.body(ex, MAX_PROFILE);
        String name = Http.fileName(ex);
        if (name.length() > MAX_FILE_NAME) {
            throw new Http.Failure(400, Http.BAD_FILE_NAME, "Der Dateiname ist zu lang (höchstens " + MAX_FILE_NAME
                    + " Zeichen) — bitte die Datei kürzer benennen.");
        }
        List<String> warnings = new ArrayList<>();
        Settings base = session.lastSettings(Http.query(ex, "imageId"));
        Settings s = isJson(name, data) ? fromJson(data, base, warnings) : fromLegacy(data, name, base, warnings);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("settings", SettingsJson.toJson(s));
        m.put("warnings", warnings);
        return m;
    }

    private static boolean isJson(String name, byte[] data) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".json")) {
            return true;
        }
        if (n.endsWith("." + LegacyProfile.EXTENSION)) {
            return false;
        }
        String head = new String(data, 0, Math.min(data.length, 64), StandardCharsets.UTF_8).strip();
        return head.startsWith("{") || head.startsWith("\uFEFF{");
    }

    /** Eine Profildatei trägt die Werte unter „settings“; ein gesicherter Stand direkt. */
    private static Settings fromJson(byte[] data, Settings base, List<String> warnings) {
        Map<String, Object> file;
        try {
            file = Json.parseObject(new String(data, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new Http.Failure(400, Http.BAD_PROFILE, e.getMessage());
        }
        Settings s = base.copy();
        SettingsJson.apply(file.get("settings") instanceof Map<?, ?> inner ? inner : file, s, warnings);
        return s;
    }

    /** {@link LegacyProfile} liest nur Dateien — unter dem Originalnamen, damit Meldungen ihn nennen. */
    private static Settings fromLegacy(byte[] data, String name, Settings base, List<String> warnings)
            throws IOException {
        Path dir = Files.createTempDirectory("stick-profil-");
        String safe = name.replaceAll("[^\\p{L}\\p{N} ._-]", "_");
        Path file = dir.resolve(safe.isBlank() || safe.startsWith(".") ? "profil." + LegacyProfile.EXTENSION : safe);
        try {
            try {
                Files.write(file, data);
            } catch (IOException e) {
                String reason = e instanceof FileSystemException f && f.getReason() != null ? f.getReason()
                        : e.getMessage();
                throw new Http.Failure(400, Http.BAD_FILE_NAME, "„" + name + "“ ließ sich nicht zwischenspeichern ("
                        + reason + ") — bitte die Datei kürzer benennen.");
            }
            return LegacyProfile.importFile(file, base, warnings);
        } catch (IOException e) {
            throw new Http.Failure(400, Http.BAD_PROFILE, e.getMessage());
        } finally {
            Api.deleteQuietly(file, dir);
        }
    }

    private boolean exists(String name) throws IOException {
        for (Profiles.Info i : session.profiles.list()) {
            if (i.name().equalsIgnoreCase(name.strip())) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ Sitzung

    Object state() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("settings", SettingsJson.toJson(session.lastSettings()));
        m.put("imageName", session.lastImageName());
        Session.Image img = session.image();
        m.put("image", img == null ? null : Payloads.image(img));
        return m;
    }

    Object saveState(HttpExchange ex) throws IOException {
        Settings s = Api.settings(Http.jsonBody(ex), new ArrayList<>());
        session.profiles.autosave(s);
        session.setLastSettings(s);
        return Map.of("ok", true);
    }
}
