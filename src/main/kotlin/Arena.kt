package winterliy.bewares

import java.util.UUID

enum class Phase { WAITING, COUNTDOWN, PLAYING, FINISHED }

data class Team(val members: Set<UUID>, val bedIntact: Boolean = true)

data class Arena(val id: String, val teams: Map<String, Team>, val phase: Phase = Phase.WAITING)
