package com.miofeather.neoplay.util.flashback

import java.nio.file.Paths
import kotlin.system.exitProcess

/** Manual/test entry point; no Minecraft server or report plugin is required. */
fun main(args: Array<String>) {
    if (args.size != 4) {
        System.err.println("Usage: FlashbackExportCli <input.zip> <complaintTick> <reportId> <output.zip>")
        exitProcess(2)
    }
    try {
        val complaintTick = args[1].toLongOrNull()
            ?: throw FlashbackExportException("Complaint tick is not a valid Long: ${args[1]}")
        val result = FlashbackExporter.export(
            input = Paths.get(args[0]),
            complaintTick = complaintTick,
            reportId = args[2],
            output = Paths.get(args[3]),
        )
        println("OK: $result")
    } catch (exception: Exception) {
        System.err.println("ERROR: ${exception.message}")
        exitProcess(1)
    }
}
