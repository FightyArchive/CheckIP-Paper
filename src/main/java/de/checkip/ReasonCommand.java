package de.checkip;

import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.CommandSender;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class ReasonCommand {
    private final CheckIpPlugin plugin;
    private final ReasonBook book;

    ReasonCommand(CheckIpPlugin plugin) {
        this.plugin = plugin;
        this.book = plugin.reasons();
    }

    private boolean canEdit(CommandSender sender) {
        return sender.hasPermission("checkip.reasons.edit");
    }

    private boolean canSee(CommandSender sender, String type) {
        return canEdit(sender) || sender.hasPermission("checkip." + type);
    }

    boolean execute(CommandSender sender, String[] args) {
        Msg msg = plugin.msg();
        String action = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (action.isEmpty() || ReasonBook.TYPES.contains(action)) {
            boolean shown = false;
            for (String type : ReasonBook.TYPES) {
                if ((action.isEmpty() || type.equals(action)) && canSee(sender, type)) {
                    show(sender, type);
                    shown = true;
                }
            }
            if (!shown) {
                msg.send(sender, "no-permission");
            } else if (canEdit(sender)) {
                msg.send(sender, "reason-help");
            }
            return true;
        }
        if (!canEdit(sender)) {
            msg.send(sender, "no-permission");
            return true;
        }
        boolean remove = action.equals("remove");
        if (!(remove && args.length == 3 || action.equals("set") && args.length >= 5)
                || !ReasonBook.TYPES.contains(args[1].toLowerCase(Locale.ROOT))) {
            msg.send(sender, "reason-help");
            return true;
        }
        String type = args[1].toLowerCase(Locale.ROOT);
        try {
            ReasonBook.Reason reason = remove ? book.find(type, args[2])
                    : new ReasonBook.Reason(type, args[2], args[3],
                            String.join(" ", Arrays.copyOfRange(args, 4, args.length)));
            if (reason == null) {
                msg.send(sender, "reason-unknown");
                return true;
            }
            book.change(reason, remove);
            plugin.audit(sender.getName(), "reason-" + action, reason.path() + " " + reason.duration() + " " + reason.text());
            msg.send(sender, remove ? "reason-removed" : "reason-saved", "%type%", type,
                    "%id%", reason.id(), "%duration%", reason.duration(), "%text%", Fmt.safe(reason.text()));
        } catch (IllegalArgumentException ex) {
            msg.send(sender, "reason-invalid");
        } catch (IOException ex) {
            msg.send(sender, "reason-error");
            plugin.getLogger().warning("reasons.yml konnte nicht gespeichert werden. Vorlagen unverändert.");
        }
        return true;
    }

    private void show(CommandSender sender, String type) {
        Msg msg = plugin.msg();
        var values = book.list(type);
        msg.send(sender, "reason-title", "%type%", type, "%count%", values.size());
        for (var r : values) {
            var line = msg.plain("reason-line", Msg.ph("%id%", r.id(), "%duration%", r.duration(),
                    "%text%", Fmt.safe(r.text())));
            if (canEdit(sender)) {
                line = line.clickEvent(ClickEvent.suggestCommand("/checkip reasons set " + type + " "
                        + r.id() + " " + r.duration() + " " + r.text()))
                        .hoverEvent(msg.plain("reason-edit", Msg.ph()));
            }
            sender.sendMessage(line);
        }
    }

    List<String> complete(CommandSender sender, String[] args) {
        var options = new ArrayList<String>();
        if (args.length <= 1) {
            for (String type : ReasonBook.TYPES) {
                if (canSee(sender, type)) options.add(type);
            }
            if (canEdit(sender)) options.addAll(List.of("set", "remove"));
        } else if (canEdit(sender)) {
            boolean set = args[0].equalsIgnoreCase("set");
            if (!set && !args[0].equalsIgnoreCase("remove")) return List.of();
            if (args.length == 2) options.addAll(ReasonBook.TYPES);
            if (args.length == 3) {
                book.list(args[1].toLowerCase(Locale.ROOT)).forEach(r -> options.add(r.id()));
            }
            if (set && args.length == 4) options.addAll(ModerationCommand.TIMES);
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(s -> s.startsWith(prefix)).toList();
    }
}
