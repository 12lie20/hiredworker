package com.hiredworker.network;

import com.hiredworker.WorkerLog;
import com.hiredworker.entity.WorkerEntity;
import com.hiredworker.worker.WorkerTask;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The owner orders their worker in normal chat (no slash), e.g.
 * "جمع لي 20 حبه خشب بلوط" or "جمع لي 5 حديد" or "ارجع".
 * Only the player who hired the worker is listened to; everyone
 * else's chat is ignored.
 */
public class ChatOrders {
    private static final Pattern NUMBER = Pattern.compile("(\\d+)");
    private static final Map<String, Integer> NUMBER_WORDS = Map.ofEntries(
            Map.entry("واحد", 1), Map.entry("وحده", 1), Map.entry("اثنين", 2),
            Map.entry("ثلاثه", 3), Map.entry("اربعه", 4), Map.entry("خمسه", 5),
            Map.entry("سته", 6), Map.entry("سبعه", 7), Map.entry("ثمانيه", 8),
            Map.entry("تسعه", 9), Map.entry("عشره", 10), Map.entry("عشرين", 20),
            Map.entry("ثلاثين", 30), Map.entry("اربعين", 40), Map.entry("خمسين", 50),
            Map.entry("ستين", 60), Map.entry("سبعين", 70), Map.entry("ثمانين", 80),
            Map.entry("تسعين", 90), Map.entry("ميه", 100), Map.entry("مائه", 100));

    public static void register() {
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            WorkerEntity worker = WorkerEntity.forOwner(sender.getUuid());
            if (worker == null) {
                return;
            }
            String raw = message.getContent().getString();
            WorkerLog.log("CHAT from owner " + sender.getName().getString() + ": " + raw);
            handle(sender, worker, normalize(raw));
        });
    }

    private static void handle(ServerPlayerEntity owner, WorkerEntity worker, String text) {
        if (containsAny(text, "ارجع", "تعال", "وقف", "خلاص", "come back", "return", "stop")) {
            worker.requestRecall();
            reply(owner, "تمام، راجع للمحطة.");
            return;
        }

        WorkerTask task = null;
        // Specific wood types first
        if (text.contains("تنوب") || text.contains("سبروس") || text.contains("spruce")) {
            task = WorkerTask.SPRUCE_WOOD;
        } else if (text.contains("داكن") || text.contains("غامق") || text.contains("dark oak")) {
            task = WorkerTask.DARK_OAK_WOOD;
        } else if (text.contains("بتولا") || text.contains("بيرتش") || text.contains("birch")) {
            task = WorkerTask.BIRCH_WOOD;
        } else if (text.contains("ادغال") || text.contains("جنقل") || text.contains("jungle")) {
            task = WorkerTask.JUNGLE_WOOD;
        } else if (text.contains("اكاسيا") || text.contains("acacia")) {
            task = WorkerTask.ACACIA_WOOD;
        } else if (text.contains("كرز") || text.contains("شيري") || text.contains("cherry")) {
            task = WorkerTask.CHERRY_WOOD;
        } else if (text.contains("مانغروف") || text.contains("مانجروف") || text.contains("mangrove")) {
            task = WorkerTask.MANGROVE_WOOD;
        } else if (text.contains("قرمزي") || text.contains("كرمسون") || text.contains("crimson")) {
            task = WorkerTask.CRIMSON_WOOD;
        } else if (text.contains("مشوه") || text.contains("واربد") || text.contains("warped")) {
            task = WorkerTask.WARPED_WOOD;
        } else if (text.contains("بلوط") || text.contains("oak")) {
            task = WorkerTask.OAK_WOOD;
        }
        // Specific ore types
        else if (text.contains("حديد") || text.contains("iron")) {
            task = WorkerTask.IRON_ORE;
        } else if (text.contains("فحم") || text.contains("coal")) {
            task = WorkerTask.COAL_ORE;
        } else if (text.contains("نحاس") || text.contains("copper")) {
            task = WorkerTask.COPPER_ORE;
        } else if (text.contains("ذهب") || text.contains("gold")) {
            task = WorkerTask.GOLD_ORE;
        } else if (text.contains("الماس") || text.contains("دايموند") || text.contains("diamond")) {
            task = WorkerTask.DIAMOND_ORE;
        } else if (text.contains("زمرد") || text.contains("اميرالد") || text.contains("emerald")) {
            task = WorkerTask.EMERALD_ORE;
        } else if (text.contains("ريدستون") || text.contains("احمر") || text.contains("redstone")) {
            task = WorkerTask.REDSTONE_ORE;
        } else if (text.contains("لازورد") || text.contains("لابيس") || text.contains("lapis")) {
            task = WorkerTask.LAPIS_ORE;
        }

        boolean gatherVerb = containsAny(text,
                "اجمع", "جمع", "جيب", "جب", "هات", "ابغى", "ابغي", "ابي", "اريد",
                "collect", "gather", "get me", "bring", "mine", "chop");

        // Generic wood/ore fallback via Minecraft & Common tags
        if (task == null && gatherVerb) {
            if (containsAny(text, "خشب", "شجر", "wood", "log", "logs", "tree")) {
                task = WorkerTask.ANY_WOOD;
            } else if (containsAny(text, "معدن", "معادن", "خام", "خامات", "ore", "ores")) {
                task = WorkerTask.ANY_ORE;
            }
        }

        if (!gatherVerb && task == null) {
            return; // Ordinary chat, not an order.
        }
        if (task == null) {
            return;
        }

        int quantity = parseQuantity(text);
        worker.applyOrder(task, quantity);
        if (quantity > 0) {
            reply(owner, "تمام، بجمع لك " + quantity + " " + task.getArabicName()
                    + " وبعدها أرجع للمحطة أفرّغها.");
        } else {
            reply(owner, "تمام، بجمع " + task.getArabicName()
                    + " لين يخلص وقتي أو تمتلي شنطتي. اكتب «ارجع» إذا تبغاني أوقف.");
        }
    }

    private static int parseQuantity(String text) {
        Matcher matcher = NUMBER.matcher(text);
        if (matcher.find()) {
            try {
                return Math.min(2304, Integer.parseInt(matcher.group(1)));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        for (Map.Entry<String, Integer> entry : NUMBER_WORDS.entrySet()) {
            if (text.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return 0;
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static void reply(ServerPlayerEntity owner, String message) {
        owner.sendMessage(Text.literal("[العامل] " + message), false);
    }

    /** Unify Arabic spelling variants so orders match however they are typed. */
    static String normalize(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            if (c >= '٠' && c <= '٩') {
                out.append((char) ('0' + (c - '٠')));
            } else if (c >= '۰' && c <= '۹') {
                out.append((char) ('0' + (c - '۰')));
            } else if (c == 'أ' || c == 'إ' || c == 'آ') {
                out.append('ا');
            } else if (c == 'ة') {
                out.append('ه');
            } else if (c == 'ى') {
                out.append('ي');
            } else if (c >= 'ً' && c <= 'ٟ' || c == 'ٰ' || c == 'ـ') {
                // Diacritics and tatweel: skip.
            } else {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }
}
