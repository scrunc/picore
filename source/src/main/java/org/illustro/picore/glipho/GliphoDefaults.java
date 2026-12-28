package org.illustro.picore.glipho;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in PiGlipho content: head fonts and icons (verified Mojang texture hashes), vanilla atlas sprites
 * (paths like {@code item/diamond}), sprite animations, palettes and the small-caps converter.
 */
public final class GliphoDefaults {

    private GliphoDefaults() {}

    public static Map<String, Map<Character, String>> defaultFonts() {
        Map<String, Map<Character, String>> fonts = new LinkedHashMap<>();
        fonts.put("white", whiteFont());
        fonts.put("lettercube", lettercubeFont());
        fonts.put("quartz", quartzFont());
        fonts.put("oak", oakFont());
        fonts.put("rune", runeFont());
        fonts.put("plain", Map.of()); // no glyphs: every letter stays normal text, colours and effects still apply
        return fonts;
    }

    public static Map<String, String> defaultIcons() {
        Map<String, String> m = new LinkedHashMap<>();
        // Country flags
        m.put("bd", "4595587d745a174cd20f1af5233e46a4249437f39d16e466fd3e3f822867d189");
        m.put("in", "2f89e46f1d5454c967676efb4977a84a18d0084326c76c7bfc4e7843bb1a901");
        m.put("pk", "70cfbf96606237fa67e2ab87ee44427c2a63836d6f3adbe34b546b8f7f43e240");
        m.put("us", "cd91456877f54bf1ace251e4cee40dba597d2cc40362cb8f4ed711e50b0be5b3");
        m.put("uk", "9623cb6757541550da1c11f36b75ec60fd73b06c933909ff96aeffac43c6a364");
        m.put("jp", "d6c2ca7238666ae1b9dd9daa3d4fc829db22609fb569312dec1fb0c8d6dd6c1d");
        m.put("de", "5e7899b4806858697e283f084d9173fe487886453774626b24bd8cfecc77b3f");
        m.put("fr", "6903349fa45bdd87126d9cd3c6c0abba7dbd6f56fb8d78701873a1e7c8ee33cf");
        m.put("ps", "b5a2e3bb56b9b801fa1f1f687d5afe51b70f90cb488d933b4a67676c9503ff1f");
        m.put("ca", "f241a697f6dfb1c57cda327baa6732a7828c398be4ebfdbd166c232bcae2b");
        m.put("br", "9668a1fb6af81b231bbcc4de5f7f95803bbd194f5827da027fa70321cf47c");
        m.put("tr", "9852b9aba3482348514c1034d0affe73545c9de679ae4647f99562b5e5f47d09");
        // Ranks, HUD, Social, Blocks & Mobs
        m.put("crown", "7284738d4018d9428d4dc838e206681e3ee23654535b8ff4c293262df3274a11");
        m.put("star", "9169e85a8a4fca5c595a9d293f5ddf1068dc6db99f0700dd4d5b673865501a67");
        m.put("fire", "block/fire_0");
        m.put("heart", "gui/hud/heart/full");
        m.put("heart_empty", "gui/hud/heart/container");
        m.put("coin", "f2681152447a3dbd75841a96e3f7ac52a88c0715c877cea4becd9b5d0380dc86");
        m.put("diamond", "item/diamond");
        m.put("emerald", "item/emerald");
        m.put("trophy", "f97e2c8b8276276e38deca8850872d59ecc9c1f38f2adce40858edb9e634d7ba");
        m.put("discord", "f58756fb38dce1b5e3ffdeeebf817a0372c13fff7ad7c2e98aced1c59320e9a5");
        m.put("youtube", "924e825b25ff7938b58af52f58e4d54ec5143bd5a1b484f1ff9dd6ba0aca9dcb");
        m.put("twitch", "8028a09221f50145165c4a3435e5fc0469fde0ec93e3dd10a92f1ba0c811feae");
        m.put("globe", "d9753a9562218b5e03e7d4f93d2071fb7ff4d5dc98b98b001f5dd08421535863");
        m.put("globe2", "b0aca013178a9f47913e894d3d0bfd4b0b66120825b9aab8a4d7d9bf0245abf");
        m.put("globe3", "cf40942f364f6cbceffcf1151796410286a48b1aeba77243e218026c09cd1");
        m.put("creeper", "ece98abf014afc83a2153e32ea6719b34512b7e95107aeb7b2354d365e7c86e9");
        m.put("chest", "a280d9e5a4a4c98af0ae94cf109808a91d0a80b5cd3fbbffdf64ad5924210ed7");
        m.put("tnt", "block/tnt_side");
        m.put("beacon", "4a2648a9e53613f0ab1266b72918f40788f84e160a52348cd67138410262f39f");
        // Vanilla atlas sprites: no skin download, tiny packets. fire/lava/portal/... animate on the client for free.
        m.put("heart_half", "gui/hud/heart/half");
        m.put("heart_gold", "gui/hud/heart/absorbing_full");
        m.put("heart_frozen", "gui/hud/heart/frozen_full");
        m.put("food", "gui/hud/food_full");
        m.put("food_half", "gui/hud/food_half");
        m.put("food_empty", "gui/hud/food_empty");
        m.put("armor", "gui/hud/armor_full");
        m.put("armor_half", "gui/hud/armor_half");
        m.put("armor_empty", "gui/hud/armor_empty");
        m.put("check", "gui/pending_invite/accept");
        m.put("cross", "gui/pending_invite/reject");
        m.put("info", "gui/icon/info");
        m.put("search", "gui/icon/search");
        m.put("link", "gui/icon/link");
        m.put("news", "gui/icon/news");
        m.put("mail", "gui/icon/invite");
        m.put("music", "gui/icon/music_notes");
        m.put("alert", "gui/icon/unseen_notification");
        m.put("tv", "gui/icon/video_link");
        m.put("sword", "item/diamond_sword");
        m.put("mace", "item/mace");
        m.put("trident", "item/trident");
        m.put("bow", "item/bow");
        m.put("pickaxe", "item/diamond_pickaxe");
        m.put("totem", "item/totem_of_undying");
        m.put("netherstar", "item/nether_star");
        m.put("gapple", "item/golden_apple");
        m.put("elytra", "item/elytra");
        m.put("gold", "item/gold_ingot");
        m.put("xp", "item/experience_bottle");
        m.put("book", "item/enchanted_book");
        m.put("tag", "item/name_tag");
        m.put("pearl", "item/ender_pearl");
        m.put("lava", "block/lava_still");
        m.put("portal", "block/nether_portal");
        m.put("soulfire", "block/soul_fire_0");
        m.put("campfire", "block/campfire_fire");
        m.put("magma", "block/magma");
        m.put("sculk", "block/sculk");
        m.put("lantern", "block/sea_lantern");
        m.put("dot", "gui/hud/locator_bar_dot/default_1");
        m.put("spark", "particle/glow");
        m.put("burst", "particle/critical_hit");
        m.put("gem", "particle/glitter_7");
        m.put("block", "block/snow");
        m.put("chestplate", "item/iron_chestplate");
        return m;
    }

