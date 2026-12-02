package com.synccast.app.network.control

object ControlProtocol {
    const val DEFAULT_TCP_PORT = 8400
    const val DEFAULT_TARGET_DELAY_MS = 250

    const val CMD_HELLO = "HELLO"
    const val CMD_WELCOME = "WELCOME"
    const val CMD_TARGET_DELAY = "DELAY"
    const val CMD_PING = "PING"
    const val CMD_PONG = "PONG"
}
