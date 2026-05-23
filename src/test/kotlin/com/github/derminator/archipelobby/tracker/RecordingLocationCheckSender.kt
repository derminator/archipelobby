package com.github.derminator.archipelobby.tracker

internal class RecordingLocationCheckSender : LocationCheckSender {
    data class Call(val port: Int, val slotName: String, val game: String, val locationIds: List<Long>)

    val calls = mutableListOf<Call>()
    var result = false

    override suspend fun sendLocationChecks(port: Int, slotName: String, game: String, locationIds: List<Long>): Boolean {
        calls += Call(port, slotName, game, locationIds)
        return result
    }
}