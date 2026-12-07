package cn.xm1221.MieLib.render

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.DoubleArgumentType
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.arguments.GameProfileArgument
import net.minecraft.network.chat.Component

internal object RenderCommands {
    fun register(dispatcher: CommandDispatcher<CommandSourceStack>) {
        val renderNode = Commands.literal("render")
            .requires { it.hasPermission(2) }
            .then(
                Commands.literal("clear")
                    .then(
                        Commands.literal("radius")
                            .then(
                                Commands.argument("radius", DoubleArgumentType.doubleArg(0.1, 1024.0))
                                    .executes { ctx ->
                                        val source = ctx.source
                                        val r = DoubleArgumentType.getDouble(ctx, "radius")
                                        val removed = MieRender.clearInRadius(source.level, source.position, r)
                                        source.sendSuccess(
                                            { Component.literal("Cleared $removed custom render entries within $r blocks.") },
                                            true,
                                        )
                                        removed
                                    },
                            ),
                    )
                    .then(
                        Commands.argument("target", GameProfileArgument.gameProfile())
                            .executes { ctx ->
                                val source = ctx.source
                                val profiles = GameProfileArgument.getGameProfiles(ctx, "target")
                                var total = 0
                                for (profile in profiles) {
                                    total += MieRender.clearByPlayer(source.server, profile.id)
                                }
                                source.sendSuccess(
                                    { Component.literal("Cleared $total custom render entries for ${profiles.size} player(s).") },
                                    true,
                                )
                                total
                            },
                    ),
            )
            .then(
                Commands.literal("list")
                    .executes { ctx ->
                        val source = ctx.source
                        val global = RenderGlobalData.get(source.server)
                        val sb = StringBuilder("MieLib Renders | Vistas: ${global.totalVistas()}")
                        for (level in source.server.allLevels) {
                            val store = RenderShapeStore.get(level)
                            sb.append(" | ${level.dimension().location()}: perm=${store.permanentCount()}, temp=${store.temporaryCount()}")
                        }
                        source.sendSuccess({ Component.literal(sb.toString()) }, false)
                        1
                    },
            )

        dispatcher.register(
            Commands.literal("mielib")
                .requires { it.hasPermission(2) }
                .then(renderNode),
        )
    }
}