    public static Map<String, SpriteAnim> defaultAnimations() {
        Map<String, SpriteAnim> a = new LinkedHashMap<>();
        a.put("globe_spin", new SpriteAnim(500, List.of(
                "b0aca013178a9f47913e894d3d0bfd4b0b66120825b9aab8a4d7d9bf0245abf",
                "cf40942f364f6cbceffcf1151796410286a48b1aeba77243e218026c09cd1"
        )));
        a.put("heart_beat", new SpriteAnim(250, List.of(
                "gui/hud/heart/full", "gui/hud/heart/full", "gui/hud/heart/full", "gui/hud/heart/full_blinking")));
        a.put("compass_spin", frames(100, "item/compass_%02d", 0, 31, 1));
        a.put("clock_spin", frames(100, "item/clock_%02d", 0, 63, 2));
        a.put("twinkle", frames(100, "particle/glitter_%d", 0, 7, 1));
        a.put("sparks", frames(100, "particle/spark_%d", 7, 0, -1));
        a.put("soul", frames(100, "particle/soul_%d", 0, 10, 1));
        a.put("boom", frames(100, "particle/explosion_%d", 0, 15, 1));
        a.put("sonic", frames(100, "particle/sonic_boom_%d", 0, 15, 1));
        a.put("petal", frames(150, "particle/cherry_%d", 0, 11, 1));
        a.put("signal", frames(300, "gui/icon/ping_%d", 1, 5, 1));
        return a;
    }

