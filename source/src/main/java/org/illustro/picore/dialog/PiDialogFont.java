package org.illustro.picore.dialog;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pixel-exact ASCII bitmap font metrics used by {@link PiDialogCanvas} and {@link PiGlyphPack}.
 */
public final class PiDialogFont {

    private static volatile PiDialogFont bundled;
    private static volatile byte[] bundledPng;

    private final List<String> rows;
    private final Map<Integer, Integer> widths;

    private PiDialogFont(List<String> rows, Map<Integer, Integer> widths) {
        this.rows = Collections.unmodifiableList(rows);
        this.widths = Collections.unmodifiableMap(widths);
    }

    public List<String> rows() {
        return rows;
    }

    public Integer advance(int codePoint, boolean bold) {
        Integer w = widths.get(codePoint);
        return w == null ? null : (bold ? w + 1 : w);
    }

    public int width(String value, boolean bold) {
        if (value == null || value.isEmpty()) return 0;
        int sum = 0;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            Integer adv = advance(cp, bold);
            if (adv != null) sum += adv;
            i += Character.charCount(cp);
        }
        return sum;
    }

    public int width(String value) {
        return width(value, false);
    }

    public String printable(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            if (widths.containsKey(cp)) sb.appendCodePoint(cp);
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    public static PiDialogFont bundled() {
        PiDialogFont f = bundled;
        if (f != null) return f;
        synchronized (PiDialogFont.class) {
            if (bundled != null) return bundled;
            try (InputStream in = PiDialogFont.class.getResourceAsStream("/dialog/font/ascii.json")) {
                if (in == null) throw new IllegalStateException("dialog/font/ascii.json is missing from PiCore");
                JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                JsonArray charsArr = root.getAsJsonArray("chars");
                List<String> rows = new ArrayList<>(charsArr.size());
                for (JsonElement el : charsArr) rows.add(el.getAsString());
                Map<Integer, Integer> widths = new HashMap<>();
                for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("widths").entrySet()) {
                    widths.put(Integer.parseInt(e.getKey(), 16), e.getValue().getAsInt());
                }
                bundled = new PiDialogFont(rows, widths);
                return bundled;
            } catch (IOException e) {
                throw new IllegalStateException("Failed to load dialog/font/ascii.json", e);
            }
        }
    }

    public static byte[] asciiPng() {
        byte[] b = bundledPng;
        if (b != null) return b;
        synchronized (PiDialogFont.class) {
            if (bundledPng != null) return bundledPng;
            try (InputStream in = PiDialogFont.class.getResourceAsStream("/dialog/font/ascii.png")) {
                if (in == null) throw new IllegalStateException("dialog/font/ascii.png is missing from PiCore");
                bundledPng = in.readAllBytes();
                return bundledPng;
            } catch (IOException e) {
                throw new IllegalStateException("Failed to load dialog/font/ascii.png", e);
            }
        }
    }
}
