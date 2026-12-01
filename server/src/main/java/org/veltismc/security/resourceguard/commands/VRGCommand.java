package org.veltismc.security.resourceguard.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.Permission;
import net.minecraft.server.permissions.PermissionCheck;
import org.veltismc.security.resourceguard.VRGConstants;
import org.veltismc.security.resourceguard.VRGManager;
import org.veltismc.security.resourceguard.integration.VRGBridge;
import org.veltismc.security.resourceguard.quarantine.QuarantineEntry;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/** Administrator commands. Permission names are documented in the VRG guide. */
public final class VRGCommand {

    private VRGCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("vrg")
                .then(Commands.literal("status")
                        .requires(permission(VRGConstants.PERM_STATUS, Commands.LEVEL_ALL))
                        .executes(VRGCommand::status))
                .then(Commands.literal("scan")
                        .requires(permission(VRGConstants.PERM_SCAN, Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("resource-pack", StringArgumentType.word())
                                .executes(VRGCommand::scan)))
                .then(Commands.literal("inspect")
                        .requires(permission(VRGConstants.PERM_INSPECT, Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("resource-pack", StringArgumentType.word())
                                .executes(VRGCommand::inspect)))
                .then(Commands.literal("quarantine")
                        .requires(permission(VRGConstants.PERM_QUARANTINE_VIEW, Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.literal("list").executes(VRGCommand::quarantineList))
                        .then(Commands.literal("inspect")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(VRGCommand::quarantineInspect)))
                        .then(Commands.literal("approve")
                                .requires(permission(VRGConstants.PERM_QUARANTINE_APPROVE, Commands.LEVEL_ADMINS))
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(VRGCommand::quarantineApprove))))
                        .then(Commands.literal("reject")
                                .requires(permission(VRGConstants.PERM_QUARANTINE_REJECT, Commands.LEVEL_ADMINS))
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .then(Commands.argument("reason", StringArgumentType.greedyString())
                                                .executes(VRGCommand::quarantineReject)))))
                .then(Commands.literal("rules")
                        .requires(permission(VRGConstants.PERM_RULES_RELOAD, Commands.LEVEL_OWNERS))
                        .then(Commands.literal("reload").executes(VRGCommand::reloadRules)))
                .then(Commands.literal("report")
                        .requires(permission(VRGConstants.PERM_INSPECT, Commands.LEVEL_GAMEMASTERS))
                        .then(Commands.argument("resource-pack", StringArgumentType.word())
                                .executes(VRGCommand::report))));
    }

    /** A named Veltis permission node or the equivalent vanilla command level grants access. */
    private static Predicate<CommandSourceStack> permission(String node, PermissionCheck level) {
        Permission atom = Permission.Atom.create(node);
        return source -> level.check(source.permissions())
                || source.permissions().hasPermission(atom);
    }

    private static int status(CommandContext<CommandSourceStack> context) {
        VRGManager manager = VRGBridge.manager();
        send(context, manager == null ? "VRG is not active" : manager.status());
        return 1;
    }

    private static int scan(CommandContext<CommandSourceStack> context) {
        VRGManager manager = requireManager(context);
        if (manager == null) return 0;
        String sha = StringArgumentType.getString(context, "resource-pack");
        manager.rescan(sha).whenComplete((report, error) -> context.getSource().getServer().execute(() -> {
            if (error != null) {
                send(context, "VRG scan failed: " + error.getMessage());
            } else {
                send(context, "VRG scan " + report.sha256() + ": " + report.classification()
                        + " / " + report.decision() + " in " + report.durationMillis() + "ms");
            }
        }));
        return 1;
    }

    private static int inspect(CommandContext<CommandSourceStack> context) {
        ScanReport report = reportFor(context);
        if (report == null) return 0;
        StringBuilder out = new StringBuilder("VRG inspect ").append(report.sha256())
                .append(" size=").append(report.size())
                .append(" source=").append(report.source())
                .append(" scanner=").append(report.scannerVersion())
                .append(" rules=").append(report.threatDbVersion())
                .append(" -> ").append(report.classification()).append('/').append(report.decision());
        for (var finding : report.findings()) {
            out.append('\n').append(finding.severity()).append('/').append(finding.confidence())
                    .append(' ').append(finding.id())
                    .append(" rule=").append(finding.ruleId())
                    .append(" path=").append(finding.filePath());
            if (finding.byteOffset() >= 0) out.append(" offset=").append(finding.byteOffset());
            out.append(" :: ").append(finding.explanation());
        }
        if (report.findings().isEmpty()) out.append("\nno findings");
        send(context, out.toString());
        return 1;
    }

    private static int quarantineList(CommandContext<CommandSourceStack> context) {
        VRGManager manager = requireManager(context);
        if (manager == null) return 0;
        List<QuarantineEntry> entries = manager.quarantineList();
        if (entries.isEmpty()) {
            send(context, "VRG quarantine is empty");
            return 1;
        }
        StringBuilder out = new StringBuilder("VRG quarantine:");
        for (QuarantineEntry entry : entries) {
            out.append('\n').append(entry.id()).append(' ').append(entry.classification())
                    .append(' ').append(entry.reviewStatus())
                    .append(" :: ").append(entry.reason());
        }
        send(context, out.toString());
        return 1;
    }

    private static int quarantineInspect(CommandContext<CommandSourceStack> context) {
        VRGManager manager = requireManager(context);
        if (manager == null) return 0;
        QuarantineEntry entry = manager.quarantineList().stream()
                .filter(e -> e.id().equalsIgnoreCase(StringArgumentType.getString(context, "id"))
                        || e.sha256().equalsIgnoreCase(StringArgumentType.getString(context, "id")))
                .findFirst().orElse(null);
        if (entry == null) {
            send(context, "No such quarantine entry");
            return 0;
        }
        send(context, "VRG quarantine " + entry.id() + " sha256=" + entry.sha256()
                + " classification=" + entry.classification() + " decision=" + entry.decision()
                + " review=" + entry.reviewStatus() + " reason=" + entry.reason());
        return 1;
    }

    private static int quarantineApprove(CommandContext<CommandSourceStack> context) {
        VRGManager manager = requireManager(context);
        if (manager == null) return 0;
        String id = StringArgumentType.getString(context, "id");
        String reason = StringArgumentType.getString(context, "reason");
        String actor = context.getSource().getTextName();
        try {
            manager.manualApprove(id, actor, reason);
            send(context, "VRG manual approval recorded for " + id + " by " + actor);
            return 1;
        } catch (Exception e) {
            send(context, "VRG approval refused: " + e.getMessage());
            return 0;
        }
    }

    private static int quarantineReject(CommandContext<CommandSourceStack> context) {
        VRGManager manager = requireManager(context);
        if (manager == null) return 0;
        try {
            manager.reject(StringArgumentType.getString(context, "id"),
                    context.getSource().getTextName(),
                    StringArgumentType.getString(context, "reason"));
            send(context, "VRG rejection recorded");
            return 1;
        } catch (Exception e) {
            send(context, "VRG rejection failed: " + e.getMessage());
            return 0;
        }
    }

    private static int reloadRules(CommandContext<CommandSourceStack> context) {
        send(context, VRGBridge.reloadRules()
                ? "VRG rules reloaded"
                : "VRG rule reload failed; previous rules remain active");
        return 1;
    }

    private static int report(CommandContext<CommandSourceStack> context) {
        ScanReport report = reportFor(context);
        if (report == null) return 0;
        send(context, report.toJson());
        return 1;
    }

    private static ScanReport reportFor(CommandContext<CommandSourceStack> context) {
        VRGManager manager = requireManager(context);
        if (manager == null) return null;
        ScanReport report = manager.report(StringArgumentType.getString(context, "resource-pack"));
        if (report == null) send(context, "No VRG report for that content hash");
        return report;
    }

    private static VRGManager requireManager(CommandContext<CommandSourceStack> context) {
        VRGManager manager = VRGBridge.manager();
        if (manager == null) send(context, "VRG is not active; no resource pack action taken");
        return manager;
    }

    private static void send(CommandContext<CommandSourceStack> context, String message) {
        context.getSource().sendSuccess(() -> Component.literal(message), false);
    }
}