    public static Map<String, List<String>> defaultPalettes() {
        Map<String, List<String>> p = new LinkedHashMap<>();
        p.put("soulfire", List.of("#35E0D0", "#4FA8E8", "#8B5CF6", "#A78BFA"));
        p.put("rainbow", List.of("#FF3B5C", "#FF9F1C", "#FFE66D", "#2EC4B6", "#00BBF9", "#8338EC"));
        p.put("gold", List.of("#FFF3B0", "#FFD200", "#F7971E", "#FF6B00"));
        p.put("cyber", List.of("#00F5D4", "#00BBF9", "#9B5DE5", "#F15BB5"));
        p.put("fire", List.of("#FFF07C", "#FF9F1C", "#FF4D00", "#D90429"));
        p.put("aurora", List.of("#34D399", "#22D3EE", "#3B82F6", "#A855F7"));
        p.put("sakura", List.of("#FFF0F5", "#FF99C8", "#FF4D8D", "#A855F7"));
        p.put("ocean", List.of("#E0F2FE", "#38BDF8", "#0284C7", "#6366F1"));
        p.put("toxic", List.of("#D9F99D", "#4ADE80", "#10B981", "#059669"));
        p.put("bd", List.of("#006A4E", "#10B981", "#F42A41", "#006A4E"));
        p.put("ice", List.of("#FFFFFF", "#BAE6FD", "#38BDF8", "#818CF8"));
        p.put("blood", List.of("#FFCCD5", "#FF4D6D", "#C9184A", "#800F2F"));
        p.put("sunset", List.of("#FFD166", "#F77F00", "#D62828", "#9B5DE5"));
        p.put("silver", List.of("#FFFFFF", "#CBD5E1", "#64748B", "#CBD5E1"));
        p.put("hp", List.of("#F43F5E", "#FACC15", "#34D399"));
        p.put("lava", List.of("#7F1D1D", "#EA580C", "#FACC15", "#FFF7AE"));
        p.put("galaxy", List.of("#1E1B4B", "#6D28D9", "#EC4899", "#67E8F9"));
        p.put("mint", List.of("#ECFDF5", "#6EE7B7", "#14B8A6"));
        p.put("royal", List.of("#FDE68A", "#C084FC", "#7C3AED"));
        return p;
    }

    public static final List<String> FLAG_CODES = List.of(
            "bd", "in", "pk", "us", "uk", "jp", "de", "fr", "ps", "ca", "br", "tr"
    );

    private static final String SMALL_CAPS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ";

