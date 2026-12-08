package gnomeshopping;

import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.section.Section;
import net.dv8tion.jda.api.components.section.SectionContentComponent;
import net.dv8tion.jda.api.components.separator.Separator;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.components.thumbnail.Thumbnail;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.interaction.command.CommandAutoCompleteInteractionEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.Command;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;

import java.awt.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class gnomebot extends ListenerAdapter {
    public gnomebot()  {
    }

        @Override
        public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
            switch (event.getName()) {
                case "price":
                    try {
                        OptionMapping query = event.getOption("query");
                        assert query != null;
                        price(event, query.getAsString());
                    } catch (IOException | InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                case "joe" : 
            }
        }

        @Override
        public void onCommandAutoCompleteInteraction(CommandAutoCompleteInteractionEvent event) {
            switch (event.getName()) {
                case "price":
                    OptionMapping query = event.getOption("query");
                    assert query != null;
                    try {
                        itemsearch(event, query.getAsString());
                    } catch (IOException | InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                case "joe":
            }
        }

        public void itemsearch(CommandAutoCompleteInteractionEvent event, String query) throws IOException, InterruptedException {
            wowapi wow = new wowapi();
            List<wowapi.ItemOption> wowChoices = wow.searchItems(query);
            List<Command.Choice> choices = wowChoices.stream()
                    .map(item -> new Command.Choice(item.name(), item.name())).toList();
            event.replyChoices(choices).queue();
        }

        public static String formatCurrency(double totalGold) {
            long totalCopper = Math.round(totalGold * 10000);
            long gold = totalCopper / 10000;
            long remainingCopper = totalCopper % 10000;

            long silver = remainingCopper / 100;
            long copper = remainingCopper % 100;

            return String.format("%d %s %d %s %d %s",
                    gold, ihateemojis.getFormatted("gold"),
                    silver, ihateemojis.getFormatted("silver"),
                    copper, ihateemojis.getFormatted("copper"));
        }

        public void price(SlashCommandInteractionEvent event, String query) throws IOException, InterruptedException {
            //todo handle sentinels and make it look all fancy
            event.deferReply().queue();
            wowapi wow = new wowapi();
            wowapi.Prices price = wow.getPrice(query);
            if (price.itemID() == -1) {
                event.getHook().sendMessage("Couldn't find your item bub.").queue();
                return;
            }
            wowapi.itemData name = wow.getItemName(price.itemID());

            List<SectionContentComponent> child = new ArrayList<>();
            if (price.allyPrice() != 9.223372036854776E14) {
                child.add(TextDisplay.of(String.format("Alliance AH: %s Total at Price: %s", formatCurrency(price.allyPrice()), price.allyquant())));
            }
            if (price.nPrice() != 9.223372036854776E14) {
                child.add(TextDisplay.of(String.format("Neutral AH: %s Total at Price: %s", formatCurrency(price.nPrice()), price.nquant())));
            }
            if (name.vendor() != 0) {
                child.add(TextDisplay.of(String.format("Vendor: %s", formatCurrency(name.vendor()))));
            }
            if (price.allyPrice() == 9.223372036854776E14 && price.nPrice() == 9.223372036854776E14 && name.vendor() == 0) {
                child.add(TextDisplay.of("It looks like your item might be worthless!"));
            }

            Container container = Container.of(
                        TextDisplay.of("## [" + name.name()+"](https://www.wowhead.com/forever/item="+ price.itemID()+")"),
                        TextDisplay.of(name.quality()),
                        Section.of(
                                Thumbnail.fromUrl(name.icon()).withDescription(name.name()),
                                child
                        ),
                        Separator.createDivider(Separator.Spacing.SMALL),
                        TextDisplay.of("-# V0.2")
                ).withAccentColor(new Color(getColor(name.quality())));

            event.getHook().sendMessageComponents(container).useComponentsV2().queue();
        }

        private int getColor(String quality) {
            return switch (quality) {
                case "Uncommon" -> 2031360;
                case "Rare" -> 28893;
                case "Epic" -> 10696174;
                case "Legendary" -> 16744448;
                case "Artifact" -> 15125632;
                case "Heirloom" -> 52479;
                default -> 16777215;
            };
        }



        @Override
        public void onMessageReceived(MessageReceivedEvent event)
        {
            if (event.getAuthor().isBot()) return;
            // We don't want to respond to other bot accounts, including ourselves
            Message message = event.getMessage();
            String content = message.getContentRaw();
            // getContentRaw() is an atomic getter
            // getContentDisplay() is a lazy getter which modifies the content for e.g. console view (strip discord formatting)
            if (content.equals("!ping"))
            {
                MessageChannel channel = event.getChannel();
                channel.sendMessage("Pong!").queue(); // Important to call .queue() on the RestAction returned by sendMessage(...)
            }
        }

}
