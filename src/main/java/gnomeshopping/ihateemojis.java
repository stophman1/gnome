package gnomeshopping;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.emoji.ApplicationEmoji;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class ihateemojis extends ListenerAdapter {
    private static final Map<String, Emoji> BY_NAME = new ConcurrentHashMap<>();

    @Override
    public void onReady(ReadyEvent event) {
        loadFromJda(event.getJDA());
    }

    public static void loadFromJda(JDA jda) {
        jda.retrieveApplicationEmojis().queue(list -> {
            Map<String, Emoji> next = new ConcurrentHashMap<>();
            for (ApplicationEmoji emoji : list) {
                next.put(emoji.getName(), emoji);
            }
            BY_NAME.clear();
            BY_NAME.putAll(next);
        });
    }

    public static Emoji get(String name) {
        return BY_NAME.getOrDefault(name, Emoji.fromUnicode("❓"));
    }

    public static String getFormatted(String name) {
        return get(name).getFormatted();
    }
}