    public static String toSmallCaps(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z') sb.append(SMALL_CAPS.charAt(c - 'a'));
            else if (c >= 'A' && c <= 'Z') sb.append(SMALL_CAPS.charAt(c - 'A'));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static SpriteAnim frames(int ms, String pattern, int from, int to, int step) {
        List<String> out = new ArrayList<>();
        for (int i = from; step > 0 ? i <= to : i >= to; i += step) out.add(String.format(pattern, i));
        return new SpriteAnim(ms, out);
    }

    /** The enchanting-table alphabet, straight from the vanilla particle atlas: white, so it takes any tint. */
    private static Map<Character, String> runeFont() {
        Map<Character, String> f = new LinkedHashMap<>();
        for (char c = 'A'; c <= 'Z'; c++) f.put(c, "particle/sga_" + Character.toLowerCase(c));
        return f;
    }

    public record SpriteAnim(int intervalMs, List<String> frames) {}

    private static Map<Character, String> whiteFont() {
        Map<Character, String> f = new LinkedHashMap<>();
        f.put('0', "3f09018f46f349e553446946a38649fcfcf9fdfd62916aec33ebca96bb21b5");
        f.put('1', "ca516fbae16058f251aef9a68d3078549f48f6d5b683f19cf5a1745217d72cc");
        f.put('2', "4698add39cf9e4ea92d42fadefdec3be8a7dafa11fb359de752e9f54aecedc9a");
        f.put('3', "fd9e4cd5e1b9f3c8d6ca5a1bf45d86edd1d51e535dbf855fe9d2f5d4cffcd2");
        f.put('4', "f2a3d53898141c58d5acbcfc87469a87d48c5c1fc82fb4e72f7015a3648058");
        f.put('5', "d1fe36c4104247c87ebfd358ae6ca7809b61affd6245fa984069275d1cba763");
        f.put('6', "3ab4da2358b7b0e8980d03bdb64399efb4418763aaf89afb0434535637f0a1");
        f.put('7', "297712ba32496c9e82b20cc7d16e168b035b6f89f3df014324e4d7c365db3fb");
        f.put('8', "abc0fda9fa1d9847a3b146454ad6737ad1be48bdaa94324426eca0918512d");
        f.put('9', "d6abc61dcaefbd52d9689c0697c24c7ec4bc1afb56b8b3755e6154b24a5d8ba");
        f.put('A', "4e41748121626f22ae16a4c664c7301a9f8ea591bf4d29888957682a9fdaf");
        f.put('B', "42b9e16e26206a709bf07c2493ca4c5d24f5675654fc130d1d5ec5e8c5be5");
        f.put('C', "62a5876113322f39aa2bbef4bd6b79ec6b52a97bb6fab674bddbd7b6eab3ba");
        f.put('D', "fa661419de49ff4a2c97b27f868014fbdaeb8dd7f4392777830b2714caafd1f");
        f.put('E', "1aeef88e2c928b466c6ed5deaa4e1975a9436c2b1b498f9f7cbf92a9b599a6");
        f.put('F', "cd9d6e96b5b92ffcaf47dd1caf61d3f6e842913fc88849f3de548beed71fa8");
        f.put('G', "220c3b2bbfa1ed3ac8c35b3dd38247456563c92acefd5926b125ccc67d7d5fd");
        f.put('H', "7ba9c33a95fa1e519f85a41ca56799384db41fe7e1d7a791751ece9bbae5d27f");
        f.put('I', "5c99dfb2704e1bd6e7facfb43b3e6fbabaf16ebc7e1fab07417a6c464e1d");
        f.put('J', "781efaa9bc3b60747a750a648b198787f186eb93859aea52031d5a8c881075");
        f.put('K', "35dc6d513cf1633372f41caa0261396e6cc6720e059308c679d44b47ed6");
        f.put('L', "d4affa455b7f58217de8acbbd9201c9ea87c134aa35625494f5d3f65ce946");
        f.put('M', "c8dec4666b4c67d8759714c85714be6ea4e39ff9628849f98b514edf1c3e4680");
        f.put('N', "da221e4f96bee6261752396a3265ffa4dedf8ff4839abd14f49edee1e53092");
        f.put('O', "cbb1d17cebc5f0ecc987b80efc03e32ecb1cb40dbc5bce2faf3e60542a40");
        f.put('P', "d02c10adc31b1c21cc98ecf809225f87e25e72378cf417db4be3f67e91bb1");
        f.put('Q', "4524d28c82f3711a97501411ecc3cb466877483b122a2656c8eeadfb8d21");
        f.put('R', "78a81efdae47bcb480a25ed91ff6de9772b07ae87c3c4e277705abbbd3419");
        f.put('S', "d710138416528889815548b4623d28d86bbbae5619d69cd9dbc5ad6b43744");
        f.put('T', "a3fb50fe7559bc99f13c47356cce97fda3aa923557fb5bfb17c825abf4b1d19");
        f.put('U', "d6991dcba25eae243eb5ceb8325f4ab78f9f14127c382f6cd42c4c78042d4b5");
        f.put('V', "e8d68018994f2f2f59d9e5f2e3ba3d46d8b0b9ea0e684bfbb8ecc7b86eb924c");
        f.put('W', "80c9483f51d1267432e0f2f3baa8cd93e65b5eac7482b27dbccebafb721748b");
        f.put('X', "1d1a3c96562348527d5798f291609281f72e16d611f1a76c0fa7abe043665");
        f.put('Y', "3da8b6473052ada22e6ca30c49f6dce9b99916e423ac4fc6b301ad733697f");
        f.put('Z', "70d44fee0303f6d37faca7e9c315309556fa3df379bdd582317aa368aa843e");
        return f;
    }

    private static Map<Character, String> lettercubeFont() {
        Map<Character, String> f = new LinkedHashMap<>();
        f.put('0', "b04fa5ecbcc843807977221a1bb4b523a23cf518090f2a682af52d33e9b064");
        f.put('1', "d837a6d222013db4f13bd9049b1d6ef1592508dda7057420b954726375ade1");
        f.put('2', "e37b9d1d275e3e1e6f2adbe5a78389d26efed0bc2fdaebc27538a112a4acc77");
        f.put('3', "bf7d31383a80838d79a8745a495d1f67d3766a2622cb5f3db4ac3992f7f415");
        f.put('4', "b9ba8029b28254b6aef5397333138fa5d0abbf4c7dea9e667daed85873f45");
        f.put('5', "d246ac67620d3b5217c49d9c30173a3793d4d41f4f251c9f6232eec75a74");
        f.put('6', "16b7eb957bca6678cd0b63d84ea7bf28bf67eb8ab3f8f65beb461e236f429a");
        f.put('7', "548782887434121a7cffd543d827282f73728851c4e3137dc3637f82b373a");
        f.put('8', "bbf9a2e71692aa85d064baf06227fc1e5931a6827f3a6f7b7e38c279f5e75084");
        f.put('9', "36d6161c6f04def6481e03b4c2972798816ddc514aef4b11c2d7a5a8fc9fe");
        f.put('A', "bc35e72022e2249c9a13e5ed8a4583717a626026773f5416440d573a938c93");
        f.put('B', "aae9d5403b2bf41805774d6eb0a61aac34fc12a2c6177dad27ee29142d5d2c");
        f.put('C', "4e32f4a4c36a21a83589132e599e7cc46af76f5d0d3efc92da3e0cbfe8dc7");
        f.put('D', "c772e4d7f699da64349f66511c265a6d3e206f9eca427eab3aed217dc2f0a0d");
        f.put('E', "3d6bb8599617a11b4bfc2aa55786ea737ea445837bcea78294e5dca7138a667");
        f.put('F', "19592cad924d70a1f4af2738d4922e1abdc487dff68c0727d37ed9b2ab64071");
        f.put('G', "a1bfee8010c680a961bc83a25a54a5865b244b6d1cb7dc75b6219a93555296");
        f.put('H', "d034433d40351e954128e836f22d9bbf67ac13adfc7d652f63a42a7d788af1d");
        f.put('I', "a37ca0d6d56fb3f39e7da1c015dd39f1ddfc45722697e78f8a1a62eb2b1ff");
        f.put('J', "b81d2c1a5a59b575359482a8a33854cd3b1634dd54c45c4ca1ca10e8607d47");
        f.put('K', "8a5bf0c42aff18c5fe2cb8c5c60ff88dca2eb4b235f319c939a5c58963ec4db");
        f.put('L', "1bf072e296fdc8da3e04c563a3774d2ddbf3f86d36a2867d53e3ccd1c9d41");
        f.put('M', "2d325096f74c1d4e2bacdf5bbb4b81731064466e8e86b6f0dd41956d79c9265e");
        f.put('N', "20a0b83be8c981cc9c87f3f9cae455de3a7b1684b0cc5e507b237e0438614");
        f.put('O', "5ed4217adfb47ffcf1e09d49a962edd3a4d82072ade2a28aa6b02c53a0d94cb");
        f.put('P', "345b2edd9ec69a350a867db0e5b0b87551aff498a88e01e2bd6a036ff4d39");
        f.put('Q', "98217837a63e74e24bafd6c7c500d3678a6838ed86215a79f16d4962701f3a");
        f.put('R', "faca4d695e4e7f47fad58cf371c2c0e213fb3d10232611d73d075374c8980");
        f.put('S', "b946af388a41a13425d1f82da9bd12b6f965bc70a9b3f84e45d60d61731cd68");
        f.put('T', "703df9d18a3d43d61ec54a629238c1814f183d2071a2f6d46fa5964b05c");
        f.put('U', "410f3cced22d69124df895e928155a0788c1f4d5b7b82a3c2ca9a436de4ae");
        f.put('V', "453da4cc842103c2051277878f4a52ed4c39a92f4bd644e8573f356f46baca");
        f.put('W', "ff94cfc7bf49e47b448ccd5f8d6dfcf4070ee44e73c48d4b424cf1a2d3145");
        f.put('X', "7a254fc044efb84cd576a6c8f1144f83acdb14991232060ab486691a09b");
        f.put('Y', "96e2ef44a9a1bf52ebccbe3183f99ebd1bafbb24f2d555dfe8fbd2a310498745");
        f.put('Z', "10adf5c297433ff1fe1221521d9ea6219163270726d881943882247293323");
        return f;
    }

    private static Map<Character, String> quartzFont() {
        Map<Character, String> f = new LinkedHashMap<>();
        f.put('0', "1f886d9c40ef7f50c238824792c41fbfb54f665f159bf1bcb0b27b3ead373b");
        f.put('1', "a0a19e23d21f2db063cc55e99ae874dc8b23be779be34e52e7c7b9a25");
        f.put('2', "cc596a41daea51be2e9fec7de2d89068e2fa61c9d57a8bdde44b55937b6037");
        f.put('3', "b85d4fda56bfeb85124460ff72b251dca8d1deb6578070d612b2d3adbf5a8");
        f.put('4', "3852a25fe69ca86fb982fb3cc7ac9793f7356b50b92cb0e193d6b4632a9bd629");
        f.put('5', "74ee7d954eb14a5ccd346266231bf9a6716527b59bbcd7956cef04a9d9b");
        f.put('6', "2682a3ae948374e037e3d7dd687d59d185dd2cc8fc09dfeb42f98f8d259e5c3");
        f.put('7', "4ea30c24c60b3bc1af658ef661b771c48d5b9c9e28188cf9de9f832422e510");
        f.put('8', "66abafd023f230e4485aaf26e19368f5980d4f14a59fcc6d11a4466994892");
        f.put('9', "8d7910e10334f890a625483ac0c824b5e4a1a4b15a956327a3e3ae458d9ea4");
        f.put('A', "42cd5a1b5288caaa21a6acd4c98ceafd4c1588c8b2026c88b70d3c154d39bab");
        f.put('B', "bd5031e87139a81768e14fd3f0a47a67213f062546fa17a8a86222be1978a3f");
        f.put('C', "2d3b2e3e9954f822b43fe5f915099e0a6caaa81f791222b5803d4145a85170");
        f.put('D', "da6a7d1b7629193942f8e146c6d1d2db191d27f811d21e29a2e4cfbabda088");
        f.put('E', "bf3cf8dd82f3819831bda6716540eddc2d7153c85bcc78e4325956504f675f");
        f.put('F', "76ef83e6cab19cd23807ef206d1ca66e41baa3a0fa5bdc9ea44bbe96d186b");
        f.put('G', "c68dfbc95adb4f648c36164a15d68ef5f9c7697d86f87213c7d7a645577aa66");
        f.put('H', "a8d0c67baa725a1e41bab30805777e732bb2ae6e934f8735cc407875d64ccb");
        f.put('I', "9769e2c134ee5fc6daefe412e4af3d57df9dbb3caacd8e36e599979ec1ac4");
        f.put('J', "9c342719a038268e36953aaaeb73eda82de681b23a47891a3ffe7fbe540a312");
        f.put('K', "8812ec3e3bffb3e58e9315966a55a7441488de73d983c582b2aa3668f84b683");
        f.put('L', "6adcf96106613a33d3d2a464adb1b1a5c5e0cb11dce72926b599943e363df");
        f.put('M', "7f8334151c234f41647113be3eadf287d1817115bac9445ffbbbe9cb2b284b0");
        f.put('N', "bc4d75b99faec5e12ad2f92da61ac492626e505b6a84f6d69bbf2499e7b84427");
        f.put('O', "7bff8211e3d9d16b4ca2c20cd2a6f99cce8fe4d98ef5ca5516f51f25cf1c31");
        f.put('P', "13f5f9fdf0b3d5b84783db79d21c8c34208eaa2865d58ac733f4228f156393");
        f.put('Q', "efb1e147db9811cc8da47d9996c2c3d294c82ed9461267d5b3861eecc517f68");
        f.put('R', "339886a914819364859837024c4bcfa853d86bd82be5417d68c057b8433");
        f.put('S', "f38d2759569d515d2454d4a7891a94cc63ddfe72d03bfdf76f1d4277d590");
        f.put('T', "ca6e53bfb7c13fedbdfe89676f81fc2ca7974634a684141ad1f5164f0edf4a2");
        f.put('U', "3326846935a96261f44f448580891db99dfb8119591ce5b61d3046a3a380d3");
        f.put('V', "23ac34185bcee626dd9bc966be6498438fbfa7541c862ac716ffef9fd185");
        f.put('W', "695a23ef2542f9dd1d11cfdae618e1af1dd82a9b3f7a267ab288be3295492ac");
        f.put('X', "391d6eda83ed2c24dcdccb1e33df3694eee397a57012255bfc56a3c244bcc474");
        f.put('Y', "89ff8c744950729f58cb4e66dc68eaf62d0106f8a531529133bed1d55e3");
        f.put('Z', "705f18d416f68e9bd19d55df9fa742edfbf1a525c8e29f659ae833af217d535");
        return f;
    }

    private static Map<Character, String> oakFont() {
        Map<Character, String> f = new LinkedHashMap<>();
        f.put('0', "0ebe7e5215169a699acc6cefa7b73fdb108db87bb6dae2849fbe24714b27");
        f.put('1', "71bc2bcfb2bd3759e6b1e86fc7a79585e1127dd357fc202893f9de241bc9e530");
        f.put('2', "4cd9eeee883468881d83848a46bf3012485c23f75753b8fbe8487341419847");
        f.put('3', "1d4eae13933860a6df5e8e955693b95a8c3b15c36b8b587532ac0996bc37e5");
        f.put('4', "d2e78fb22424232dc27b81fbcb47fd24c1acf76098753f2d9c28598287db5");
        f.put('5', "6d57e3bc88a65730e31a14e3f41e038a5ecf0891a6c243643b8e5476ae2");
        f.put('6', "334b36de7d679b8bbc725499adaef24dc518f5ae23e716981e1dcc6b2720ab");
        f.put('7', "6db6eb25d1faabe30cf444dc633b5832475e38096b7e2402a3ec476dd7b9");
        f.put('8', "59194973a3f17bda9978ed6273383997222774b454386c8319c04f1f4f74c2b5");
        f.put('9', "e67caf7591b38e125a8017d58cfc6433bfaf84cd499d794f41d10bff2e5b840");
        f.put('A', "a67d813ae7ffe5be951a4f41f2aa619a5e3894e85ea5d4986f84949c63d7672e");
        f.put('B', "50c1b584f13987b466139285b2f3f28df6787123d0b32283d8794e3374e23");
        f.put('C', "abe983ec478024ec6fd046fcdfa4842676939551b47350447c77c13af18e6f");
        f.put('D', "3193dc0d4c5e80ff9a8a05d2fcfe269539cb3927190bac19da2fce61d71");
        f.put('E', "dbb2737ecbf910efe3b267db7d4b327f360abc732c77bd0e4eff1d510cdef");
        f.put('F', "b183bab50a3224024886f25251d24b6db93d73c2432559ff49e459b4cd6a");
        f.put('G', "1ca3f324beeefb6a0e2c5b3c46abc91ca91c14eba419fa4768ac3023dbb4b2");
        f.put('H', "31f3462a473549f1469f897f84a8d4119bc71d4a5d852e85c26b588a5c0c72f");
        f.put('I', "46178ad51fd52b19d0a3888710bd92068e933252aac6b13c76e7e6ea5d3226");
        f.put('J', "3a79db9923867e69c1dbf17151e6f4ad92ce681bcedd3977eebbc44c206f49");
        f.put('K', "9461b38c8e45782ada59d16132a4222c193778e7d70c4542c9536376f37be42");
        f.put('L', "319f50b432d868ae358e16f62ec26f35437aeb9492bce1356c9aa6bb19a386");
        f.put('M', "49c45a24aaabf49e217c15483204848a73582aba7fae10ee2c57bdb76482f");
        f.put('N', "35b8b3d8c77dfb8fbd2495c842eac94fffa6f593bf15a2574d854dff3928");
        f.put('O', "d11de1cadb2ade61149e5ded1bd885edf0df6259255b33b587a96f983b2a1");
        f.put('P', "a0a7989b5d6e621a121eedae6f476d35193c97c1a7cb8ecd43622a485dc2e912");
        f.put('Q', "43609f1faf81ed49c5894ac14c94ba52989fda4e1d2a52fd945a55ed719ed4");
        f.put('R', "a5ced9931ace23afc351371379bf05c635ad186943bc136474e4e5156c4c37");
        f.put('S', "3e41c60572c533e93ca421228929e54d6c856529459249c25c32ba33a1b1517");
        f.put('T', "1562e8c1d66b21e459be9a24e5c027a34d269bdce4fbee2f7678d2d3ee4718");
        f.put('U', "607fbc339ff241ac3d6619bcb68253dfc3c98782baf3f1f4efdb954f9c26");
        f.put('V', "cc9a138638fedb534d79928876baba261c7a64ba79c424dcbafcc9bac7010b8");
        f.put('W', "269ad1a88ed2b074e1303a129f94e4b710cf3e5b4d995163567f68719c3d9792");
        f.put('X', "5a6787ba32564e7c2f3a0ce64498ecbb23b89845e5a66b5cec7736f729ed37");
        f.put('Y', "c52fb388e33212a2478b5e15a96f27aca6c62ac719e1e5f87a1cf0de7b15e918");
        f.put('Z', "90582b9b5d97974b11461d63eced85f438a3eef5dc3279f9c47e1e38ea54ae8d");
        return f;
    }
}
