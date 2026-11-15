package fr.citizen.mondes;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

/** Messages de chat au style Citizen (or ancien / rouge sombre). */
public final class Msg {
    private Msg() {}

    public static MutableComponent prefix() {
        return Component.literal("[Mondes] ").withStyle(ChatFormatting.GOLD);
    }

    public static MutableComponent info(String s) {
        return prefix().append(Component.literal(s).withStyle(ChatFormatting.YELLOW));
    }

    public static MutableComponent ok(String s) {
        return prefix().append(Component.literal(s).withStyle(ChatFormatting.GREEN));
    }

    public static MutableComponent err(String s) {
        return prefix().append(Component.literal(s).withStyle(ChatFormatting.RED));
    }

    public static MutableComponent bouton(String texte, String commande, String survol, ChatFormatting couleur) {
        return Component.literal(texte).withStyle(Style.EMPTY.withColor(couleur)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, commande))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(survol))));
    }
}
